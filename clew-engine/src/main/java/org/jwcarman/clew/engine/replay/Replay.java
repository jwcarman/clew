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
package org.jwcarman.clew.engine.replay;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.internal.RandomIds;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InternalError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.observe.ClewMdc;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.replay.Round.PendingInput;
import org.jwcarman.clew.model.InputRequiredResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code requestState} carrier: it begins each round of a plain request from the client's token
 * and answers, and settles the round into the request's outcome.
 *
 * <p>A token is bound to the request that earned it. A retry must carry a token that opens, has not
 * expired ({@code clew.replay.token-ttl}), and names the same method, target, arguments and
 * principal. Every rejection is -32602:
 *
 * <ul>
 *   <li>{@code Invalid requestState} for a token that is not a string or does not open, whatever
 *       the reason, so a client learns nothing from it;
 *   <li>{@code requestState has expired} and {@code requestState does not match this request} for a
 *       token that opened, since it gives nothing away.
 * </ul>
 *
 * <p>The arguments are the client's values: the carrier carries and compares them as JSON trees and
 * never binds them. They arrive as clew's wire mapper parsed the request, every fraction as a
 * {@code double}. {@link #begin} puts them in two forms, once per request. The exact form, written
 * by the wire mapper and read back with every fraction as a {@code BigDecimal}, as a token opens
 * it, is compared with the token's and sealed in the next token; {@code 1e10} is the decimal {@code
 * 1.0E+10} there. The bound form, written by the wire mapper and read back as it parses a request,
 * is given to the handler class as {@link Round#arguments()}, so the application's mapper decides
 * untyped number types as it does without a token. A retry that matched binds the same values as
 * the round that issued its token. A value that does not survive the trip unchanged still matches
 * on retry: a number too large for a {@code double} was parsed as an infinite {@code double}, which
 * is written as the string {@code "Infinity"} in both forms. Otherwise the comparison is strict:
 * {@code 1} and {@code 1.0} differ, and so do a {@code null} and a missing property.
 *
 * <p>A token is not single-use: within its TTL a client can send it again, and the round replays
 * from the same journal. An anonymous token is a bearer capability, since any anonymous caller
 * holding it can continue the execution. The protection is the stable {@code StepKey}: a step that
 * runs again gets the same key, which handlers pass downstream as an idempotency key. Exactly-once
 * side effects without downstream keys need a task.
 *
 * <p>The reason for a rejection is logged at DEBUG; a token and a principal are never logged. A
 * token sealed under a key this node does not hold is also warned about, at most once a minute;
 * each warning counts the ones held back since the last. Its key ID is in the cleartext header, so
 * anyone can forge one: a time limit, unlike a set of key IDs seen, cannot be used up. A flood of
 * forged tokens can make each minute's warning name a key ID of the attacker's choosing, but its
 * count of held-back tokens still shows the flood. A clock that steps back allows a warning at
 * once, rather than holding them back until it catches up.
 *
 * <p>A replay is thread-safe.
 */
public final class Replay {

  /** The least time between two unknown-key warnings. */
  static final Duration UNKNOWN_KEY_WARNING_INTERVAL = Duration.ofMinutes(1);

  private static final Logger LOG = LoggerFactory.getLogger(Replay.class);
  private static final String REQUEST_STATE = "requestState";
  private static final String INVALID = "Invalid requestState";
  private static final String EXPIRED = "requestState has expired";
  private static final String MISMATCH = "requestState does not match this request";
  private static final String REJECTED = "Rejected requestState: {}";

  private final RequestStateCodec codec;
  private final Round.Services services;
  private final Clock clock;
  private final ExactJson exact;
  private final AtomicLong nextUnknownKeyWarning = new AtomicLong(Long.MIN_VALUE);
  private final AtomicLong suppressedUnknownKeys = new AtomicLong();

  /**
   * Creates a replay.
   *
   * @param codec seals and opens tokens
   * @param services what every round needs; its settings give the token TTL and the journal cap
   * @param clock the time tokens are issued and checked at
   */
  public Replay(RequestStateCodec codec, Round.Services services, Clock clock) {
    this.codec = Objects.requireNonNull(codec, "codec");
    this.services = Objects.requireNonNull(services, "services");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.exact = new ExactJson(services.wire());
  }

  /**
   * The observations this replay's rounds report to; handlers name their request's target there.
   */
  public ClewObservations observations() {
    return services.observations();
  }

  /**
   * Begins a round of {@code request}: over the journal of its {@code requestState}, or as a fresh
   * execution with an empty journal when it has none, with the client's {@code inputResponses}.
   *
   * @param request the request, validated by its handler class
   * @param ctx the request's context, which gives the principal and the client's capabilities
   * @return the round; the handler binds its {@link Round#arguments() arguments}, not the request's
   * @throws InvalidParams if the {@code requestState} is invalid, expired or bound to another
   *     request, or the {@code inputResponses} are not an object
   */
  public Round begin(ReplayRequest request, RequestContext ctx) {
    return begin(request, ctx, false);
  }

  /**
   * Begins a round of {@code request}, as {@link #begin(ReplayRequest, RequestContext)} does, that
   * may hand off to a task: with {@code handOffAtFirstStep}, the first step that is not already
   * journaled stops the round before its work runs, and {@link #settle(Round, ReplayRequest,
   * RequestContext, String, boolean, TaskHandoff) settle} starts the task.
   *
   * @param request the request, validated by its handler class
   * @param ctx the request's context, which gives the principal and the client's capabilities
   * @param handOffAtFirstStep whether the round hands off to a task at its first fresh step
   * @return the round; the handler binds its {@link Round#arguments() arguments}, not the request's
   * @throws InvalidParams if the {@code requestState} is invalid, expired or bound to another
   *     request, or the {@code inputResponses} are not an object
   */
  public Round begin(ReplayRequest request, RequestContext ctx, boolean handOffAtFirstStep) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(ctx, "ctx");
    // Compared and sealed exactly, as a token opens them; bound as the wire mapper parses them.
    JsonNode arguments = exact.canonical(request.arguments());
    ObjectMapper wire = services.wire();
    JsonNode bound = wire.readTree(wire.writeValueAsBytes(request.arguments()));
    JsonNode state = request.params().get(REQUEST_STATE);
    String executionId;
    Journal journal;
    if (state == null) {
      executionId = RandomIds.newId();
      journal = Journal.empty();
    } else {
      // A token holds the canonical tree as written, which can be longer than the client's text:
      // 1e10, say, is written 1.0E+10.
      int argumentsBytes = exact.write(arguments).length;
      TokenPayload payload = open(state, request, arguments, argumentsBytes, ctx);
      executionId = payload.executionId();
      journal = payload.journal();
    }
    // Not secret (§8.4 sends it downstream); the engine's MDC scope puts back what was there.
    MDC.put(ClewMdc.EXECUTION_ID, executionId);
    InputResponses responses = InputResponses.parse(request.params());
    RequestMeta meta = ctx.meta();
    return new Round(
        services,
        new Round.Execution(
            executionId,
            journal,
            responses,
            meta == null ? null : meta.clientCapabilities(),
            bound,
            arguments),
        handOffAtFirstStep);
  }

  /**
   * A round for a method with no carrier: its steps run and are never journaled, and its elicits
   * throw {@link IllegalStateException}.
   *
   * @param method the JSON-RPC method, named in the elicit failure
   */
  public Round ephemeral(String method) {
    return Round.ephemeral(services, method);
  }

  /**
   * Settles a round once its handler has returned or thrown. Each handler class calls it exactly
   * once, before it maps the handler's value or exception, so a handler that caught and swallowed
   * the round's signal or failure still gets the right outcome.
   *
   * <ol>
   *   <li>A round that failed throws its failure.
   *   <li>A round whose journal went over {@code clew.replay.max-journal-size} logs a WARN and
   *       throws -32603.
   *   <li>A suspended round gives the {@code InputRequiredResult}, with a fresh token.
   *   <li>A round that handed off to a task cannot be settled here: it throws {@link
   *       IllegalStateException}.
   *   <li>A handler that returned must have reached every recorded entry.
   * </ol>
   *
   * @param round the round the handler ran in
   * @param request the request the round began from
   * @param ctx the request's context
   * @param label the handler's label for the log, such as {@code tool 'greet'}
   * @param returned whether the handler returned normally
   * @return the {@code InputRequiredResult}, written by clew's wire mapper, if the round suspended;
   *     otherwise empty, and the handler's own value or exception stands
   * @throws JsonRpcException the round's failure, -32603 if it went over the cap, or -32602 if a
   *     handler that returned left recorded entries unreached
   * @throws IllegalStateException if the round handed off to a task
   */
  public Optional<JsonNode> settle(
      Round round, ReplayRequest request, RequestContext ctx, String label, boolean returned) {
    Objects.requireNonNull(label, "label");
    return settle(
        round,
        request,
        ctx,
        label,
        returned,
        (handedOff, req, context) -> {
          throw new IllegalStateException(label + " cannot hand off to a task");
        });
  }

  /**
   * Settles a round, as {@link #settle(Round, ReplayRequest, RequestContext, String, boolean)}
   * does, that may have handed off to a task. A round that handed off, and did not fail, go over
   * the cap or suspend first, gives what {@code handoff} returns, whether its handler let the
   * handoff propagate or swallowed it.
   *
   * @param round the round the handler ran in
   * @param request the request the round began from
   * @param ctx the request's context
   * @param label the handler's label for the log, such as {@code tool 'greet'}
   * @param returned whether the handler returned normally
   * @param handoff starts the task a round that handed off continues in
   * @return the {@code InputRequiredResult} if the round suspended, or the handoff's result if it
   *     handed off; otherwise empty, and the handler's own value or exception stands
   * @throws JsonRpcException the round's failure, -32603 if it went over the cap, or -32602 if a
   *     handler that returned left recorded entries unreached
   */
  public Optional<JsonNode> settle(
      Round round,
      ReplayRequest request,
      RequestContext ctx,
      String label,
      boolean returned,
      TaskHandoff handoff) {
    Objects.requireNonNull(round, "round");
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(ctx, "ctx");
    Objects.requireNonNull(label, "label");
    Objects.requireNonNull(handoff, "handoff");
    Optional<JsonRpcException> failure = round.failure();
    if (failure.isPresent()) {
      throw failure.get();
    }
    // Over the cap is not a failure, so it is checked on its own.
    OptionalInt overCap = round.overCap();
    if (overCap.isPresent()) {
      LOG.warn(
          "The journal of {} is {} bytes, over clew.replay.max-journal-size ({} bytes); make it a"
              + " task or record smaller step results",
          label,
          overCap.getAsInt(),
          services.settings().maxJournalBytes());
      throw new InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
    if (round.suspended()) {
      return Optional.of(inputRequired(round, request, ctx));
    }
    if (round.handedOff()) {
      return Optional.of(handoff.start(round, request, ctx));
    }
    // After the suspension and handoff checks: on such a round this rethrows its signal.
    if (returned) {
      round.requireFullyReplayed();
    }
    return Optional.empty();
  }

  /**
   * Opens and checks the request's token.
   *
   * @param arguments the request's canonical arguments
   * @param argumentsBytes their length as the wire mapper writes them
   */
  private TokenPayload open(
      JsonNode state,
      ReplayRequest request,
      JsonNode arguments,
      int argumentsBytes,
      RequestContext ctx) {
    if (!state.isString()) {
      throw reject("it is not a string", INVALID);
    }
    TokenPayload payload;
    try {
      int maxLength =
          codec.maxLength(
              request.method(),
              request.target(),
              argumentsBytes,
              ctx.principal(),
              services.settings().maxJournalBytes());
      payload = codec.decode(state.stringValue(), maxLength);
    } catch (InvalidRequestState e) {
      OptionalLong keyId = e.unknownKeyId();
      if (keyId.isPresent()) {
        unknownKey(keyId.getAsLong(), e.reason());
      } else {
        LOG.debug(REJECTED, e.reason());
      }
      throw new InvalidParams(INVALID);
    }
    if (clock.instant().isAfter(payload.issuedAt().plus(services.settings().tokenTtl()))) {
      throw reject("it has expired", EXPIRED);
    }
    String difference = difference(payload, request, arguments, ctx);
    if (difference != null) {
      throw reject("the " + difference, MISMATCH);
    }
    return payload;
  }

  /**
   * What differs between the token and the retry, or null when they match.
   *
   * @param arguments the retry's canonical arguments
   */
  private static String difference(
      TokenPayload payload, ReplayRequest request, JsonNode arguments, RequestContext ctx) {
    if (!payload.method().equals(request.method())) {
      return "method differs";
    }
    if (!payload.target().equals(request.target())) {
      return "target differs";
    }
    // The client's values, compared as trees: object property order does not matter.
    if (!payload.arguments().equals(arguments)) {
      return "arguments differ";
    }
    if (!Objects.equals(payload.principal(), ctx.principal())) {
      return "principal differs";
    }
    return null;
  }

  private static InvalidParams reject(String reason, String message) {
    LOG.debug(REJECTED, reason);
    return new InvalidParams(message);
  }

  /**
   * Warns about a token under an unknown key, unless another warning was logged in the last
   * interval; then it is counted and logged at DEBUG. Of concurrent callers, only the one that
   * moves the next-warning time on warns.
   */
  private void unknownKey(long keyId, String reason) {
    long interval = UNKNOWN_KEY_WARNING_INTERVAL.toMillis();
    // The order is load-bearing: next is read before now. Whoever set next read the clock before
    // setting it, so a now read afterwards is no earlier (unless the clock really stepped back),
    // and a next-warning time more than an interval ahead means a backward step, not a stale now.
    // Had now been read first, a caller preempted between the reads could see another caller's
    // fresh next against its own old now, take it for a backward step and warn a second time. If
    // another caller moves next after these reads, the compare-and-set fails and nothing is
    // warned. The held-back count is only approximate: an increment can race the reset.
    long next = nextUnknownKeyWarning.get();
    long now = clock.millis();
    boolean due = now >= next || next - now > interval;
    if (due && nextUnknownKeyWarning.compareAndSet(next, now + interval)) {
      long heldBack = suppressedUnknownKeys.getAndSet(0);
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "requestState was issued under a key this node does not have; nodes may hold"
                + " different keys, or this node restarted with an ephemeral key; configure"
                + " clew.replay.active-key. Key ID: {} ({} more unknown-key tokens since the last"
                + " warning)",
            InvalidRequestState.hex(keyId),
            heldBack);
      }
    } else {
      suppressedUnknownKeys.incrementAndGet();
      LOG.debug(REJECTED, reason);
    }
  }

  private JsonNode inputRequired(Round round, ReplayRequest request, RequestContext ctx) {
    PendingInput pending = round.pendingInput().orElseThrow();
    String token =
        codec.encode(
            new TokenPayload(
                request.method(),
                request.target(),
                round.sealedArguments(),
                ctx.principal(),
                clock.instant(),
                round.executionId(),
                round.journal()));
    return services
        .wire()
        .valueToTree(InputRequiredResult.of(Map.of(pending.key(), pending.request()), token));
  }
}
