/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.clew.engine.handler.internal;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewElicitationDeclinedException;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ElicitOptions;
import org.jwcarman.clew.api.ElicitResult;
import org.jwcarman.clew.api.ElicitResult.Accepted;
import org.jwcarman.clew.api.ElicitResult.Cancelled;
import org.jwcarman.clew.api.ElicitResult.Declined;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.ProgressNotificationParams;
import org.jwcarman.specular.TypeRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@link ClewContext} of one request, bound to the thread that creates it: the handler's own.
 *
 * <p>{@link #progress} sends {@code notifications/progress} through the request's sink when the
 * request carried a {@code progressToken}, and does nothing otherwise. A value not greater than the
 * last one sent is dropped, with one WARN per request, since the spec says progress increases. A
 * report after a cancel is dropped at DEBUG. {@link #isCancelled} is true once the transport
 * cancelled the request (the sink's {@link ResponseSink#cancelRequested()}, which a swallowed
 * interrupt does not clear) or the handler's thread is interrupted.
 *
 * <p>{@code step} and {@code elicit} run in the request's {@link Round}, which keeps the journal
 * and its replay rules; this class checks the thread and the arguments, and turns a declined or
 * cancelled answer into {@link ClewElicitationDeclinedException} for {@code elicitOrThrow}.
 *
 * <p>Only the creating thread may report progress (the sink is not thread-safe) or make a journaled
 * call (the round is not thread-safe), so the state needs no lock: every method but {@link
 * #isCancelled} and {@link #identity}, which reads an immutable value, throws {@link
 * IllegalStateException} on any other thread.
 */
public final class HandlerContext implements ClewContext {

  private static final Logger LOG = LoggerFactory.getLogger(HandlerContext.class);
  private static final String PROGRESS = "notifications/progress";
  private static final String STEP = "step";
  private static final String ELICIT = "elicit";
  private static final String ELICIT_OR_THROW = "elicitOrThrow";

  private final ClewIdentity identity;
  private final JsonNode progressToken;
  private final ResponseSink sink;
  private final String handlerLabel;
  private final ObjectMapper wire;
  private final Round round;
  private final boolean taskRun;
  private final Thread owner = Thread.currentThread();
  private double last = Double.NaN;
  private boolean warned;

  /**
   * Creates the context on the handler's thread.
   *
   * @param identity the caller's identity, {@link ClewIdentity#ANONYMOUS} when unauthenticated
   * @param progressToken the request's {@code _meta.progressToken}, or null if it has none
   * @param sink the request's sink
   * @param handlerLabel names the handler in the log, such as {@code "Tool 'import'"}
   * @param wire clew's own mapper, which writes the notification params
   * @param round the request's round, in which steps and elicits run
   */
  public HandlerContext(
      ClewIdentity identity,
      JsonNode progressToken,
      ResponseSink sink,
      String handlerLabel,
      ObjectMapper wire,
      Round round) {
    this(identity, progressToken, sink, handlerLabel, wire, round, false);
  }

  /**
   * Creates the context on the handler's thread.
   *
   * @param identity the caller's identity, {@link ClewIdentity#ANONYMOUS} when unauthenticated
   * @param progressToken the request's {@code _meta.progressToken}, or null if it has none
   * @param sink the request's sink
   * @param handlerLabel names the handler in the log, such as {@code "Tool 'import'"}
   * @param wire clew's own mapper, which writes the notification params
   * @param round the request's round, in which steps and elicits run
   * @param taskRun true if the handler runs as a step of a task, not for a live request
   */
  public HandlerContext(
      ClewIdentity identity,
      JsonNode progressToken,
      ResponseSink sink,
      String handlerLabel,
      ObjectMapper wire,
      Round round,
      boolean taskRun) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.progressToken = progressToken;
    this.sink = Objects.requireNonNull(sink, "sink");
    this.handlerLabel = Objects.requireNonNull(handlerLabel, "handlerLabel");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.round = Objects.requireNonNull(round, "round");
    this.taskRun = taskRun;
  }

  /** Whether the handler runs as a step of a task (a run, a resume or a takeover). */
  public boolean taskRun() {
    return taskRun;
  }

  /** The round this context's steps and elicits run in. */
  public Round round() {
    return round;
  }

  @Override
  public ClewIdentity identity() {
    return identity;
  }

  @Override
  public void progress(Progress progress) {
    Objects.requireNonNull(progress, "progress");
    requireOwner("progress");
    if (progressToken == null) {
      return;
    }
    if (isCancelled()) {
      // The client no longer wants this request's output; nothing is streamed to it.
      LOG.debug(
          "{} reported progress after its request was cancelled; the report was dropped",
          handlerLabel);
      return;
    }
    if (progress.progress() <= last) {
      if (!warned) {
        warned = true;
        LOG.warn(
            "{} reported progress {} after {}; progress must increase, so the report was dropped"
                + " (later drops in this request are not logged)",
            handlerLabel,
            progress.progress(),
            last);
      }
      return;
    }
    // The token is echoed as the client sent it: a JSON string or integer, never re-typed.
    ProgressNotificationParams params =
        new ProgressNotificationParams(
            null, progressToken, progress.progress(), progress.total(), progress.message());
    sink.notify(new JsonRpcNotification(PROGRESS, wire.valueToTree(params)));
    last = progress.progress();
  }

  @Override
  public boolean isCancelled() {
    return sink.cancelRequested() || owner.isInterrupted();
  }

  @Override
  public <T> T step(String name, Class<T> type, Supplier<T> work) {
    requireOwner(STEP);
    Objects.requireNonNull(work, "work");
    return round.step(name, type, key -> work.get());
  }

  @Override
  public <T> T step(String name, Class<T> type, Function<StepKey, T> work) {
    requireOwner(STEP);
    return round.step(name, type, work);
  }

  @Override
  public <T> T step(String name, TypeRef<T> type, Supplier<T> work) {
    requireOwner(STEP);
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(work, "work");
    return round.step(name, type.type(), key -> work.get());
  }

  @Override
  public <T> T step(String name, TypeRef<T> type, Function<StepKey, T> work) {
    requireOwner(STEP);
    Objects.requireNonNull(type, "type");
    return round.step(name, type.type(), work);
  }

  @Override
  public <T> ElicitResult<T> elicit(String message, Class<T> type) {
    requireOwner(ELICIT);
    return round.elicit(null, message, type);
  }

  @Override
  public <T> ElicitResult<T> elicit(String name, String message, Class<T> type) {
    requireOwner(ELICIT);
    // The round reads a null name as unnamed, so a named call checks it here.
    Objects.requireNonNull(name, "name");
    return round.elicit(name, message, type);
  }

  @Override
  public <T> T elicitOrThrow(String message, Class<T> type) {
    requireOwner(ELICIT_OR_THROW);
    return valueOf(round.elicit(null, message, type));
  }

  @Override
  public <T> T elicitOrThrow(String name, String message, Class<T> type) {
    requireOwner(ELICIT_OR_THROW);
    Objects.requireNonNull(name, "name");
    return valueOf(round.elicit(name, message, type));
  }

  @Override
  public <T> ElicitResult<T> elicit(
      String name, String message, Class<T> type, ElicitOptions options) {
    requireOwner(ELICIT);
    Objects.requireNonNull(name, "name");
    return round.elicit(name, message, type, options);
  }

  @Override
  public <T> T elicitOrThrow(String name, String message, Class<T> type, ElicitOptions options) {
    requireOwner(ELICIT_OR_THROW);
    Objects.requireNonNull(name, "name");
    return valueOf(round.elicit(name, message, type, options));
  }

  private static <T> T valueOf(ElicitResult<T> result) {
    return switch (result) {
      case Accepted<T> accepted -> accepted.value();
      case Declined<T> _ -> throw ClewElicitationDeclinedException.declined();
      case Cancelled<T> _ -> throw ClewElicitationDeclinedException.cancelled();
    };
  }

  private void requireOwner(String method) {
    if (Thread.currentThread() != owner) {
      throw new IllegalStateException(
          "ClewContext." + method + " must be called on the handler's own thread");
    }
  }
}
