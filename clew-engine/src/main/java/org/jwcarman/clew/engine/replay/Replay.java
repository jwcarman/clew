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
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InternalError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.replay.Round.PendingInput;
import org.jwcarman.clew.model.InputRequiredResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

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
 * <p>The reason for a rejection is logged at DEBUG; a token and a principal are never logged. A
 * token sealed under a key this node does not hold is also warned about, at most once a minute;
 * each warning counts the ones held back since the last. Its key ID is in the cleartext header, so
 * anyone can forge one: a time limit, unlike a set of key IDs seen, cannot be used up.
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
  }

  /**
   * Begins a round of {@code request}: over the journal of its {@code requestState}, or as a fresh
   * execution with an empty journal when it has none, with the client's {@code inputResponses}.
   *
   * @param request the request, validated by its handler class
   * @param ctx the request's context, which gives the principal and the client's capabilities
   * @return the round
   * @throws InvalidParams if the {@code requestState} is invalid, expired or bound to another
   *     request, or the {@code inputResponses} are not an object
   */
  public Round begin(ReplayRequest request, RequestContext ctx) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(ctx, "ctx");
    JsonNode state = request.params().get(REQUEST_STATE);
    String executionId;
    Journal journal;
    if (state == null) {
      executionId = ExecutionIds.newId();
      journal = Journal.empty();
    } else {
      TokenPayload payload = open(state, request, ctx);
      executionId = payload.executionId();
      journal = payload.journal();
    }
    InputResponses responses = InputResponses.parse(request.params());
    RequestMeta meta = ctx.meta();
    return new Round(
        services, executionId, journal, responses, meta == null ? null : meta.clientCapabilities());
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
   */
  public Optional<JsonNode> settle(
      Round round, ReplayRequest request, RequestContext ctx, String label, boolean returned) {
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
    // After the suspension check: on a suspended round this rethrows the suspension.
    if (returned) {
      round.requireFullyReplayed();
    }
    return Optional.empty();
  }

  private TokenPayload open(JsonNode state, ReplayRequest request, RequestContext ctx) {
    if (!state.isString()) {
      throw reject("it is not a string", INVALID);
    }
    TokenPayload payload;
    try {
      int maxLength =
          codec.maxLength(
              request.method(),
              request.target(),
              request.arguments(),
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
    String difference = difference(payload, request, ctx);
    if (difference != null) {
      throw reject("the " + difference, MISMATCH);
    }
    return payload;
  }

  /** What differs between the token and the retry, or null when they match. */
  private static String difference(
      TokenPayload payload, ReplayRequest request, RequestContext ctx) {
    if (!payload.method().equals(request.method())) {
      return "method differs";
    }
    if (!payload.target().equals(request.target())) {
      return "target differs";
    }
    // The client's values, compared as trees: object property order does not matter.
    if (!payload.arguments().equals(request.arguments())) {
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
    long now = clock.millis();
    long next = nextUnknownKeyWarning.get();
    if (now >= next
        && nextUnknownKeyWarning.compareAndSet(
            next, now + UNKNOWN_KEY_WARNING_INTERVAL.toMillis())) {
      LOG.warn(
          "requestState was issued under a key this node does not have; nodes may hold different"
              + " keys, or this node restarted with an ephemeral key; configure"
              + " clew.replay.active-key. Key ID: {} ({} more unknown-key tokens since the last"
              + " warning)",
          InvalidRequestState.hex(keyId),
          suppressedUnknownKeys.getAndSet(0));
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
                request.arguments(),
                ctx.principal(),
                clock.instant(),
                round.executionId(),
                round.journal()));
    return services
        .wire()
        .valueToTree(InputRequiredResult.of(Map.of(pending.key(), pending.request()), token));
  }
}
