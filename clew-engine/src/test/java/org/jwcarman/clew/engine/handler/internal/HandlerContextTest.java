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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.InputFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewElicitationDeclinedException;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ElicitResult;
import org.jwcarman.clew.api.ElicitResult.Accepted;
import org.jwcarman.clew.api.ElicitResult.Declined;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.internal.GuardedSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayRequest;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.specular.TypeRef;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerContextTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final String LABEL = "Tool 'import'";
  private static final String KEY = "user_name";
  private static final String MESSAGE = "What is your name?";

  record Name(String name) {}

  record Order(String id, int quantity) {}

  private final JsonMapper wire = JsonMapper.builder().build();
  private final Replay replay = TestReplays.replay(wire);
  private final RecordingSink sink = new RecordingSink();
  private final Logger contextLogger = (Logger) LoggerFactory.getLogger(HandlerContext.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private boolean originalAdditive;

  @BeforeEach
  void capture_logs() {
    originalAdditive = contextLogger.isAdditive();
    contextLogger.setAdditive(false);
    logs.start();
    contextLogger.addAppender(logs);
  }

  @AfterEach
  void restore_logging() {
    contextLogger.detachAppender(logs);
    contextLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private HandlerContext context(JsonNode token) {
    return new HandlerContext(
        ClewIdentity.ANONYMOUS, token, sink, LABEL, wire, replay.ephemeral("tools/call"));
  }

  /** A journaled round of a fresh execution, answering with {@code inputResponses}. */
  private Round round(String inputResponses) {
    JsonNode params =
        inputResponses == null
            ? wire.createObjectNode()
            : wire.createObjectNode().set("inputResponses", wire.readTree(inputResponses));
    return replay.begin(
        ReplayRequest.of("tools/call", "import", wire.createObjectNode(), params),
        new RequestContext(null, null, Map.of(), Map.of()));
  }

  private HandlerContext journaled(Round round) {
    return new HandlerContext(ClewIdentity.ANONYMOUS, null, sink, LABEL, wire, round);
  }

  private static String answer(String key, String action, String content) {
    return "{\""
        + key
        + "\":{\"action\":\""
        + action
        + "\""
        + (content == null ? "" : ",\"content\":" + content)
        + "}}";
  }

  private List<JsonNode> sentParams() {
    List<JsonRpcNotification> sent =
        sink.events().stream().map(JsonRpcNotification.class::cast).toList();
    assertThat(sent).allSatisfy(n -> assertThat(n.method()).isEqualTo("notifications/progress"));
    return sent.stream().map(JsonRpcNotification::params).toList();
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  @Nested
  class Identity {

    @Test
    void the_context_carries_the_identity_it_was_given() {
      ClewIdentity identity =
          new ClewIdentity("https://kc/realms/a", "u1", Map.of("email", "u1@example.com"));
      HandlerContext context =
          new HandlerContext(identity, null, sink, LABEL, wire, replay.ephemeral("tools/call"));

      assertThat(context.identity()).isSameAs(identity);
    }

    @Test
    void a_null_identity_is_rejected() {
      Round round = replay.ephemeral("tools/call");

      assertThatThrownBy(() -> new HandlerContext(null, null, sink, LABEL, wire, round))
          .isExactlyInstanceOf(NullPointerException.class)
          .hasMessage("identity");
    }

    @Test
    void the_identity_is_readable_on_any_thread() throws Exception {
      HandlerContext context = context(null);
      AtomicReference<ClewIdentity> seen = new AtomicReference<>();

      Thread other = Thread.ofVirtual().start(() -> seen.set(context.identity()));
      other.join();

      assertThat(seen.get()).isSameAs(ClewIdentity.ANONYMOUS);
    }
  }

  @Nested
  class Sending {

    @Test
    void no_token_sends_nothing() {
      context(null).progress(Progress.of(1).withTotal(2).withMessage("half"));

      assertThat(sink.events()).isEmpty();
    }

    @Test
    void token_sends_a_progress_notification_with_total_and_message() {
      context(NODES.stringNode("t1"))
          .progress(Progress.of(50).withTotal(100).withMessage("Halfway"));

      assertThat(sentParams())
          .containsExactly(
              wire.readTree(
                  "{\"progressToken\":\"t1\",\"progress\":50.0,\"total\":100.0,"
                      + "\"message\":\"Halfway\"}"));
    }

    @Test
    void total_and_message_are_omitted_when_absent() {
      context(NODES.stringNode("t1")).progress(Progress.of(1));

      assertThat(sentParams())
          .containsExactly(wire.readTree("{\"progressToken\":\"t1\",\"progress\":1.0}"));
    }

    @Test
    void notification_params_validate_against_ProgressNotificationParams() {
      context(NODES.stringNode("t1"))
          .progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
      context(NODES.numberNode(7)).progress(Progress.of(0));

      assertThat(sentParams())
          .hasSize(2)
          .allSatisfy(params ->
              assertThat(
                      SpecSchema.definition("ProgressNotificationParams")
                          .validate(params.toString(), InputFormat.JSON))
                  .isEmpty());
    }

    @Test
    void integer_token_is_echoed_as_an_integer() {
      context(NODES.numberNode(7L)).progress(Progress.of(1));

      JsonNode token = sentParams().getFirst().get("progressToken");
      assertThat(token.isIntegralNumber()).isTrue();
      assertThat(token.asLong()).isEqualTo(7L);
    }

    @Test
    void a_null_progress_is_rejected() {
      HandlerContext context = context(NODES.stringNode("t1"));

      assertThatThrownBy(() -> context.progress(null)).isInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Ordering {

    @Test
    void increasing_values_are_all_sent() {
      HandlerContext context = context(NODES.stringNode("t1"));

      context.progress(Progress.of(-1));
      context.progress(Progress.of(0));
      context.progress(Progress.of(0.5));

      assertThat(sentParams())
          .extracting(p -> p.get("progress").asDouble())
          .containsExactly(-1.0, 0.0, 0.5);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void non_increasing_value_is_dropped_with_one_warning() {
      HandlerContext context = context(NODES.stringNode("t1"));

      context.progress(Progress.of(1));
      context.progress(Progress.of(1));
      context.progress(Progress.of(0.5));
      context.progress(Progress.of(2));
      context.progress(Progress.of(2));

      assertThat(sentParams())
          .extracting(p -> p.get("progress").asDouble())
          .containsExactly(1.0, 2.0);
      assertThat(warnings())
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .isEqualTo(
              "Tool 'import' reported progress 1.0 after 1.0; progress must increase, so the"
                  + " report was dropped (later drops in this request are not logged)");
    }
  }

  @Nested
  class After_a_cancel {

    @Test
    void progress_on_an_interrupted_handler_thread_is_dropped_at_debug() {
      Level original = contextLogger.getLevel();
      contextLogger.setLevel(Level.DEBUG);
      HandlerContext context = context(NODES.stringNode("t1"));
      Thread.currentThread().interrupt();
      try {
        context.progress(Progress.of(1));
      } finally {
        Thread.interrupted();
        contextLogger.setLevel(original);
      }

      assertThat(sink.events()).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "Tool 'import' reported progress after its request was cancelled; the"
                        + " report was dropped");
          });
    }

    @Test
    void a_cancel_the_sink_reports_is_seen_although_the_interrupt_was_swallowed() {
      sink.cancelByTransport();
      GuardedSink cancelled = new GuardedSink(sink);
      HandlerContext context =
          new HandlerContext(
              ClewIdentity.ANONYMOUS,
              NODES.stringNode("t1"),
              cancelled,
              LABEL,
              wire,
              replay.ephemeral("tools/call"));

      context.progress(Progress.of(1));

      assertThat(Thread.currentThread().isInterrupted()).isFalse();
      assertThat(context.isCancelled()).isTrue();
      assertThat(sink.events()).isEmpty();
    }

    @Test
    void a_sink_that_reports_no_cancel_leaves_the_context_running() {
      GuardedSink running = new GuardedSink(sink);
      HandlerContext context =
          new HandlerContext(
              ClewIdentity.ANONYMOUS,
              NODES.stringNode("t1"),
              running,
              LABEL,
              wire,
              replay.ephemeral("tools/call"));

      context.progress(Progress.of(1));

      assertThat(context.isCancelled()).isFalse();
      assertThat(sink.events()).hasSize(1);
    }
  }

  @Nested
  class Steps {

    @Test
    void a_supplier_step_returns_a_copy_read_back_from_the_journal() {
      List<String> live = new ArrayList<>(List.of("a", "b"));
      TypeRef<List<String>> names = new TypeRef<>() {};

      List<String> result = journaled(round(null)).step("names", names, () -> live);

      assertThat(result).isEqualTo(live).isNotSameAs(live);
    }

    @Test
    void a_class_step_returns_its_result() {
      Order result = journaled(round(null)).step("order", Order.class, () -> new Order("a", 2));

      assertThat(result).isEqualTo(new Order("a", 2));
    }

    @Test
    void type_ref_step_round_trips_a_list_of_records() {
      List<Order> orders = List.of(new Order("a", 1), new Order("b", 2));
      TypeRef<List<Order>> type = new TypeRef<>() {};

      List<Order> result = journaled(round(null)).step("orders", type, () -> orders);

      assertThat(result).isEqualTo(orders).isNotSameAs(orders).hasOnlyElementsOfType(Order.class);
    }

    @Test
    void a_factory_built_type_ref_works_as_a_captured_one() {
      List<Order> orders = List.of(new Order("a", 1));

      List<Order> result =
          journaled(round(null))
              .step("orders", TypeRef.listOf(TypeRef.of(Order.class)), () -> orders);

      assertThat(result).isEqualTo(orders).hasOnlyElementsOfType(Order.class);
    }

    @Test
    void function_step_receives_the_step_key() {
      Round round = round(null);
      HandlerContext context = journaled(round);
      List<StepKey> keys = new ArrayList<>();

      String lookup =
          context.step(
              "lookup",
              String.class,
              key -> {
                keys.add(key);
                return "x";
              });
      String charge = context.step("charge", String.class, key -> key.value());

      assertThat(lookup).isEqualTo("x");
      assertThat(charge).isEqualTo(round.executionId() + "/1/charge");
      assertThat(keys).containsExactly(new StepKey(round.executionId(), "lookup", 0));
    }

    @Test
    void a_step_works_in_a_round_without_a_carrier() {
      HandlerContext context =
          new HandlerContext(
              ClewIdentity.ANONYMOUS,
              null,
              sink,
              LABEL,
              wire,
              replay.ephemeral("completion/complete"));

      assertThat(context.step("lookup", String.class, () -> "x")).isEqualTo("x");
    }

    @Test
    void bad_name_is_illegal_argument() {
      HandlerContext context = journaled(round(null));
      String tooLong = "a".repeat(65);

      assertThatThrownBy(() -> context.step("has space", String.class, () -> "x"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("A name must match [A-Za-z0-9_.-]{1,64}, but was 'has space'");
      assertThatThrownBy(() -> context.step(tooLong, String.class, () -> "x"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("A name must match");
      assertThatThrownBy(() -> context.elicit("has space", MESSAGE, Name.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("A name must match");
      assertThatThrownBy(() -> context.elicitOrThrow(tooLong, MESSAGE, Name.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("A name must match");
    }

    @Test
    void a_sixty_four_character_name_is_allowed() {
      String name = "a".repeat(64);

      assertThat(journaled(round(null)).step(name, String.class, () -> "x")).isEqualTo("x");
    }

    @Test
    void null_work_is_rejected() {
      HandlerContext context = journaled(round(null));
      TypeRef<List<String>> names = new TypeRef<>() {};

      assertThatThrownBy(() -> context.step("a", String.class, (Supplier<String>) null))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> context.step("a", names, (Supplier<List<String>>) null))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> context.step("a", names, (Function<StepKey, List<String>>) null))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void a_null_type_ref_is_rejected() {
      HandlerContext context = journaled(round(null));

      assertThatThrownBy(() -> context.step("a", (TypeRef<String>) null, () -> "x"))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("type");
      assertThatThrownBy(() -> context.step("a", (TypeRef<String>) null, key -> "x"))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("type");
    }

    @Test
    void type_ref_function_step_receives_the_step_key() {
      Round round = round(null);
      HandlerContext context = journaled(round);
      TypeRef<List<Order>> type = new TypeRef<>() {};

      List<Order> result =
          context.step("orders", type, key -> List.of(new Order(key.value(), key.position())));

      assertThat(result)
          .containsExactly(new Order(round.executionId() + "/0/orders", 0))
          .hasOnlyElementsOfType(Order.class);
    }

    private Order order() {
      return new Order("plain", 1);
    }

    private Order orderFor(StepKey key) {
      return new Order(key.name(), 2);
    }

    private List<Order> orders() {
      return List.of(order());
    }

    private List<Order> ordersFor(StepKey key) {
      return List.of(orderFor(key));
    }

    @Test
    void every_overload_takes_a_lambda_and_a_method_reference() {
      HandlerContext context = journaled(round(null));
      TypeRef<List<Order>> type = new TypeRef<>() {};

      Order classSupplierLambda = context.step("a", Order.class, () -> new Order("lambda", 1));
      Order classSupplierReference = context.step("b", Order.class, this::order);
      Order classFunctionLambda = context.step("c", Order.class, key -> new Order(key.name(), 3));
      Order classFunctionReference = context.step("d", Order.class, this::orderFor);
      List<Order> typeSupplierLambda = context.step("e", type, () -> List.of(new Order("e", 5)));
      List<Order> typeSupplierReference = context.step("f", type, this::orders);
      List<Order> typeFunctionLambda =
          context.step("g", type, key -> List.of(new Order(key.name(), 7)));
      List<Order> typeFunctionReference = context.step("h", type, this::ordersFor);

      assertThat(classSupplierLambda).isEqualTo(new Order("lambda", 1));
      assertThat(classSupplierReference).isEqualTo(new Order("plain", 1));
      assertThat(classFunctionLambda).isEqualTo(new Order("c", 3));
      assertThat(classFunctionReference).isEqualTo(new Order("d", 2));
      assertThat(typeSupplierLambda).containsExactly(new Order("e", 5));
      assertThat(typeSupplierReference).containsExactly(new Order("plain", 1));
      assertThat(typeFunctionLambda).containsExactly(new Order("g", 7));
      assertThat(typeFunctionReference).containsExactly(new Order("h", 2));
    }
  }

  @Nested
  class Elicitation {

    @Test
    void an_unnamed_elicit_returns_the_users_answer() {
      ElicitResult<Name> result =
          journaled(round(answer("elicit-0", "decline", null))).elicit(MESSAGE, Name.class);

      assertThat(result).isInstanceOf(Declined.class);
    }

    @Test
    void elicit_returns_the_users_answer() {
      ElicitResult<Name> result =
          journaled(round(answer(KEY, "decline", null))).elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isInstanceOf(Declined.class);
    }

    @Test
    void an_accepted_elicit_returns_the_users_value() {
      ElicitResult<Name> result =
          journaled(round(answer(KEY, "accept", "{\"name\":\"Ada\"}")))
              .elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
    }

    @Test
    void an_accepted_unnamed_elicit_returns_the_users_value() {
      ElicitResult<Name> result =
          journaled(round(answer("elicit-0", "accept", "{\"name\":\"Ada\"}")))
              .elicit(MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
    }

    @Test
    void an_unnamed_elicit_is_keyed_by_its_position() {
      HandlerContext context = journaled(round(answer("elicit-1", "accept", "{\"name\":\"Ada\"}")));
      context.step("lookup", String.class, () -> "x");

      assertThat(context.elicitOrThrow(MESSAGE, Name.class)).isEqualTo(new Name("Ada"));
    }

    @Test
    void elicit_or_throw_returns_accepted_value() {
      Name name =
          journaled(round(answer(KEY, "accept", "{\"name\":\"Ada\"}")))
              .elicitOrThrow(KEY, MESSAGE, Name.class);

      assertThat(name).isEqualTo(new Name("Ada"));
    }

    @Test
    void elicit_or_throw_declined_throws_declined() {
      HandlerContext context = journaled(round(answer(KEY, "decline", null)));

      assertThatThrownBy(() -> context.elicitOrThrow(KEY, MESSAGE, Name.class))
          .isInstanceOfSatisfying(
              ClewElicitationDeclinedException.class,
              e -> {
                assertThat(e.isCancelled()).isFalse();
                assertThat(e.code()).isEqualTo("ELICITATION_DECLINED");
              });
    }

    @Test
    void elicit_or_throw_cancelled_throws_cancelled() {
      HandlerContext context = journaled(round(answer("elicit-0", "cancel", null)));

      assertThatThrownBy(() -> context.elicitOrThrow(MESSAGE, Name.class))
          .isInstanceOfSatisfying(
              ClewElicitationDeclinedException.class,
              e -> {
                assertThat(e.isCancelled()).isTrue();
                assertThat(e.code()).isEqualTo("ELICITATION_CANCELLED");
              });
    }

    @Test
    void a_null_name_is_rejected_rather_than_taken_as_unnamed() {
      HandlerContext context = journaled(round(answer("elicit-0", "decline", null)));

      assertThatThrownBy(() -> context.elicit(null, MESSAGE, Name.class))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> context.elicitOrThrow(null, MESSAGE, Name.class))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void elicit_in_a_round_without_a_carrier_is_illegal_state() {
      HandlerContext context =
          new HandlerContext(
              ClewIdentity.ANONYMOUS,
              null,
              sink,
              LABEL,
              wire,
              replay.ephemeral("completion/complete"));

      assertThatThrownBy(() -> context.elicit(MESSAGE, Name.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Elicitation is not available in completion/complete");
    }
  }

  @Nested
  class Threading {

    private RuntimeException failureOnAnotherThread(HandlerContext context) throws Exception {
      AtomicReference<RuntimeException> failure = new AtomicReference<>();
      Thread.ofVirtual()
          .start(() -> {
            try {
              context.progress(Progress.of(1));
            } catch (RuntimeException e) {
              failure.set(e);
            }
          })
          .join();
      return failure.get();
    }

    @Test
    void progress_from_another_thread_throws() throws Exception {
      RuntimeException failure = failureOnAnotherThread(context(NODES.stringNode("t1")));

      assertThat(failure)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("ClewContext.progress must be called on the handler's own thread");
      assertThat(sink.events()).isEmpty();
    }

    private RuntimeException onAnotherThread(Runnable call) throws Exception {
      AtomicReference<RuntimeException> failure = new AtomicReference<>();
      Thread.ofVirtual()
          .start(() -> {
            try {
              call.run();
            } catch (RuntimeException e) {
              failure.set(e);
            }
          })
          .join();
      return failure.get();
    }

    @Test
    void step_from_another_thread_throws() throws Exception {
      HandlerContext context = journaled(round(null));
      AtomicBoolean ran = new AtomicBoolean();

      RuntimeException failure =
          onAnotherThread(() ->
              context.step(
                  "lookup",
                  String.class,
                  () -> {
                    ran.set(true);
                    return "x";
                  }));

      assertThat(failure)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("ClewContext.step must be called on the handler's own thread");
      assertThat(ran).isFalse();
    }

    @Test
    void every_step_overload_checks_the_thread() throws Exception {
      HandlerContext context = journaled(round(null));
      TypeRef<List<String>> names = new TypeRef<>() {};

      RuntimeException function =
          onAnotherThread(() -> context.step("lookup", String.class, key -> "x"));
      RuntimeException typeRef =
          onAnotherThread(() -> context.step("lookup", names, () -> List.of("x")));
      RuntimeException typeRefFunction =
          onAnotherThread(() -> context.step("lookup", names, key -> List.of(key.name())));

      assertThat(List.of(function, typeRef, typeRefFunction))
          .allSatisfy(failure ->
              assertThat(failure)
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessage("ClewContext.step must be called on the handler's own thread"));
    }

    @Test
    void elicit_from_another_thread_throws() throws Exception {
      HandlerContext context = journaled(round(answer(KEY, "accept", "{\"name\":\"Ada\"}")));

      RuntimeException named = onAnotherThread(() -> context.elicit(KEY, MESSAGE, Name.class));
      RuntimeException unnamed = onAnotherThread(() -> context.elicit(MESSAGE, Name.class));

      assertThat(List.of(named, unnamed))
          .allSatisfy(failure ->
              assertThat(failure)
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessage("ClewContext.elicit must be called on the handler's own thread"));
    }

    @Test
    void elicit_or_throw_from_another_thread_throws() throws Exception {
      HandlerContext context = journaled(round(answer(KEY, "accept", "{\"name\":\"Ada\"}")));

      RuntimeException named =
          onAnotherThread(() -> context.elicitOrThrow(KEY, MESSAGE, Name.class));
      RuntimeException unnamed = onAnotherThread(() -> context.elicitOrThrow(MESSAGE, Name.class));

      assertThat(List.of(named, unnamed))
          .allSatisfy(failure ->
              assertThat(failure)
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessage(
                      "ClewContext.elicitOrThrow must be called on the handler's own thread"));
    }

    @Test
    void the_thread_is_checked_before_the_arguments() throws Exception {
      HandlerContext context = journaled(round(null));

      RuntimeException failure = onAnotherThread(() -> context.step(null, String.class, () -> "x"));

      assertThat(failure).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void progress_from_another_thread_throws_even_without_a_token() throws Exception {
      RuntimeException failure = failureOnAnotherThread(context(null));

      assertThat(failure).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void is_cancelled_reflects_the_handler_thread_interrupt() {
      HandlerContext context = context(null);
      assertThat(context.isCancelled()).isFalse();

      Thread.currentThread().interrupt();
      try {
        assertThat(context.isCancelled()).isTrue();
      } finally {
        assertThat(Thread.interrupted()).isTrue();
      }
      assertThat(context.isCancelled()).isFalse();
    }

    @Test
    void is_cancelled_reads_the_handler_thread_not_the_caller() throws Exception {
      AtomicReference<HandlerContext> created = new AtomicReference<>();
      CountDownLatch interrupted = new CountDownLatch(1);
      AtomicBoolean release = new AtomicBoolean();
      Thread handler =
          Thread.ofVirtual()
              .start(() -> {
                created.set(context(null));
                Thread.currentThread().interrupt();
                interrupted.countDown();
                while (!release.get()) {
                  Thread.onSpinWait();
                }
              });
      interrupted.await();

      boolean cancelled = created.get().isCancelled();
      release.set(true);
      handler.join();

      assertThat(cancelled).isTrue();
      assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }
  }
}
