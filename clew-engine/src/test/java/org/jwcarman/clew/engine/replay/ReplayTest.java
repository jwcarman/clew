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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.elicit.ElicitForm;
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.elicit.ElicitResult.Accepted;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InternalError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ProtocolError;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ReplayTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOOLS_CALL = "tools/call";
  private static final String GREET = "greet";
  private static final String ARGS = "{\"greeting\":\"Hi\"}";
  private static final String KEY = "user_name";
  private static final String MESSAGE = "What is your name?";
  private static final String LABEL = "tool 'greet'";
  private static final String ADA =
      "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";
  private static final String INVALID = "Invalid requestState";
  private static final String EXPIRED = "requestState has expired";
  private static final String MISMATCH = "requestState does not match this request";
  private static final String PRINCIPAL = "principal-7f3a";
  private static final String UNKNOWN_KEY_WARNING =
      "requestState was issued under a key this node does not have; nodes may hold different"
          + " keys, or this node restarted with an ephemeral key; configure an"
          + " encryption key, usually with clew.encryption.active-key. Key ID: ";

  record Name(String name) {}

  record Confirm(boolean ok) {}

  record Trip(String city, int count) {}

  record Quote(BigDecimal price) {}

  record Fare(BigDecimal unitPrice, String currencyCode) {}

  record Tip(BigDecimal tipAmount) {}

  /**
   * A clock the tests move by hand. A hook set with {@link #onNextRead} runs once, inside the next
   * read, after the value read is taken: as if the reader were preempted right after its read.
   */
  static final class MutableClock extends Clock {

    private Instant now;
    private Runnable onNextRead;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    void onNextRead(Runnable hook) {
      onNextRead = hook;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("A test clock has one zone");
    }

    @Override
    public Instant instant() {
      Instant value = now;
      Runnable hook = onNextRead;
      onNextRead = null;
      if (hook != null) {
        hook.run();
      }
      return value;
    }
  }

  /** What a handler and settle made of one request. */
  record Outcome(Round round, Optional<JsonNode> settled, String value) {

    String requestState() {
      return settled.orElseThrow().get("requestState").stringValue();
    }
  }

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-18T12:00:00.123Z"));
  private final String activeKey = TestReplays.key();
  private final AtomicInteger lookups = new AtomicInteger();
  private Replay replay = replay(65_536);

  private final Logger replayLogger = (Logger) LoggerFactory.getLogger(Replay.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_replay_logs() {
    originalLevel = replayLogger.getLevel();
    originalAdditive = replayLogger.isAdditive();
    replayLogger.setLevel(Level.DEBUG);
    replayLogger.setAdditive(false);
    logs.start();
    replayLogger.addAppender(logs);
  }

  @AfterEach
  void release_replay_logs() {
    replayLogger.detachAppender(logs);
    replayLogger.setLevel(originalLevel);
    replayLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private List<String> logged(Level level) {
    return logs.list.stream()
        .filter(e -> e.getLevel() == level)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private Replay replay(int cap) {
    return replay(EncryptionKeys.of(activeKey, List.of()), cap);
  }

  private Replay replay(EncryptionKeys keys, int cap) {
    return new Replay(
        new RequestStateCodec(keys, JSON),
        new Round.Services(
            new ElicitationShapes(JSON),
            JSON,
            JSON,
            new ReplaySettings(Duration.ofMinutes(10), cap)),
        clock);
  }

  private static RequestContext context(String principal) {
    ObjectNode capabilities = (ObjectNode) JSON.readTree("{\"elicitation\":{}}");
    return new RequestContext(
        new RequestMeta("2026-07-28", capabilities, null),
        principal == null
            ? ClewIdentity.ANONYMOUS
            : new ClewIdentity(null, principal, ClewClaims.NONE),
        Map.of(),
        Map.of());
  }

  private static final RequestContext ANONYMOUS = context(null);

  private static ObjectNode params(String requestState, String inputResponses) {
    ObjectNode params = JSON.createObjectNode();
    if (requestState != null) {
      params.put("requestState", requestState);
    }
    if (inputResponses != null) {
      params.set("inputResponses", JSON.readTree(inputResponses));
    }
    return params;
  }

  private static ReplayRequest call(String tool, String arguments, ObjectNode params) {
    return ReplayRequest.of(TOOLS_CALL, tool, JSON.readTree(arguments), params);
  }

  private static ReplayRequest request(String requestState, String inputResponses) {
    return call(GREET, ARGS, params(requestState, inputResponses));
  }

  /** Looks something up, then asks for the user's name. */
  private String greeter(Round round) {
    String id = round.step("lookup", String.class, key -> "id-" + lookups.incrementAndGet());
    ElicitResult<Name> answer = round.elicit(KEY, MESSAGE, Name.class);
    return answer instanceof Accepted<Name> accepted
        ? "Hello " + accepted.value().name() + " (" + id + ")"
        : "No name";
  }

  /** Runs a handler as a handler class does: the handler, then one settle. */
  private Outcome run(ReplayRequest request, RequestContext ctx, Function<Round, String> handler) {
    Round round = replay.begin(request, ctx, false);
    String value = null;
    RuntimeException thrown = null;
    try {
      value = handler.apply(round);
    } catch (RuntimeException e) {
      thrown = e;
    }
    Optional<JsonNode> settled = replay.settle(round, request, ctx, LABEL, thrown == null, null);
    if (settled.isEmpty() && thrown != null) {
      throw thrown;
    }
    return new Outcome(round, settled, value);
  }

  private Outcome handle(ReplayRequest request, RequestContext ctx) {
    return run(request, ctx, this::greeter);
  }

  /** The first round's {@code requestState}, issued to {@code ctx}. */
  private String firstState(RequestContext ctx) {
    return handle(request(null, null), ctx).requestState();
  }

  private static void assertInvalidParams(Throwable thrown, String message) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            InvalidParams.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
              assertThat(e.data()).isNull();
            })
        .hasMessage(message);
  }

  private void assertRejected(ReplayRequest request, RequestContext ctx, String message) {
    assertInvalidParams(catchThrowable(() -> replay.begin(request, ctx, false)), message);
  }

  /** A token with a well-formed version 1 header naming {@code keyId}, and garbage after it. */
  private static String underKey(long keyId) {
    byte[] bytes = ByteBuffer.allocate(1 + 8 + 12 + 16 + 4).put((byte) 1).putLong(keyId).array();
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  @Nested
  class First_round {

    @Test
    void first_round_without_state_gets_a_fresh_execution() {
      Round first = replay.begin(request(null, null), ANONYMOUS, false);
      Round second = replay.begin(request(null, null), ANONYMOUS, false);

      assertThat(first.executionId()).hasSize(22).isNotEqualTo(second.executionId());
      assertThat(first.journal()).isEqualTo(Journal.empty());
      assertThat(first.suspended()).isFalse();
    }

    @Test
    void suspended_round_returns_input_required_with_request_state() {
      Outcome outcome = handle(request(null, null), ANONYMOUS);

      JsonNode result = outcome.settled().orElseThrow();
      assertThat(result.propertyNames())
          .containsExactly("resultType", "inputRequests", "requestState");
      assertThat(result.get("resultType").stringValue()).isEqualTo("input_required");
      JsonNode request = result.get("inputRequests").get(KEY);
      assertThat(result.get("inputRequests").propertyNames()).containsExactly(KEY);
      assertThat(request.get("method").stringValue()).isEqualTo("elicitation/create");
      assertThat(request.get("params").get("message").stringValue()).isEqualTo(MESSAGE);
      assertThat(request.get("params").get("requestedSchema"))
          .isEqualTo(new ElicitationShapes(JSON).shape(Name.class).requestedSchema());
      assertThat(result.get("requestState").isString()).isTrue();
      assertThat(outcome.value()).isNull();
    }

    @Test
    void the_token_carries_the_request_the_principal_the_time_and_the_journal() {
      Outcome outcome = handle(request(null, null), context(PRINCIPAL));

      TokenPayload payload =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .decode(outcome.requestState(), Integer.MAX_VALUE);

      assertThat(payload)
          .isEqualTo(
              new TokenPayload(
                  TOOLS_CALL,
                  GREET,
                  JSON.readTree(ARGS),
                  new ClewIdentity(null, PRINCIPAL, ClewClaims.NONE).key(),
                  clock.instant(),
                  outcome.round().executionId(),
                  outcome.round().journal()));
      assertThat(payload.journal().pending()).isPresent();
    }

    @Test
    void an_answer_without_state_completes_a_fresh_execution() {
      Outcome outcome = handle(request(null, ADA), ANONYMOUS);

      assertThat(outcome.settled()).isEmpty();
      assertThat(outcome.value()).isEqualTo("Hello Ada (id-1)");
    }

    @Test
    void input_responses_that_are_not_an_object_are_rejected() {
      ReplayRequest request =
          call(GREET, ARGS, (ObjectNode) JSON.readTree("{\"inputResponses\":[]}"));

      assertRejected(request, ANONYMOUS, "inputResponses must be an object");
    }

    @Test
    void the_round_asks_with_this_requests_capabilities() {
      ReplayRequest request = request(null, null);
      RequestContext none =
          new RequestContext(
              new RequestMeta("2026-07-28", JSON.createObjectNode(), null),
              null,
              Map.of(),
              Map.of());
      Round round = replay.begin(request, none, false);

      Throwable thrown = catchThrowable(() -> greeter(round));

      assertThat(thrown)
          .isInstanceOfSatisfying(
              ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY));
    }

    @Test
    void a_context_without_meta_has_no_capabilities() {
      Round round = replay.begin(request(null, null), RequestContext.of(null), false);

      Throwable thrown = catchThrowable(() -> greeter(round));

      assertThat(thrown).isInstanceOf(ProtocolError.class);
    }
  }

  @Nested
  class Retry {

    @Test
    void retry_with_state_and_answer_completes_and_keeps_execution_id() {
      Outcome first = handle(request(null, null), ANONYMOUS);

      Outcome second = handle(request(first.requestState(), ADA), ANONYMOUS);

      assertThat(second.settled()).isEmpty();
      assertThat(second.value()).isEqualTo("Hello Ada (id-1)");
      assertThat(second.round().executionId()).isEqualTo(first.round().executionId());
      assertThat(lookups).hasValue(1);
    }

    @Test
    void retry_with_state_and_no_answer_asks_again() {
      Outcome first = handle(request(null, null), ANONYMOUS);

      Outcome second = handle(request(first.requestState(), null), ANONYMOUS);

      assertThat(second.settled()).isPresent();
      assertThat(second.round().executionId()).isEqualTo(first.round().executionId());
      assertThat(second.round().journal()).isEqualTo(first.round().journal());
      assertThat(lookups).hasValue(1);
    }

    @Test
    void second_round_state_differs_from_first() {
      Function<Round, String> twoQuestions =
          round -> {
            greeter(round);
            ElicitResult<Confirm> confirm = round.elicit("confirm", "Sure?", Confirm.class);
            return confirm instanceof Accepted<Confirm> accepted && accepted.value().ok()
                ? "confirmed"
                : "not confirmed";
          };
      Outcome first = run(request(null, null), ANONYMOUS, twoQuestions);

      Outcome second = run(request(first.requestState(), ADA), ANONYMOUS, twoQuestions);
      Outcome third =
          run(
              request(
                  second.requestState(),
                  "{\"confirm\":{\"action\":\"accept\",\"content\":{\"ok\":true}}}"),
              ANONYMOUS,
              twoQuestions);

      assertThat(second.requestState()).isNotEqualTo(first.requestState());
      assertThat(second.settled().orElseThrow().get("inputRequests").propertyNames())
          .containsExactly("confirm");
      assertThat(third.value()).isEqualTo("confirmed");
      assertThat(lookups).hasValue(1);
    }

    @Test
    void same_principal_is_accepted() {
      String state = firstState(context(PRINCIPAL));

      assertThat(handle(request(state, ADA), context(PRINCIPAL)).value())
          .isEqualTo("Hello Ada (id-1)");
    }
  }

  @Nested
  class Expiry {

    @Test
    void expired_state_is_rejected() {
      String state = firstState(ANONYMOUS);
      clock.advance(Duration.ofMinutes(10).plusMillis(1));

      assertRejected(request(state, ADA), ANONYMOUS, EXPIRED);
      assertThat(logged(Level.DEBUG)).containsExactly("Rejected requestState: it has expired");
    }

    @Test
    void state_at_exactly_ttl_is_accepted() {
      String state = firstState(ANONYMOUS);
      clock.advance(Duration.ofMinutes(10));

      assertThat(handle(request(state, ADA), ANONYMOUS).value()).isEqualTo("Hello Ada (id-1)");
    }

    @Test
    void the_ttl_comes_from_the_settings() {
      replay =
          new Replay(
              new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON),
              new Round.Services(
                  new ElicitationShapes(JSON),
                  JSON,
                  JSON,
                  new ReplaySettings(Duration.ofSeconds(5), 65_536)),
              clock);
      String state = firstState(ANONYMOUS);
      clock.advance(Duration.ofSeconds(5).plusMillis(1));

      assertRejected(request(state, ADA), ANONYMOUS, EXPIRED);
    }

    @Test
    void expiry_is_checked_before_the_request_binding() {
      String state = firstState(ANONYMOUS);
      clock.advance(Duration.ofMinutes(11));

      assertRejected(call("other", ARGS, params(state, ADA)), ANONYMOUS, EXPIRED);
    }
  }

  @Nested
  class Binding {

    private String stateFor(String arguments) {
      return handle(call(GREET, arguments, params(null, null)), ANONYMOUS).requestState();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\":1e400}", "{\"a\":-1e400}", "{\"a\":[1e400,{\"b\":-1e999}]}"})
    void arguments_that_overflow_a_double_match_on_retry(String arguments) {
      String state = stateFor(arguments);

      assertThat(handle(call(GREET, arguments, params(state, ADA)), ANONYMOUS).value())
          .isEqualTo("Hello Ada (id-1)");
    }

    @Test
    void the_round_carries_the_canonical_arguments_for_the_handler() {
      String overflow = "{\"a\":1e400}";
      Outcome first = handle(call(GREET, overflow, params(null, null)), ANONYMOUS);

      Round retry =
          replay.begin(call(GREET, overflow, params(first.requestState(), ADA)), ANONYMOUS, false);

      JsonNode canonical = JSON.readTree("{\"a\":\"Infinity\"}");
      assertThat(first.round().arguments()).isEqualTo(canonical);
      assertThat(retry.arguments()).isEqualTo(canonical);
    }

    // The token seals the canonical tree, and opens it as the same tree: the form is a fixed point.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "1e400",
          "-1e400",
          "1e-400",
          "-0.0",
          "0.1",
          "1.0",
          "1",
          "1E2",
          "4.9e-325",
          "123456789012345678901234567890",
          "9223372036854775808",
          "1.7976931348623157e308",
          "0.30000000000000004",
          "\"\\ud800\"",
          "\"\\u0000\\u2028\"",
          "\"caf\u00e9\"",
          "[null,true,{}]"
        })
    void the_canonical_form_is_reached_in_one_trip(String value) {
      ExactJson exact = new ExactJson(JSON);
      JsonNode canonical = exact.canonical(JSON.readTree("{\"v\":" + value + "}"));
      byte[] once = exact.write(canonical);
      JsonNode again = exact.read(once);

      assertThat(again).isEqualTo(canonical);
      assertThat(exact.write(again)).isEqualTo(once);
    }

    @Test
    void a_float_is_sealed_as_a_decimal_and_matches_on_retry() {
      String arguments = "{\"a\":1e10,\"b\":0.1}";
      Outcome first = handle(call(GREET, arguments, params(null, null)), ANONYMOUS);

      Outcome retry = handle(call(GREET, arguments, params(first.requestState(), ADA)), ANONYMOUS);

      JsonNode sealed =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .decode(first.requestState(), Integer.MAX_VALUE)
              .arguments();
      assertThat(sealed.get("a").isBigDecimal()).isTrue();
      assertThat(sealed.get("a").decimalValue()).isEqualTo(new BigDecimal("1.0E+10"));
      assertThat(sealed.get("b").decimalValue()).isEqualTo(new BigDecimal("0.1"));
      assertThat(retry.value()).isEqualTo("Hello Ada (id-1)");
    }

    @Test
    void the_handler_binds_floats_as_the_wire_mapper_parsed_them() {
      String arguments = "{\"a\":1e10,\"b\":-0.0}";
      Outcome first = handle(call(GREET, arguments, params(null, null)), ANONYMOUS);

      Outcome retry = handle(call(GREET, arguments, params(first.requestState(), ADA)), ANONYMOUS);

      JsonNode bound = first.round().arguments();
      assertThat(bound.get("a").isDouble()).isTrue();
      assertThat(bound.get("a").doubleValue()).isEqualTo(1e10);
      assertThat(bound.get("b").doubleValue()).isEqualTo(-0.0);
      assertThat(retry.round().arguments()).isEqualTo(bound);
    }

    @Test
    void a_float_argument_with_an_exponent_fits_the_token_length_limit() {
      // Each 1e10 is written 1.0E+10 in the token, one character longer than the 1.0E10 a double
      // is written as: twenty of them outgrow the limit's slack for the issued-at time.
      String arguments = "{\"a\":[" + String.join(",", Collections.nCopies(20, "1e10")) + "]}";
      ReplayRequest first = call(GREET, arguments, params(null, null));
      replay = replay(handle(first, ANONYMOUS).round().journal().encodedSize());
      String state = handle(first, ANONYMOUS).requestState();

      // No answer: the journal stays exactly at the cap, so the token is as long as it can be.
      Outcome retry = handle(call(GREET, arguments, params(state, null)), ANONYMOUS);

      assertThat(retry.settled()).isPresent();
      assertThat(logged(Level.DEBUG)).isEmpty();
    }

    @Test
    void the_token_seals_the_canonical_arguments() {
      String state = stateFor("{\"a\":1e400}");

      TokenPayload payload =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .decode(state, Integer.MAX_VALUE);

      assertThat(payload.arguments()).isEqualTo(JSON.readTree("{\"a\":\"Infinity\"}"));
    }

    @Test
    void one_and_one_point_zero_are_a_mismatch() {
      String state = stateFor("{\"a\":1}");

      assertRejected(call(GREET, "{\"a\":1.0}", params(state, ADA)), ANONYMOUS, MISMATCH);
    }

    @Test
    void null_and_missing_are_a_mismatch() {
      String state = stateFor("{\"a\":null}");

      assertRejected(call(GREET, "{}", params(state, ADA)), ANONYMOUS, MISMATCH);
    }

    @Test
    void different_tool_name_is_rejected() {
      String state = firstState(ANONYMOUS);

      assertRejected(call("farewell", ARGS, params(state, ADA)), ANONYMOUS, MISMATCH);
      assertThat(logged(Level.DEBUG)).containsExactly("Rejected requestState: the target differs");
    }

    @Test
    void different_method_is_rejected() {
      String state = firstState(ANONYMOUS);
      ReplayRequest prompt =
          ReplayRequest.of("prompts/get", GREET, JSON.readTree(ARGS), params(state, ADA));

      assertRejected(prompt, ANONYMOUS, MISMATCH);
      assertThat(logged(Level.DEBUG)).containsExactly("Rejected requestState: the method differs");
    }

    @Test
    void different_arguments_are_rejected() {
      String state = firstState(ANONYMOUS);

      assertRejected(
          call(GREET, "{\"greeting\":\"Hello\"}", params(state, ADA)), ANONYMOUS, MISMATCH);
      assertThat(logged(Level.DEBUG))
          .containsExactly("Rejected requestState: the arguments differ");
    }

    @Test
    void arguments_are_compared_structurally() {
      String state =
          handle(call(GREET, "{\"a\":1,\"b\":[2]}", params(null, null)), ANONYMOUS).requestState();
      ReplayRequest reordered = call(GREET, "{\"b\":[2],\"a\":1}", params(state, ADA));

      assertThat(handle(reordered, ANONYMOUS).value()).isEqualTo("Hello Ada (id-1)");
    }

    @Test
    void authenticated_retry_of_anonymous_state_is_rejected() {
      String state = firstState(ANONYMOUS);

      assertRejected(request(state, ADA), context(PRINCIPAL), MISMATCH);
      assertThat(logged(Level.DEBUG))
          .containsExactly("Rejected requestState: the principal differs");
    }

    @Test
    void anonymous_retry_of_authenticated_state_is_rejected() {
      String state = firstState(context(PRINCIPAL));

      assertRejected(request(state, ADA), ANONYMOUS, MISMATCH);
    }

    @Test
    void other_principal_is_rejected() {
      String state = firstState(context("alice"));

      assertRejected(request(state, ADA), context("mallory"), MISMATCH);
    }
  }

  @Nested
  class Exact_numbers {

    private static final String CONFIRMED =
        "{\"confirm\":{\"action\":\"accept\",\"content\":{\"ok\":true}}}";

    /** Quotes a price, asks to book at it, and books. */
    private Function<Round, String> booking(String price) {
      return round -> {
        Quote quote = round.step("quote", Quote.class, key -> new Quote(new BigDecimal(price)));
        round.elicit("confirm", "Book at " + quote.price() + "?", Confirm.class);
        return "Booked at " + quote.price();
      };
    }

    private static String asked(Outcome outcome, String key) {
      return outcome
          .settled()
          .orElseThrow()
          .get("inputRequests")
          .get(key)
          .get("params")
          .get("message")
          .stringValue();
    }

    @Test
    void a_decimal_step_result_is_the_same_in_every_round() {
      Outcome first = run(request(null, null), ANONYMOUS, booking("12.50"));

      Outcome second = run(request(first.requestState(), CONFIRMED), ANONYMOUS, booking("99.99"));

      assertThat(asked(first, "confirm")).isEqualTo("Book at 12.50?");
      assertThat(second.value()).isEqualTo("Booked at 12.50");
    }

    @Test
    void a_step_result_beyond_a_doubles_digits_keeps_them() {
      Outcome first = run(request(null, null), ANONYMOUS, booking("12345678901234567.89"));

      Outcome second = run(request(first.requestState(), CONFIRMED), ANONYMOUS, booking("0"));

      assertThat(asked(first, "confirm")).isEqualTo("Book at 12345678901234567.89?");
      assertThat(second.value()).isEqualTo("Booked at 12345678901234567.89");
    }

    @Test
    void the_first_round_records_what_the_token_opens_byte_for_byte() {
      Outcome first = run(request(null, null), ANONYMOUS, booking("12.50"));

      Journal opened =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .decode(first.requestState(), Integer.MAX_VALUE)
              .journal();

      assertThat(opened).isEqualTo(first.round().journal());
      assertThat(JSON.writeValueAsBytes(opened.toJson()))
          .isEqualTo(JSON.writeValueAsBytes(first.round().journal().toJson()));
    }

    @Test
    void a_binding_mapper_unlike_the_wire_replays_exactly() {
      JsonMapper binding =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      replay =
          new Replay(
              new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON),
              new Round.Services(
                  new ElicitationShapes(binding), binding, JSON, ReplaySettings.DEFAULTS),
              clock);
      Function<Round, String> tipping =
          round -> {
            Fare fare =
                round.step("fare", Fare.class, key -> new Fare(new BigDecimal("12.50"), "USD"));
            ElicitResult<Tip> tip =
                round.elicit("tip", "Fare " + fare.unitPrice() + "; tip?", Tip.class);
            BigDecimal amount = ((Accepted<Tip>) tip).value().tipAmount();
            round.elicit(
                "confirm", "Pay " + fare.unitPrice() + " + " + amount + "?", Confirm.class);
            return "Paid " + fare.unitPrice() + " " + fare.currencyCode() + " + " + amount;
          };
      Outcome first = run(request(null, null), ANONYMOUS, tipping);
      Outcome second =
          run(
              request(
                  first.requestState(),
                  "{\"tip\":{\"action\":\"accept\",\"content\":{\"tip_amount\":2.25}}}"),
              ANONYMOUS,
              tipping);

      Outcome third = run(request(second.requestState(), CONFIRMED), ANONYMOUS, tipping);

      assertThat(first.round().journal().at(0).orElseThrow().value())
          .hasToString("{\"unit_price\":12.50,\"currency_code\":\"USD\"}");
      assertThat(asked(first, "tip")).isEqualTo("Fare 12.50; tip?");
      assertThat(asked(second, "confirm")).isEqualTo("Pay 12.50 + 2.25?");
      assertThat(third.value()).isEqualTo("Paid 12.50 USD + 2.25");
    }
  }

  @Nested
  class Invalid_state {

    @Test
    void tampered_state_is_invalid_request_state() {
      String state = firstState(ANONYMOUS);

      assertRejected(request(state + "-TAMPERED", ADA), ANONYMOUS, INVALID);
    }

    @Test
    void a_flipped_byte_is_logged_at_debug_by_reason() {
      byte[] bytes = Base64.getUrlDecoder().decode(firstState(ANONYMOUS));
      bytes[bytes.length - 1] ^= 1;
      String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

      assertRejected(request(state, ADA), ANONYMOUS, INVALID);
      assertThat(logged(Level.DEBUG))
          .containsExactly("Rejected requestState: authentication failed");
      assertThat(logged(Level.WARN)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"42", "true", "null", "{}", "[\"x\"]"})
    void non_string_state_is_invalid_request_state(String json) {
      ObjectNode params = JSON.createObjectNode();
      params.set("requestState", JSON.readTree(json));

      assertRejected(call(GREET, ARGS, params), ANONYMOUS, INVALID);
      assertThat(logged(Level.DEBUG)).containsExactly("Rejected requestState: it is not a string");
    }

    @Test
    void padded_state_is_invalid_request_state() {
      String state = firstState(ANONYMOUS);

      assertRejected(request(state + "=", ADA), ANONYMOUS, INVALID);
    }

    @Test
    void state_longer_than_any_valid_token_for_the_request_is_rejected_before_decoding() {
      replay = replay(200);
      int limit =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .maxLength(TOOLS_CALL, GREET, ARGS.length(), null, 200);
      String state = "!".repeat(limit + 1);

      assertRejected(request(state, ADA), ANONYMOUS, INVALID);
      assertThat(logged(Level.DEBUG))
          .containsExactly(
              "Rejected requestState: token is too long (" + (limit + 1) + " characters)");
    }

    @Test
    void state_at_the_length_limit_is_decoded() {
      replay = replay(200);
      int limit =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .maxLength(TOOLS_CALL, GREET, ARGS.length(), PRINCIPAL, 200);
      String state = "!".repeat(limit);

      assertRejected(request(state, ADA), context(PRINCIPAL), INVALID);
      assertThat(logged(Level.DEBUG)).singleElement().asString().contains("not base64url");
    }

    @Test
    void no_message_echoes_the_token_or_principal() {
      String state = firstState(context(PRINCIPAL));
      String foreign = underKey(7);
      ReplayRequest tampered = request(state + "x", ADA);
      ReplayRequest retry = request(state, ADA);
      ReplayRequest unknown = request(foreign, ADA);
      RequestContext owner = context(PRINCIPAL);
      RequestContext other = context("other");
      List<Throwable> failures = new ArrayList<>();
      failures.add(catchThrowable(() -> replay.begin(tampered, owner, false)));
      failures.add(catchThrowable(() -> replay.begin(retry, other, false)));
      failures.add(catchThrowable(() -> replay.begin(unknown, owner, false)));
      clock.advance(Duration.ofHours(1));
      failures.add(catchThrowable(() -> replay.begin(retry, owner, false)));

      assertThat(failures)
          .hasSize(4)
          .allSatisfy(e ->
              assertThat(e)
                  .isInstanceOf(InvalidParams.class)
                  .message()
                  .doesNotContain(state)
                  .doesNotContain(foreign)
                  .doesNotContain(PRINCIPAL));
      assertThat(logs.list).hasSize(4);
      assertThat(logs.list)
          .extracting(ILoggingEvent::getFormattedMessage)
          .allSatisfy(line ->
              assertThat(line)
                  .doesNotContain(state)
                  .doesNotContain(foreign)
                  .doesNotContain(PRINCIPAL)
                  .doesNotContain("other"));
    }
  }

  @Nested
  class Unknown_key {

    private String warning(String keyId, long suppressed) {
      return UNKNOWN_KEY_WARNING
          + keyId
          + " ("
          + suppressed
          + " more unknown-key tokens since the last warning)";
    }

    @Test
    void two_tokens_within_a_minute_give_one_warn() {
      String first = firstState(ANONYMOUS);
      String second = firstState(ANONYMOUS);
      replay = replay(EncryptionKeys.ephemeral(), 65_536);
      String keyId =
          HexFormat.of()
              .toHexDigits(ByteBuffer.wrap(Base64.getUrlDecoder().decode(first), 1, 8).getLong());

      assertRejected(request(first, ADA), ANONYMOUS, INVALID);
      clock.advance(Duration.ofSeconds(59));
      assertRejected(request(second, ADA), ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN)).containsExactly(warning(keyId, 0));
      assertThat(logged(Level.DEBUG))
          .containsExactly("Rejected requestState: unknown key ID " + keyId);
    }

    @Test
    void after_a_minute_a_warn_reports_the_suppressed_count() {
      assertRejected(request(underKey(1), ADA), ANONYMOUS, INVALID);
      assertRejected(request(underKey(2), ADA), ANONYMOUS, INVALID);
      assertRejected(request(underKey(3), ADA), ANONYMOUS, INVALID);
      clock.advance(Replay.UNKNOWN_KEY_WARNING_INTERVAL);
      assertRejected(request(underKey(4), ADA), ANONYMOUS, INVALID);
      assertRejected(request(underKey(5), ADA), ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN))
          .containsExactly(warning("0000000000000001", 0), warning("0000000000000004", 2));
      assertThat(logged(Level.DEBUG))
          .containsExactly(
              "Rejected requestState: unknown key ID 0000000000000002",
              "Rejected requestState: unknown key ID 0000000000000003",
              "Rejected requestState: unknown key ID 0000000000000005");
    }

    @Test
    void a_backward_clock_step_allows_a_warn() {
      assertRejected(request(underKey(1), ADA), ANONYMOUS, INVALID);
      assertRejected(request(underKey(2), ADA), ANONYMOUS, INVALID);
      clock.advance(Duration.ofMillis(-1));
      assertRejected(request(underKey(3), ADA), ANONYMOUS, INVALID);
      assertRejected(request(underKey(4), ADA), ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN))
          .containsExactly(warning("0000000000000001", 0), warning("0000000000000003", 1));
    }

    @Test
    void a_stale_clock_read_is_not_a_backward_step() {
      assertRejected(request(underKey(1), ADA), ANONYMOUS, INVALID);
      clock.advance(Replay.UNKNOWN_KEY_WARNING_INTERVAL);
      ReplayRequest a = request(underKey(2), ADA);
      ReplayRequest b = request(underKey(3), ADA);
      // A reads the clock and is preempted; B then reads a later time and warns.
      clock.onNextRead(() -> {
        clock.advance(Duration.ofSeconds(10));
        assertRejected(b, ANONYMOUS, INVALID);
      });

      assertRejected(a, ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN))
          .containsExactly(warning("0000000000000001", 0), warning("0000000000000003", 0));
      assertThat(logged(Level.DEBUG))
          .containsExactly("Rejected requestState: unknown key ID 0000000000000002");
    }

    @Test
    void a_large_backward_clock_step_does_not_silence_the_warn_for_its_size() {
      assertRejected(request(underKey(1), ADA), ANONYMOUS, INVALID);
      clock.advance(Duration.ofDays(-30));
      assertRejected(request(underKey(2), ADA), ANONYMOUS, INVALID);
      clock.advance(Replay.UNKNOWN_KEY_WARNING_INTERVAL);
      assertRejected(request(underKey(3), ADA), ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN))
          .containsExactly(
              warning("0000000000000001", 0),
              warning("0000000000000002", 0),
              warning("0000000000000003", 0));
    }

    @Test
    void the_interval_is_one_minute() {
      assertThat(Duration.ofMinutes(1)).isEqualTo(Replay.UNKNOWN_KEY_WARNING_INTERVAL);
    }

    @Test
    void a_flood_of_forged_key_ids_cannot_stop_a_later_warn() {
      for (long keyId = 1; keyId <= 200; keyId++) {
        assertRejected(request(underKey(keyId), ADA), ANONYMOUS, INVALID);
      }
      clock.advance(Replay.UNKNOWN_KEY_WARNING_INTERVAL);
      Replay flooded = replay;
      replay = replay(EncryptionKeys.ephemeral(), 65_536);
      String genuine = firstState(ANONYMOUS);
      replay = flooded;
      String keyId =
          HexFormat.of()
              .toHexDigits(ByteBuffer.wrap(Base64.getUrlDecoder().decode(genuine), 1, 8).getLong());

      assertRejected(request(genuine, ADA), ANONYMOUS, INVALID);

      assertThat(logged(Level.WARN))
          .containsExactly(warning("0000000000000001", 0), warning(keyId, 199));
    }

    @Test
    void concurrent_callers_give_at_most_one_warn_per_window() throws InterruptedException {
      int callers = 32;
      List<ReplayRequest> requests = new ArrayList<>();
      for (long keyId = 1; keyId <= callers; keyId++) {
        requests.add(request(underKey(keyId), ADA));
      }
      CountDownLatch start = new CountDownLatch(1);
      Queue<Throwable> outcomes = new ConcurrentLinkedQueue<>();
      List<Thread> threads = new ArrayList<>();
      for (ReplayRequest request : requests) {
        threads.add(
            Thread.ofPlatform()
                .start(() -> {
                  awaitQuietly(start);
                  outcomes.add(catchThrowable(() -> replay.begin(request, ANONYMOUS, false)));
                }));
      }
      start.countDown();
      for (Thread thread : threads) {
        thread.join();
      }

      assertThat(outcomes)
          .hasSize(callers)
          .allSatisfy(e -> assertThat(e).isInstanceOf(InvalidParams.class).hasMessage(INVALID));
      assertThat(logged(Level.WARN)).hasSize(1);
      assertThat(logged(Level.DEBUG)).hasSize(callers - 1);
    }

    private static void awaitQuietly(CountDownLatch latch) {
      try {
        latch.await();
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    }

    @Test
    void the_client_sees_the_same_error_as_for_a_tampered_state() {
      String state = firstState(ANONYMOUS);
      ReplayRequest tamperedRequest = request(state + "A", ADA);
      ReplayRequest unknownRequest = request(underKey(9), ADA);
      JsonRpcException tampered =
          (JsonRpcException) catchThrowable(() -> replay.begin(tamperedRequest, ANONYMOUS, false));
      JsonRpcException unknown =
          (JsonRpcException) catchThrowable(() -> replay.begin(unknownRequest, ANONYMOUS, false));

      assertThat(unknown).isExactlyInstanceOf(tampered.getClass());
      assertThat(unknown.code()).isEqualTo(tampered.code());
      assertThat(unknown.getMessage()).isEqualTo(tampered.getMessage()).isEqualTo(INVALID);
      assertThat(unknown.data()).isNull();
      assertThat(tampered.data()).isNull();
      assertThat(unknown.getCause()).isNull();
      assertThat(unknown.getStackTrace()).isEmpty();
    }
  }

  @Nested
  class Settle {

    @Test
    void settle_requires_a_round() {
      ReplayRequest request = request(null, null);

      assertThatThrownBy(() -> replay.settle(null, request, ANONYMOUS, LABEL, true, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("round");
    }

    @Test
    void settle_requires_a_request() {
      Round round = replay.begin(request(null, null), ANONYMOUS, false);

      assertThatThrownBy(() -> replay.settle(round, null, ANONYMOUS, LABEL, true, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("request");
    }

    @Test
    void settle_requires_a_context() {
      ReplayRequest request = request(null, null);
      Round round = replay.begin(request, ANONYMOUS, false);

      assertThatThrownBy(() -> replay.settle(round, request, null, LABEL, true, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("ctx");
    }

    @Test
    void settle_requires_a_label() {
      ReplayRequest request = request(null, null);
      Round round = replay.begin(request, ANONYMOUS, false);

      assertThatThrownBy(() -> replay.settle(round, request, ANONYMOUS, null, true, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("label");
    }

    @Test
    void over_cap_is_internal_error_with_make_it_a_task_warn() {
      replay = replay(100);
      ReplayRequest request = request(null, null);

      Throwable thrown =
          catchThrowable(() ->
              run(
                  request,
                  ANONYMOUS,
                  round -> round.step("big", String.class, k -> "x".repeat(200))));

      assertThat(thrown)
          .isInstanceOfSatisfying(
              InternalError.class, e -> assertThat(e.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR))
          .hasMessage("Internal error");
      assertThat(logged(Level.WARN))
          .singleElement()
          .asString()
          .matches(
              "The journal of tool 'greet' is 2\\d\\d bytes, over clew.replay.max-journal-size"
                  + " \\(100 bytes\\); make it a task or record smaller step results");
    }

    @Test
    void swallowed_over_cap_then_tool_exception_is_internal_error_with_warn() {
      replay = replay(100);
      ReplayRequest request = request(null, null);
      Function<Round, String> swallowing =
          round -> {
            try {
              return round.step("big", String.class, k -> "x".repeat(200));
            } catch (IllegalStateException _) {
              throw new ClewToolException("could not look it up");
            }
          };

      Throwable thrown = catchThrowable(() -> run(request, ANONYMOUS, swallowing));

      assertThat(thrown).isInstanceOf(InternalError.class).hasMessage("Internal error");
      assertThat(logged(Level.WARN)).hasSize(1);
    }

    @Test
    void swallowed_over_cap_then_return_is_internal_error_with_warn() {
      replay = replay(100);
      Round round = replay.begin(request(null, null), ANONYMOUS, false);
      catchThrowable(() -> round.step("big", String.class, k -> "x".repeat(200)));
      ReplayRequest request = request(null, null);

      assertThatThrownBy(() -> replay.settle(round, request, ANONYMOUS, LABEL, true, null))
          .isInstanceOf(InternalError.class);
      assertThat(logged(Level.WARN)).hasSize(1);
    }

    @Test
    void swallowed_divergence_is_thrown_by_settle() {
      String state = firstState(ANONYMOUS);
      ReplayRequest retry = request(state, ADA);
      Function<Round, String> diverging =
          round -> {
            try {
              round.step("other", String.class, k -> "x");
            } catch (InvalidParams _) {
              return "swallowed";
            }
            return "unreachable";
          };

      Throwable thrown = catchThrowable(() -> run(retry, ANONYMOUS, diverging));

      assertInvalidParams(
          thrown,
          "Replay diverged at journal entry 0: expected step 'lookup', reached step 'other'");
    }

    @Test
    void divergence_wins_over_the_handlers_own_exception() {
      String state = firstState(ANONYMOUS);
      ReplayRequest retry = request(state, ADA);
      Function<Round, String> diverging =
          round -> {
            try {
              round.step("other", String.class, k -> "x");
            } catch (InvalidParams _) {
              throw new ClewToolException("replaced");
            }
            return "unreachable";
          };

      Throwable thrown = catchThrowable(() -> run(retry, ANONYMOUS, diverging));

      assertInvalidParams(
          thrown,
          "Replay diverged at journal entry 0: expected step 'lookup', reached step 'other'");
    }

    @Test
    void swallowed_suspension_still_returns_input_required() {
      Function<Round, String> swallowing =
          round -> {
            try {
              return greeter(round);
            } catch (RuntimeException _) {
              return "swallowed";
            }
          };

      Outcome outcome = run(request(null, null), ANONYMOUS, swallowing);

      assertThat(outcome.value()).isEqualTo("swallowed");
      assertThat(outcome.settled().orElseThrow().get("resultType").stringValue())
          .isEqualTo("input_required");
    }

    @Test
    void a_handler_that_returns_with_unreached_entries_diverges() {
      String state = firstState(ANONYMOUS);
      ReplayRequest retry = request(state, ADA);

      Throwable thrown = catchThrowable(() -> run(retry, ANONYMOUS, round -> "done early"));

      assertInvalidParams(
          thrown,
          "Replay diverged at journal entry 0: expected step 'lookup', reached the end of the"
              + " handler");
    }

    @Test
    void a_handler_that_throws_is_left_to_its_caller() {
      String state = firstState(ANONYMOUS);
      ReplayRequest retry = request(state, ADA);

      Throwable thrown =
          catchThrowable(() ->
              run(
                  retry,
                  ANONYMOUS,
                  round -> {
                    throw new ClewToolException("failed before any step");
                  }));

      assertThat(thrown).isInstanceOf(ClewToolException.class);
      assertThat(logs.list).isEmpty();
    }

    @Test
    void a_completed_round_settles_to_nothing() {
      Outcome outcome = handle(request(null, ADA), ANONYMOUS);

      assertThat(outcome.settled()).isEmpty();
      assertThat(logs.list).isEmpty();
    }
  }

  @Nested
  class Ephemeral {

    @Test
    void an_ephemeral_round_cannot_elicit() {
      Round round = replay.ephemeral("completion/complete");

      assertThatThrownBy(() -> round.elicit(KEY, MESSAGE, Name.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Elicitation is not available in completion/complete");
    }

    @Test
    void an_ephemeral_round_has_no_arguments() {
      Round round = replay.ephemeral("completion/complete");

      assertThat(round.arguments()).isEqualTo(JSON.createObjectNode());
    }

    @Test
    void an_ephemeral_round_runs_steps() {
      Round round = replay.ephemeral("completion/complete");

      String value = round.step("s", String.class, k -> "v");

      assertThat(value).isEqualTo("v");
      assertThat(round.journal()).isEqualTo(Journal.empty());
    }
  }

  @Nested
  class Replay_request {

    private final JsonNode arguments = JSON.createObjectNode();
    private final ObjectNode params = JSON.createObjectNode();

    @Test
    void of_holds_its_values() {
      ReplayRequest request = ReplayRequest.of(TOOLS_CALL, GREET, arguments, params);

      assertThat(request)
          .isEqualTo(new ReplayRequest(TOOLS_CALL, GREET, arguments, params))
          .extracting(
              ReplayRequest::method,
              ReplayRequest::target,
              ReplayRequest::arguments,
              ReplayRequest::params)
          .containsExactly(TOOLS_CALL, GREET, arguments, params);
    }

    @Test
    void method_is_required() {
      assertThatThrownBy(() -> ReplayRequest.of(null, GREET, arguments, params))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("method");
    }

    @Test
    void target_is_required() {
      assertThatThrownBy(() -> ReplayRequest.of(TOOLS_CALL, null, arguments, params))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("target");
    }

    @Test
    void arguments_are_required() {
      assertThatThrownBy(() -> ReplayRequest.of(TOOLS_CALL, GREET, null, params))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("arguments");
    }

    @Test
    void params_are_required() {
      assertThatThrownBy(() -> ReplayRequest.of(TOOLS_CALL, GREET, arguments, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("params");
    }

    @Test
    void arguments_must_be_an_object() {
      JsonNode array = JSON.createArrayNode();

      assertThatThrownBy(() -> ReplayRequest.of(TOOLS_CALL, GREET, array, params))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("arguments must be a JSON object");
    }

    @Test
    void params_must_be_an_object() {
      JsonNode array = JSON.createArrayNode();

      assertThatThrownBy(() -> ReplayRequest.of(TOOLS_CALL, GREET, arguments, array))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("params must be a JSON object");
    }
  }

  @Nested
  class Handoff {

    private static final JsonNode CREATED = JSON.readTree("{\"resultType\":\"task\"}");

    private final AtomicInteger work = new AtomicInteger();
    private final List<Round> started = new ArrayList<>();
    private final TaskHandoff handoff =
        (round, request, ctx) -> {
          started.add(round);
          return CREATED;
        };

    /** Asks for the user's name, then does the work. */
    private String worker(Round round) {
      round.elicit(KEY, MESSAGE, Name.class);
      return "worked " + round.step("work", Integer.class, key -> work.incrementAndGet());
    }

    /** Runs a handler in a round that hands off, as a task-capable handler class does. */
    private Optional<JsonNode> handOff(ReplayRequest request, Function<Round, String> handler) {
      Round round = replay.begin(request, ANONYMOUS, true);
      boolean returned = true;
      try {
        handler.apply(round);
      } catch (RuntimeException _) {
        returned = false;
      }
      return replay.settle(round, request, ANONYMOUS, LABEL, returned, handoff);
    }

    @Test
    void the_first_step_hands_off_to_the_task() {
      ReplayRequest request = request(null, ADA);

      Optional<JsonNode> settled = handOff(request, this::worker);

      assertThat(settled).contains(CREATED);
      assertThat(work).hasValue(0);
      assertThat(started).hasSize(1);
      Round round = started.getFirst();
      assertThat(round.handedOff()).isTrue();
      assertThat(round.journal().size()).isOne();
      assertThat(round.journal().at(0).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}"));
    }

    @Test
    void elicits_before_the_first_step_suspend_for_input() {
      Optional<JsonNode> first = handOff(request(null, null), this::worker);
      String state = first.orElseThrow().get("requestState").stringValue();

      Optional<JsonNode> second = handOff(request(state, ADA), this::worker);

      assertThat(first.orElseThrow().get("resultType").stringValue()).isEqualTo("input_required");
      assertThat(second).contains(CREATED);
      assertThat(started).hasSize(1);
      assertThat(started.getFirst().journal().pending()).isEmpty();
      assertThat(work).hasValue(0);
    }

    @Test
    void the_task_keeps_the_execution_id_of_the_input_rounds() {
      Optional<JsonNode> first = handOff(request(null, null), this::worker);
      String state = first.orElseThrow().get("requestState").stringValue();
      String executionId =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), JSON)
              .decode(state, Integer.MAX_VALUE)
              .executionId();

      handOff(request(state, ADA), this::worker);

      assertThat(started.getFirst().executionId()).isEqualTo(executionId);
    }

    @Test
    void a_swallowed_handoff_still_creates_the_task() {
      Function<Round, String> swallower =
          round -> {
            try {
              return worker(round);
            } catch (Exception _) {
              return "swallowed";
            }
          };

      Optional<JsonNode> settled = handOff(request(null, ADA), swallower);

      assertThat(settled).contains(CREATED);
      assertThat(started).hasSize(1);
      assertThat(work).hasValue(0);
    }

    @Test
    void a_handler_that_returns_before_any_step_is_not_handed_off() {
      Optional<JsonNode> settled = handOff(request(null, null), round -> "immediate");

      assertThat(settled).isEmpty();
      assertThat(started).isEmpty();
    }

    @Test
    void the_two_argument_begin_does_not_hand_off() {
      Outcome outcome = run(request(null, ADA), ANONYMOUS, this::worker);

      assertThat(outcome.value()).isEqualTo("worked 1");
      assertThat(outcome.round().handedOff()).isFalse();
    }

    @Test
    void settle_without_a_handoff_cannot_hand_off() {
      ReplayRequest request = request(null, ADA);
      Round round = replay.begin(request, ANONYMOUS, true);
      catchThrowable(() -> worker(round));

      assertThatThrownBy(() -> replay.settle(round, request, ANONYMOUS, LABEL, false, null))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("tool 'greet' cannot hand off to a task");
    }

    @Test
    void over_the_cap_wins_over_a_handoff() {
      replay = replay(60);
      ReplayRequest request = request(null, null);

      Throwable thrown = catchThrowable(() -> handOff(request, this::worker));

      assertThat(thrown).isExactlyInstanceOf(InternalError.class).hasMessage("Internal error");
      assertThat(started).isEmpty();
      assertThat(work).hasValue(0);
      assertThat(logged(Level.WARN))
          .singleElement()
          .asString()
          .startsWith("The journal of tool 'greet' is ");
    }

    @Test
    void a_failure_wins_over_a_handoff() {
      ReplayRequest request = request(null, "{\"user_name\":{\"action\":\"bogus\"}}");

      Throwable thrown = catchThrowable(() -> handOff(request, this::worker));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Invalid input response 'user_name'");
      assertThat(started).isEmpty();
    }
  }

  @Nested
  class Options {

    record City(String code, String name) {}

    private static final List<City> CITIES =
        List.of(new City("cle", "Cleveland"), new City("cin", "Cincinnati"));
    private static final String CLE =
        "{\"trip\":{\"action\":\"accept\",\"content\":{\"city\":\"cle\",\"count\":2}}}";
    private static final String CITY_NAME =
        "{\"trip\":{\"action\":\"accept\",\"content\":{\"city\":\"Cleveland\",\"count\":2}}}";

    private final List<Trip> seen = new ArrayList<>();

    private static ElicitForm cities(ElicitForm form) {
      return form.choose("city", CITIES, City::code, City::name);
    }

    private String trip(Round round, Consumer<ElicitForm> options) {
      ElicitResult<Trip> result = round.elicit("trip", "Where to?", Trip.class, options);
      if (result instanceof Accepted<Trip> accepted) {
        seen.add(accepted.value());
        return accepted.value().city();
      }
      return "none";
    }

    private JsonNode sentSchema(Outcome outcome) {
      return outcome
          .settled()
          .orElseThrow()
          .get("inputRequests")
          .get("trip")
          .get("params")
          .get("requestedSchema");
    }

    @Test
    void the_form_sent_carries_the_choices_and_defaults() {
      Consumer<ElicitForm> options = form -> cities(form).defaultValue("count", 3);

      Outcome first = run(request(null, null), ANONYMOUS, round -> trip(round, options));

      assertThat(sentSchema(first).at("/properties/city/oneOf/0"))
          .isEqualTo(JSON.readTree("{\"const\":\"cle\",\"title\":\"Cleveland\"}"));
      assertThat(sentSchema(first).at("/properties/count/default").asInt()).isEqualTo(3);
    }

    @Test
    void an_answer_in_the_choices_reaches_the_handler() {
      Consumer<ElicitForm> options = Options::cities;
      Outcome first = run(request(null, null), ANONYMOUS, round -> trip(round, options));

      Outcome second =
          run(request(first.requestState(), CLE), ANONYMOUS, round -> trip(round, options));

      assertThat(second.value()).isEqualTo("cle");
      assertThat(seen).containsExactly(new Trip("cle", 2));
    }

    @Test
    void answers_outside_the_choices_are_rejected_and_the_handler_never_sees_them() {
      Consumer<ElicitForm> options = Options::cities;
      Outcome first = run(request(null, null), ANONYMOUS, round -> trip(round, options));

      Throwable thrown =
          catchThrowable(() ->
              run(
                  request(first.requestState(), CITY_NAME),
                  ANONYMOUS,
                  round -> trip(round, options)));

      assertInvalidParams(thrown, "Invalid input response 'trip'");
      assertThat(seen).isEmpty();
      assertThat(thrown.getMessage()).doesNotContain("Cleveland");
    }

    @Test
    void the_rejection_is_the_same_as_for_any_other_bad_answer() {
      Consumer<ElicitForm> options = Options::cities;
      Outcome first = run(request(null, null), ANONYMOUS, round -> trip(round, options));
      String wrongType =
          "{\"trip\":{\"action\":\"accept\",\"content\":{\"city\":\"cle\",\"count\":\"x\"}}}";

      Throwable other =
          catchThrowable(() ->
              run(
                  request(first.requestState(), wrongType),
                  ANONYMOUS,
                  round -> trip(round, options)));

      assertInvalidParams(other, "Invalid input response 'trip'");
    }

    @Test
    void options_may_change_between_rounds() {
      Function<Consumer<ElicitForm>, Function<Round, String>> handler =
          options ->
              round -> {
                String city = trip(round, options);
                round.elicit("sure", "Sure?", Confirm.class);
                return city;
              };
      String sure = "{\"sure\":{\"action\":\"accept\",\"content\":{\"ok\":true}}}";
      Outcome first =
          run(request(null, null), ANONYMOUS, handler.apply(form -> form.defaultValue("count", 1)));
      Outcome second =
          run(
              request(first.requestState(), null),
              ANONYMOUS,
              handler.apply(form -> cities(form).defaultValue("count", 9)));
      Outcome third =
          run(request(second.requestState(), CLE), ANONYMOUS, handler.apply(Options::cities));
      Outcome fourth =
          run(
              request(third.requestState(), sure),
              ANONYMOUS,
              handler.apply(form -> form.choose("city", List.of("nyc"), city -> city)));

      assertThat(sentSchema(first).at("/properties/count/default").asInt()).isEqualTo(1);
      assertThat(sentSchema(second).at("/properties/count/default").asInt()).isEqualTo(9);
      assertThat(sentSchema(second).at("/properties/city/oneOf")).hasSize(2);
      // The recorded answer stands under options that would no longer allow it.
      assertThat(fourth.value()).isEqualTo("cle");
    }

    @Test
    void options_that_do_not_fit_fail_the_call() {
      Throwable thrown =
          catchThrowable(() ->
              run(
                  request(null, null),
                  ANONYMOUS,
                  round -> trip(round, form -> form.choose("count", CITIES, City::code))));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Trip.class.getName() + ".count");
    }

    @Test
    void the_existing_overloads_are_unchanged() {
      Outcome plain =
          run(
              request(null, null),
              ANONYMOUS,
              round -> round.elicit("trip", "Where to?", Trip.class).getClass().getSimpleName());
      Outcome empty =
          run(
              request(null, null),
              ANONYMOUS,
              round ->
                  round
                      .elicit("trip", "Where to?", Trip.class, form -> {})
                      .getClass()
                      .getSimpleName());

      assertThat(sentSchema(plain)).isEqualTo(sentSchema(empty));
      assertThat(sentSchema(plain))
          .isEqualTo(new ElicitationShapes(JSON).shape(Trip.class).requestedSchema());
    }
  }
}
