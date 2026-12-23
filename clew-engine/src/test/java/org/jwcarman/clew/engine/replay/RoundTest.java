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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.elicit.ElicitResult.Accepted;
import org.jwcarman.clew.api.elicit.ElicitResult.Cancelled;
import org.jwcarman.clew.api.elicit.ElicitResult.Declined;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ProtocolError;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import org.jwcarman.clew.model.elicitation.ElicitRequest;
import org.jwcarman.specular.TypeRef;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RoundTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String EXEC = "exec-1";
  private static final String KEY = "user_name";
  private static final String MESSAGE = "What is your name?";
  private static final String FORM = "{\"elicitation\":{\"form\":{}}}";
  private static final String ADA =
      "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";

  record Name(String name) {}

  record Point(int x, int y) {}

  /** A record whose accessor fails, so a bound answer cannot be written back. */
  record Grumpy(String name) {
    @Override
    public String name() {
      throw new IllegalStateException("grumpy");
    }
  }

  /** A record that refuses a blank name, so a recorded blank answer cannot be read back. */
  record Picky(String name) {
    Picky {
      if (name.isBlank()) {
        throw new IllegalArgumentException("blank");
      }
    }
  }

  /** A type with a getter and no way to build it back: its values write but cannot be read. */
  interface Opaque {
    int getValue();
  }

  static final class Seven implements Opaque {
    @Override
    public int getValue() {
      return 7;
    }
  }

  /** A value whose getter fails: it cannot be written. */
  static final class Broken {
    public int getValue() {
      throw new IllegalStateException("broken");
    }
  }

  private static Round.Services services(int cap) {
    return new Round.Services(
        new ElicitationShapes(JSON), JSON, JSON, new ReplaySettings(Duration.ofMinutes(10), cap));
  }

  private static final Round.Services SERVICES = services(65_536);
  private static final JsonNode NO_ARGUMENTS = JSON.createObjectNode();

  private final Logger roundLogger = (Logger) LoggerFactory.getLogger(Round.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_round_logs() {
    originalLevel = roundLogger.getLevel();
    originalAdditive = roundLogger.isAdditive();
    roundLogger.setLevel(Level.DEBUG);
    roundLogger.setAdditive(false);
    logs.start();
    roundLogger.addAppender(logs);
  }

  @AfterEach
  void release_round_logs() {
    roundLogger.detachAppender(logs);
    roundLogger.setLevel(originalLevel);
    roundLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private static <T> Function<StepKey, T> failing() {
    return key -> {
      throw new IllegalStateException("flaky");
    };
  }

  private static ObjectNode object(String json) {
    return JSON.readValue(json, ObjectNode.class);
  }

  private static InputResponses responses(String json) {
    return InputResponses.parse(object("{\"inputResponses\":" + json + "}"));
  }

  private static Round round(Journal recorded) {
    return new Round(
        SERVICES,
        new Round.Execution(
            EXEC, recorded, InputResponses.none(), object(FORM), NO_ARGUMENTS, NO_ARGUMENTS),
        false);
  }

  private static Round round(Journal recorded, String responses) {
    return new Round(
        SERVICES,
        new Round.Execution(
            EXEC, recorded, responses(responses), object(FORM), NO_ARGUMENTS, NO_ARGUMENTS),
        false);
  }

  private static Round fresh() {
    return round(Journal.empty());
  }

  private static <T> Function<StepKey, T> never() {
    return key -> {
      throw new AssertionError("the step ran");
    };
  }

  private static Throwable askName(Round round) {
    return catchThrowable(() -> round.elicit(KEY, MESSAGE, Name.class));
  }

  /** The journal of a round that ran step "a" and then suspended on the name elicit. */
  private static Journal pendingName() {
    Round round = fresh();
    round.step("a", String.class, key -> "A");
    askName(round);
    return round.journal();
  }

  /** The journal of a round that ran step "a" and recorded the answer Ada. */
  private static Journal answeredName() {
    Round round = round(Journal.empty(), ADA);
    round.step("a", String.class, key -> "A");
    round.elicit(KEY, MESSAGE, Name.class);
    return round.journal();
  }

  @Nested
  class Arguments {

    @Test
    void a_round_holds_its_arguments() {
      JsonNode arguments = JSON.readTree("{\"a\":1}");

      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), InputResponses.none(), null, arguments, arguments),
              false);

      assertThat(round.arguments()).isSameAs(arguments);
    }

    @Test
    void a_round_binds_one_tree_and_seals_the_other() {
      JsonNode bound = JSON.readTree("{\"a\":1e10}");
      JsonNode sealed = new ExactJson(JSON).canonical(bound);

      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), InputResponses.none(), null, bound, sealed),
              false);

      assertThat(round.arguments()).isSameAs(bound);
      assertThat(round.sealedArguments()).isSameAs(sealed);
    }

    @Test
    void a_round_with_one_tree_seals_the_tree_it_binds() {
      JsonNode arguments = JSON.readTree("{\"a\":1}");

      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), InputResponses.none(), null, arguments, arguments),
              false);

      assertThat(round.sealedArguments()).isSameAs(arguments);
    }

    @Test
    void sealed_arguments_are_required() {
      Journal empty = Journal.empty();
      InputResponses none = InputResponses.none();

      assertThatThrownBy(() -> new Round.Execution(EXEC, empty, none, null, NO_ARGUMENTS, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("sealedArguments");
    }

    @Test
    void arguments_are_required() {
      Journal empty = Journal.empty();
      InputResponses none = InputResponses.none();

      assertThatThrownBy(() -> new Round.Execution(EXEC, empty, none, null, null, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("arguments");
    }
  }

  @Nested
  class Replaying {

    @Test
    void a_fresh_round_is_not_replaying() {
      Round round = fresh();

      assertThat(round.replaying()).isFalse();
      round.step("a", String.class, key -> "A");
      assertThat(round.replaying()).isFalse();
    }

    @Test
    void a_round_replays_until_it_reaches_the_end_of_its_journal() {
      Round round = round(answeredName());

      assertThat(round.replaying()).isTrue();
      round.step("a", String.class, never());
      assertThat(round.replaying()).isTrue();
      round.elicit(KEY, MESSAGE, Name.class);
      assertThat(round.replaying()).isFalse();
    }

    @Test
    void a_pending_elicit_is_still_part_of_the_replay() {
      Round round = round(pendingName(), ADA);

      round.step("a", String.class, never());
      assertThat(round.replaying()).isTrue();
      round.elicit(KEY, MESSAGE, Name.class);
      assertThat(round.replaying()).isFalse();
    }
  }

  @Nested
  class Steps {

    @Test
    void fresh_step_runs_and_records() {
      Round round = fresh();

      String result = round.step("lookup", String.class, key -> "hello");

      assertThat(result).isEqualTo("hello");
      JournalEntry entry = round.journal().at(0).orElseThrow();
      assertThat(entry.kind()).isEqualTo(Kind.STEP);
      assertThat(entry.name()).isEqualTo("lookup");
      assertThat(entry.fingerprint()).isEqualTo(Fingerprint.step("lookup", "java.lang.String"));
      assertThat(entry.value()).isEqualTo(JSON.valueToTree("hello"));
      assertThat(round.journal().size()).isEqualTo(1);
    }

    @Test
    void recorded_step_does_not_run() {
      Round first = fresh();
      first.step("lookup", String.class, key -> "hello");

      Round second = round(first.journal());
      String result = second.step("lookup", String.class, never());

      assertThat(result).isEqualTo("hello");
      assertThat(second.journal()).isEqualTo(first.journal());
    }

    @Test
    void steps_after_the_recorded_ones_run_and_append() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");

      Round second = round(first.journal());
      second.step("a", String.class, never());
      String b = second.step("b", String.class, key -> "B");

      assertThat(b).isEqualTo("B");
      assertThat(second.journal().size()).isEqualTo(2);
      assertThat(second.journal().at(1).orElseThrow().name()).isEqualTo("b");
    }

    @Test
    void step_returns_round_tripped_copy() {
      Point original = new Point(1, 2);
      Round round = fresh();

      Point result = round.step("point", Point.class, key -> original);

      assertThat(result).isEqualTo(original).isNotSameAs(original);
    }

    @Test
    void throwing_step_records_nothing() {
      Round round = fresh();
      IllegalStateException boom = new IllegalStateException("boom");

      Throwable thrown =
          catchThrowable(() ->
              round.step(
                  "a",
                  String.class,
                  key -> {
                    throw boom;
                  }));

      assertThat(thrown).isSameAs(boom);
      assertThat(round.journal().size()).isZero();
      String b = round.step("b", String.class, key -> "B");
      assertThat(b).isEqualTo("B");
      assertThat(round.journal().at(0).orElseThrow().position()).isZero();
    }

    @Test
    void unserializable_step_result_fails_on_first_round() {
      Round round = fresh();
      Opaque opaque = new Seven();

      assertThatThrownBy(() -> round.step("opaque", Opaque.class, key -> opaque))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "The result of step 'opaque' does not round-trip through the application's"
                  + " JsonMapper");
      assertThat(round.journal().size()).isZero();
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void unwritable_step_result_fails_on_first_round() {
      Round round = fresh();
      Broken broken = new Broken();

      assertThatThrownBy(() -> round.step("broken", Broken.class, key -> broken))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("step 'broken'");
      assertThat(round.journal().size()).isZero();
    }

    @Test
    void null_step_result_replays_as_null() {
      Round first = fresh();
      String result = first.step("nothing", String.class, key -> null);
      assertThat(result).isNull();
      assertThat(first.journal().at(0).orElseThrow().value().isNull()).isTrue();

      Round second = round(first.journal());
      String replayed = second.step("nothing", String.class, never());
      assertThat(replayed).isNull();
    }

    @Test
    void step_key_is_stable_across_rounds() {
      // Round 1 runs step a and suspends; its journal is the old token's.
      Journal old = pendingName();
      List<StepKey> keys = new ArrayList<>();

      Round second = round(old, ADA);
      second.step("a", String.class, never());
      second.elicit(KEY, MESSAGE, Name.class);
      second.step("b", String.class, key -> keys.add(key) ? "B" : "");

      // The client resends round 1's token: step b runs again.
      Round third = round(old, ADA);
      third.step("a", String.class, never());
      third.elicit(KEY, MESSAGE, Name.class);
      third.step("b", String.class, key -> keys.add(key) ? "B" : "");

      assertThat(keys).hasSize(2);
      assertThat(keys.get(0)).isEqualTo(keys.get(1)).isEqualTo(new StepKey(EXEC, "b", 2));
    }

    @Test
    void step_key_carries_execution_id_name_and_position() {
      Round round = fresh();
      List<StepKey> keys = new ArrayList<>();

      round.step("a", String.class, key -> keys.add(key) ? "A" : "");
      round.step("b", String.class, key -> keys.add(key) ? "B" : "");

      assertThat(keys).containsExactly(new StepKey(EXEC, "a", 0), new StepKey(EXEC, "b", 1));
      assertThat(round.executionId()).isEqualTo(EXEC);
    }

    @Test
    void nested_step_throws() {
      Round round = fresh();

      Throwable thrown =
          catchThrowable(() ->
              round.step(
                  "outer", String.class, key -> round.step("inner", String.class, k -> "x")));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("steps cannot nest");
      assertThat(round.journal().size()).isZero();
      String after = round.step("after", String.class, key -> "ok");
      assertThat(after).isEqualTo("ok");
    }

    @Test
    void type_ref_and_class_steps_fingerprint_stably_across_rounds() {
      Round first = fresh();
      List<String> listed =
          first.step("list", new TypeRef<List<String>>() {}.type(), key -> List.of("x", "y"));
      first.step("text", String.class, key -> "t");

      Round second = round(first.journal());
      // Captured by an anonymous subclass, then built with a factory: the same canonical type.
      List<String> replayed =
          second.step("list", TypeRef.listOf(TypeRef.of(String.class)).type(), never());
      String text = second.step("text", TypeRef.of(String.class).type(), never());

      assertThat(listed).containsExactly("x", "y");
      assertThat(replayed).containsExactly("x", "y");
      assertThat(text).isEqualTo("t");
      assertThat(second.failure()).isEmpty();
      assertThat(first.journal().at(0).orElseThrow().fingerprint())
          .isEqualTo(Fingerprint.step("list", "java.util.List<java.lang.String>"));
    }

    @Test
    void invalid_step_name_is_rejected() {
      Round round = fresh();
      Function<StepKey, String> work = key -> "x";

      assertThatThrownBy(() -> round.step("has space", String.class, work))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("A name must match [A-Za-z0-9_.-]{1,64}, but was 'has space'");
    }

    @Test
    void name_of_64_characters_is_accepted_and_65_is_not() {
      Round round = fresh();
      String longest = "a".repeat(64);
      String tooLong = "a".repeat(65);
      Function<StepKey, String> work = key -> "x";

      assertThat(round.step(longest, String.class, work)).isEqualTo("x");
      assertThatThrownBy(() -> round.step(tooLong, String.class, work))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void null_arguments_are_rejected() {
      Round round = fresh();
      Function<StepKey, String> work = key -> "x";

      assertThatThrownBy(() -> round.step(null, String.class, work))
          .isExactlyInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> round.step("a", null, work))
          .isExactlyInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> round.step("a", String.class, null))
          .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void ephemeral_step_runs_round_trips_and_is_never_journaled() {
      Round round = Round.ephemeral(SERVICES, "completion/complete");
      Point original = new Point(1, 2);
      List<StepKey> keys = new ArrayList<>();

      Point result = round.step("p", Point.class, key -> keys.add(key) ? original : null);
      round.step("q", String.class, key -> keys.add(key) ? "q" : null);

      assertThat(result).isEqualTo(original).isNotSameAs(original);
      assertThat(round.journal().size()).isZero();
      assertThat(keys.get(0).position()).isZero();
      assertThat(keys.get(1).position()).isEqualTo(1);
      assertThat(keys.get(0).executionId()).isEqualTo(round.executionId()).hasSize(22);
    }
  }

  @Nested
  class Elicit {

    @Test
    void duplicate_elicit_name_is_not_answered_twice_in_one_tokenless_round() {
      Round single = round(Journal.empty(), ADA);
      single.elicit(KEY, MESSAGE, Name.class);

      Throwable again = askName(single);

      assertThat(again)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Elicit name 'user_name' is already used in this execution; give each elicit a"
                  + " distinct name");
      assertThat(single.journal().size()).isEqualTo(1);
    }

    @Test
    void duplicate_elicit_name_is_not_answered_twice_across_rounds() {
      // Round 1 suspends on the name; round 2 answers it and then asks again.
      Journal pending = pendingName();
      Round next = round(pending, ADA);
      next.step("a", String.class, never());
      next.elicit(KEY, MESSAGE, Name.class);

      assertThat(askName(next))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("Elicit name 'user_name' is already used");
      assertThat(next.suspended()).isFalse();
    }

    @Test
    void a_step_and_an_elicit_may_share_a_name() {
      Round round = round(Journal.empty(), ADA);
      round.step(KEY, String.class, key -> "A");

      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
    }

    @Test
    void elicits_named_in_a_loop_are_fine() {
      String answers =
          "{\"item-0\":{\"action\":\"accept\",\"content\":{\"name\":\"A\"}},"
              + "\"item-1\":{\"action\":\"accept\",\"content\":{\"name\":\"B\"}}}";
      Round round = round(Journal.empty(), answers);
      List<ElicitResult<Name>> results = new ArrayList<>();

      for (int i = 0; i < 2; i++) {
        results.add(round.elicit("item-" + i, MESSAGE, Name.class));
      }
      Throwable thrown = catchThrowable(() -> round.elicit("item-2", MESSAGE, Name.class));

      assertThat(results)
          .containsExactly(new Accepted<>(new Name("A")), new Accepted<>(new Name("B")));
      assertThat(thrown).isExactlyInstanceOf(InputRequiredSignal.class);
      assertThat(round.pendingInput().orElseThrow().key()).isEqualTo("item-2");
    }

    @Test
    void an_elicit_needs_a_name() {
      Round round = fresh();

      assertThatThrownBy(() -> round.elicit(null, MESSAGE, Name.class))
          .isExactlyInstanceOf(NullPointerException.class)
          .hasMessage("name");
    }

    @Test
    void recorded_answer_that_does_not_read_back_is_a_handler_failure() {
      ObjectNode schema = SERVICES.shapes().shape(Picky.class).requestedSchema();
      JsonNode recorded = JSON.readTree("{\"action\":\"accept\",\"content\":{\"name\":\"\"}}");
      Journal journal =
          Journal.empty()
              .append(
                  new JournalEntry(
                      0, Kind.ELICIT, KEY, Fingerprint.elicit(KEY, MESSAGE, schema), recorded));
      Round round = round(journal);

      Throwable thrown = catchThrowable(() -> round.elicit(KEY, MESSAGE, Picky.class));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "The answer to elicit 'user_name' does not round-trip through the application's"
                  + " JsonMapper")
          .hasCauseInstanceOf(JacksonException.class);
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void answer_that_cannot_be_written_back_is_a_handler_failure() {
      Round round = round(Journal.empty(), ADA);

      Throwable thrown = catchThrowable(() -> round.elicit(KEY, MESSAGE, Grumpy.class));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "The answer to elicit 'user_name' does not round-trip through the application's"
                  + " JsonMapper")
          .hasCauseInstanceOf(JacksonException.class);
      assertThat(round.failure()).isEmpty();
      assertThat(round.journal().size()).isZero();
    }

    @Test
    void invalid_answer_logs_its_reason_at_debug() {
      Round round =
          round(
              Journal.empty(), "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":5}}}");

      askName(round);

      assertThat(logs.list).hasSize(1);
      ILoggingEvent event = logs.list.getFirst();
      assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
      assertThat(event.getFormattedMessage())
          .isEqualTo(
              "Input response 'user_name' rejected: The elicited content does not match the"
                  + " requested schema: /name: integer found, string expected");
    }

    @Test
    void fresh_elicit_without_response_suspends() {
      Round round = fresh();

      Throwable thrown = askName(round);

      assertThat(thrown).isExactlyInstanceOf(InputRequiredSignal.class);
      assertThat(thrown.getStackTrace()).isEmpty();
      assertThat(round.suspended()).isTrue();
      assertThat(round.failure()).isEmpty();
      Round.PendingInput pending = round.pendingInput().orElseThrow();
      assertThat(pending.key()).isEqualTo(KEY);
      assertThat(pending.request().method()).isEqualTo(ElicitRequest.METHOD_NAME);
      assertThat(pending.request().params().message()).isEqualTo(MESSAGE);
      assertThat(pending.request().params().mode()).isNull();
      JsonNode schema = JSON.valueToTree(pending.request().params().requestedSchema());
      assertThat(schema)
          .isEqualTo(
              JSON.readTree(
                  "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"name\"]}"));
      JournalEntry entry = round.journal().at(0).orElseThrow();
      assertThat(entry.pending()).isTrue();
      assertThat(entry.kind()).isEqualTo(Kind.ELICIT);
      assertThat(entry.name()).isEqualTo(KEY);
      assertThat(entry.fingerprint())
          .isEqualTo(
              Fingerprint.elicit(
                  KEY, MESSAGE, SERVICES.shapes().shape(Name.class).requestedSchema()));
    }

    @Test
    void fresh_round_is_neither_suspended_nor_failed() {
      Round round = fresh();

      assertThat(round.suspended()).isFalse();
      assertThat(round.failure()).isEmpty();
      assertThat(round.pendingInput()).isEmpty();
      assertThat(round.overCap()).isEmpty();
    }

    @Test
    void fresh_elicit_with_response_completes() {
      Round round = round(Journal.empty(), ADA);

      ElicitResult<Name> result = round.elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(round.suspended()).isFalse();
      assertThat(round.journal().at(0).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}"));
    }

    @Test
    void a_recorded_answer_replays_after_its_choices_shrink_to_none() {
      String answers =
          "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}},"
              + "\"other\":{\"action\":\"accept\",\"content\":{\"name\":\"Grace\"}}}";
      Round first = round(Journal.empty(), ADA);
      first.elicit(KEY, MESSAGE, Name.class, form -> form.choose("name", List.of("Ada"), n -> n));
      Throwable asked = catchThrowable(() -> first.elicit("other", MESSAGE, Name.class));
      AtomicInteger customized = new AtomicInteger();

      // The second round: the choices the first elicit offered are gone, and its answer stands.
      Round second = round(first.journal(), answers);
      ElicitResult<Name> replayed =
          second.elicit(
              KEY,
              MESSAGE,
              Name.class,
              form -> {
                customized.incrementAndGet();
                form.choose("name", List.<String>of(), n -> n);
              });
      ElicitResult<Name> answered = second.elicit("other", MESSAGE, Name.class);

      assertThat(asked).isNotNull();
      assertThat(first.suspended()).isTrue();
      assertThat(replayed).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(answered).isEqualTo(new Accepted<>(new Name("Grace")));
      assertThat(customized).hasValue(0);
    }

    @Test
    void pending_elicit_answered_by_response_records_accept() {
      Journal pending = pendingName();

      Round round = round(pending, ADA);
      round.step("a", String.class, never());
      ElicitResult<Name> result = round.elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(round.journal().size()).isEqualTo(2);
      assertThat(round.journal().pending()).isEmpty();
      assertThat(round.journal().at(1).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}"));

      Round replay = round(round.journal());
      replay.step("a", String.class, never());
      assertThat(replay.elicit(KEY, MESSAGE, Name.class))
          .isEqualTo(new Accepted<>(new Name("Ada")));
    }

    @Test
    void decline_and_cancel_are_recorded_and_replayed() {
      Round round =
          round(
              Journal.empty(),
              "{\"no\":{\"action\":\"decline\",\"content\":{\"name\":\"x\"}},"
                  + "\"stop\":{\"action\":\"cancel\"}}");

      ElicitResult<Name> declined = round.elicit("no", MESSAGE, Name.class);
      ElicitResult<Name> cancelled = round.elicit("stop", MESSAGE, Name.class);

      assertThat(declined).isEqualTo(new Declined<Name>());
      assertThat(cancelled).isEqualTo(new Cancelled<Name>());
      assertThat(round.journal().at(0).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"decline\"}"));
      assertThat(round.journal().at(1).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"cancel\"}"));

      Round replay = round(round.journal());
      assertThat(replay.elicit("no", MESSAGE, Name.class)).isEqualTo(new Declined<Name>());
      assertThat(replay.elicit("stop", MESSAGE, Name.class)).isEqualTo(new Cancelled<Name>());
    }

    @Test
    void missing_key_suspends_again_with_same_request() {
      Round first = fresh();
      askName(first);

      Round second =
          round(
              first.journal(), "{\"other\":{\"action\":\"accept\",\"content\":{\"name\":\"x\"}}}");
      Throwable thrown = askName(second);

      assertThat(thrown).isExactlyInstanceOf(InputRequiredSignal.class);
      assertThat(second.pendingInput()).isEqualTo(first.pendingInput());
      assertThat(second.journal()).isEqualTo(first.journal());
    }

    @Test
    void extra_keys_are_ignored() {
      Round round =
          round(
              Journal.empty(),
              "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\",\"age\":3}},"
                  + "\"other\":{\"action\":\"bogus\"}}");

      ElicitResult<Name> result = round.elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(round.journal().at(0).orElseThrow().value())
          .isEqualTo(JSON.readTree("{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}"));
    }

    @Test
    void invalid_answer_is_invalid_params() {
      Round round =
          round(
              Journal.empty(), "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":5}}}");

      Throwable thrown = askName(round);

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Invalid input response 'user_name'");
      assertThat(((JsonRpcException) thrown).code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(round.failure()).containsSame((JsonRpcException) thrown);
      assertThat(round.journal().size()).isZero();
    }

    @Test
    void malformed_answer_is_invalid_params() {
      Round round = round(Journal.empty(), "{\"user_name\":{\"action\":\"maybe\"}}");

      Throwable thrown = askName(round);

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Invalid input response 'user_name'");
      assertThat(round.failure()).containsSame((JsonRpcException) thrown);
    }

    @Test
    void ephemeral_round_elicit_throws() {
      Round round = Round.ephemeral(SERVICES, "completion/complete");

      assertThatThrownBy(() -> round.elicit(KEY, MESSAGE, Name.class))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("Elicitation is not available in completion/complete");
      assertThat(round.suspended()).isFalse();
    }

    @Test
    void elicit_inside_step_throws() {
      Round round = round(Journal.empty(), ADA);

      Throwable thrown =
          catchThrowable(() ->
              round.step(
                  "outer", String.class, key -> round.elicit(KEY, MESSAGE, Name.class).toString()));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("steps cannot nest");
      assertThat(round.journal().size()).isZero();
    }

    @Test
    void invalid_elicit_name_is_rejected() {
      Round round = fresh();

      assertThatThrownBy(() -> round.elicit("What is your name?", MESSAGE, Name.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("A name must match");
      assertThat(round.suspended()).isFalse();
    }

    @Test
    void type_outside_the_flat_schema_rule_is_a_handler_failure() {
      Round round = fresh();

      assertThatThrownBy(() -> round.elicit(KEY, MESSAGE, Opaque.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited");
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void null_message_or_type_is_rejected() {
      Round round = fresh();

      assertThatThrownBy(() -> round.elicit(KEY, null, Name.class))
          .isExactlyInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> round.elicit(KEY, MESSAGE, null))
          .isExactlyInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Capability {

    private Round withCapabilities(String capabilities) {
      return new Round(
          SERVICES,
          new Round.Execution(
              EXEC,
              Journal.empty(),
              InputResponses.none(),
              object(capabilities),
              NO_ARGUMENTS,
              NO_ARGUMENTS),
          false);
    }

    @Test
    void no_elicitation_capability_is_32021_with_required_capabilities() {
      Round round = withCapabilities("{}");

      Throwable thrown = askName(round);

      assertThat(thrown)
          .isExactlyInstanceOf(ProtocolError.class)
          .hasMessage("Missing required client capability");
      JsonRpcException error = (JsonRpcException) thrown;
      assertThat(error.code()).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
      assertThat(error.data())
          .isEqualTo(JSON.readTree("{\"requiredCapabilities\":{\"elicitation\":{}}}"));
      assertThat(round.failure()).containsSame(error);
      assertThat(round.suspended()).isFalse();
      assertThat(round.pendingInput()).isEmpty();
    }

    @Test
    void null_capabilities_are_no_elicitation() {
      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), InputResponses.none(), null, NO_ARGUMENTS, NO_ARGUMENTS),
              false);

      Throwable thrown = askName(round);

      assertThat(((JsonRpcException) thrown).data())
          .isEqualTo(JSON.readTree("{\"requiredCapabilities\":{\"elicitation\":{}}}"));
    }

    @Test
    void non_object_elicitation_is_no_elicitation() {
      Round round = withCapabilities("{\"elicitation\":true}");

      Throwable thrown = askName(round);

      assertThat(((JsonRpcException) thrown).code())
          .isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
    }

    @Test
    void url_only_requires_form() {
      Round round = withCapabilities("{\"elicitation\":{\"url\":{}}}");

      Throwable thrown = askName(round);

      assertThat(thrown).isExactlyInstanceOf(ProtocolError.class);
      JsonRpcException error = (JsonRpcException) thrown;
      assertThat(error.code()).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
      assertThat(error.data())
          .isEqualTo(JSON.readTree("{\"requiredCapabilities\":{\"elicitation\":{\"form\":{}}}}"));
    }

    @Test
    void empty_elicitation_object_means_form() {
      Round round = withCapabilities("{\"elicitation\":{}}");

      assertThat(askName(round)).isExactlyInstanceOf(InputRequiredSignal.class);
    }

    @Test
    void form_and_url_supports_form() {
      Round round = withCapabilities("{\"elicitation\":{\"form\":{},\"url\":{}}}");

      assertThat(askName(round)).isExactlyInstanceOf(InputRequiredSignal.class);
    }

    @Test
    void recorded_answer_replays_without_capability() {
      Journal answered = answeredName();

      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, answered, InputResponses.none(), object("{}"), NO_ARGUMENTS, NO_ARGUMENTS),
              false);
      round.step("a", String.class, never());

      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void answer_without_capability_is_accepted() {
      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), responses(ADA), object("{}"), NO_ARGUMENTS, NO_ARGUMENTS),
              false);

      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
    }
  }

  @Nested
  class Divergence {

    @Test
    void different_step_name_diverges() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");

      Round second = round(first.journal());
      Throwable thrown = catchThrowable(() -> second.step("b", String.class, never()));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Replay diverged at journal entry 0: expected step 'a', reached step 'b'");
      assertThat(second.failure()).containsSame((JsonRpcException) thrown);
    }

    @Test
    void different_result_type_diverges() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");

      Round second = round(first.journal());
      Throwable thrown = catchThrowable(() -> second.step("a", Integer.class, never()));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage(
              "Replay diverged at journal entry 0: expected step 'a', reached step 'a' (result type"
                  + " differs)");
    }

    @Test
    void different_elicit_message_diverges() {
      Journal answered = answeredName();

      Round round = round(answered);
      round.step("a", String.class, never());
      Throwable thrown = catchThrowable(() -> round.elicit(KEY, "Your name?", Name.class));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage(
              "Replay diverged at journal entry 1: expected elicit 'user_name', reached elicit"
                  + " 'user_name' (message or schema differs)");
    }

    @Test
    void different_elicit_schema_diverges() {
      Journal answered = answeredName();

      Round round = round(answered);
      round.step("a", String.class, never());
      Throwable thrown = catchThrowable(() -> round.elicit(KEY, MESSAGE, Point.class));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage(
              "Replay diverged at journal entry 1: expected elicit 'user_name', reached elicit"
                  + " 'user_name' (message or schema differs)");
    }

    @Test
    void same_name_with_another_kind_diverges_without_the_type_hint() {
      Round first = fresh();
      first.step(KEY, String.class, key -> "A");

      Round second = round(first.journal(), ADA);
      Throwable thrown = askName(second);

      assertThat(thrown)
          .hasMessage(
              "Replay diverged at journal entry 0: expected step 'user_name', reached elicit"
                  + " 'user_name'");
    }

    @Test
    void caught_failing_step_with_a_fallback_diverges_on_the_next_round() {
      // Round 1: step a throws, is caught, and fallback runs at the same position 0.
      Round first = fresh();
      handlerWithFallback(first);
      assertThat(first.journal().at(0).orElseThrow().name()).isEqualTo("fallback");
      assertThat(first.failure()).isEmpty();

      // Round 2 reaches a at position 0, where fallback was recorded.
      Round second = round(first.journal());
      handlerWithFallback(second);

      assertThat(second.failure())
          .get()
          .extracting(Throwable::getMessage)
          .isEqualTo(
              "Replay diverged at journal entry 0: expected step 'fallback', reached step 'a'");
    }

    private void handlerWithFallback(Round round) {
      try {
        round.step("a", String.class, failing());
      } catch (RuntimeException _) {
        catchThrowable(() -> round.step("fallback", String.class, key -> "F"));
      }
    }

    @Test
    void different_elicit_name_diverges_even_when_pending() {
      Journal pending = pendingName();

      Round round = round(pending, ADA);
      round.step("a", String.class, never());
      Throwable thrown = catchThrowable(() -> round.elicit("other", MESSAGE, Name.class));

      assertThat(thrown)
          .hasMessage(
              "Replay diverged at journal entry 1: expected elicit 'user_name', reached elicit"
                  + " 'other'");
    }

    @Test
    void step_reached_where_the_pending_elicit_was_recorded_diverges() {
      Journal pending = pendingName();

      Round round = round(pending, ADA);
      round.step("a", String.class, never());
      Throwable thrown = catchThrowable(() -> round.step("b", String.class, never()));

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage(
              "Replay diverged at journal entry 1: expected elicit 'user_name', reached step 'b'");
    }

    @Test
    void elicit_reached_where_a_step_was_recorded_diverges() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");

      Round second = round(first.journal(), ADA);
      Throwable thrown = askName(second);

      assertThat(thrown)
          .hasMessage(
              "Replay diverged at journal entry 0: expected step 'a', reached elicit 'user_name'");
    }

    @Test
    void unreached_entries_diverge_on_require_fully_replayed() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");
      first.step("b", String.class, key -> "B");

      Round second = round(first.journal());
      second.step("a", String.class, never());
      Throwable thrown = catchThrowable(second::requireFullyReplayed);

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage(
              "Replay diverged at journal entry 1: expected step 'b', reached the end of the"
                  + " handler");
      assertThat(second.failure()).containsSame((JsonRpcException) thrown);
    }

    @Test
    void fully_replayed_round_passes_require_fully_replayed() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");

      Round second = round(first.journal());
      second.step("a", String.class, never());
      second.requireFullyReplayed();

      assertThat(second.failure()).isEmpty();
    }

    @Test
    void require_fully_replayed_rethrows_a_failure() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");
      Round second = round(first.journal());
      Throwable diverged = catchThrowable(() -> second.step("b", String.class, never()));

      assertThat(catchThrowable(second::requireFullyReplayed)).isSameAs(diverged);
    }
  }

  @Nested
  class Swallowing {

    @Test
    void call_after_suspension_rethrows() {
      Round round = fresh();
      Throwable signal = askName(round);
      AtomicInteger runs = new AtomicInteger();

      Throwable step =
          catchThrowable(() -> round.step("b", String.class, key -> "x" + runs.incrementAndGet()));
      Throwable elicit = catchThrowable(() -> round.elicit("other", MESSAGE, Name.class));

      assertThat(step).isSameAs(signal);
      assertThat(elicit).isSameAs(signal);
      assertThat(runs).hasValue(0);
      assertThat(round.journal().size()).isEqualTo(1);
    }

    @Test
    void swallowed_signal_still_reports_suspended() {
      Round round = fresh();
      try {
        round.elicit(KEY, MESSAGE, Name.class);
      } catch (RuntimeException _) {
        // A handler that catches everything around elicit.
      }

      assertThat(round.suspended()).isTrue();
      assertThat(round.pendingInput()).isPresent();
      assertThat(round.failure()).isEmpty();
    }

    private void assertSwallowedFailureSticks(Round round, Runnable call) {
      Throwable first = catchThrowable(call::run);
      Throwable later = catchThrowable(() -> round.step("later", String.class, never()));

      assertThat(first).isInstanceOf(JsonRpcException.class);
      assertThat(round.failure()).containsSame((JsonRpcException) first);
      assertThat(later).isSameAs(first);
      assertThat(catchThrowable(round::requireFullyReplayed)).isSameAs(first);
      assertThat(round.suspended()).isFalse();
    }

    @Test
    void swallowed_divergence_is_still_the_failure() {
      Round first = fresh();
      first.step("a", String.class, key -> "A");
      Round round = round(first.journal());

      assertSwallowedFailureSticks(round, () -> round.step("b", String.class, never()));
    }

    @Test
    void swallowed_capability_error_is_still_the_failure() {
      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  InputResponses.none(),
                  object("{}"),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);

      assertSwallowedFailureSticks(round, () -> round.elicit(KEY, MESSAGE, Name.class));
    }

    @Test
    void swallowed_invalid_answer_is_still_the_failure() {
      Round round = round(Journal.empty(), "{\"user_name\":{\"action\":\"accept\"}}");

      assertSwallowedFailureSticks(round, () -> round.elicit(KEY, MESSAGE, Name.class));
    }

    @Test
    void swallowed_too_large_answer_is_still_the_failure() {
      String big = "x".repeat(200);
      Round round =
          new Round(
              services(150),
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  responses(
                      "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\""
                          + big
                          + "\"}}}"),
                  object(FORM),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);

      assertSwallowedFailureSticks(round, () -> round.elicit(KEY, MESSAGE, Name.class));
    }
  }

  @Nested
  class Cap {

    @Test
    void step_over_cap_sets_over_cap() {
      Round round =
          new Round(
              services(100),
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  InputResponses.none(),
                  object(FORM),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);
      round.step("small", String.class, key -> "x");
      assertThat(round.overCap()).isEmpty();
      String big = "y".repeat(100);
      AtomicInteger runs = new AtomicInteger();

      Throwable thrown = catchThrowable(() -> round.step("big", String.class, key -> big));
      Throwable later =
          catchThrowable(
              () -> round.step("later", String.class, key -> "z" + runs.incrementAndGet()));

      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The journal is over clew.replay.max-journal-size");
      assertThat(round.overCap()).hasValue(round.journal().encodedSize());
      assertThat(round.overCap().getAsInt()).isGreaterThan(100);
      assertThat(round.failure()).isEmpty();
      assertThat(round.suspended()).isFalse();
      assertThat(later).isSameAs(thrown);
      assertThat(runs).hasValue(0);
    }

    @Test
    void journal_exactly_at_cap_is_accepted() {
      Round probe = fresh();
      probe.step("s", String.class, key -> "v");
      int size = probe.journal().encodedSize();

      Round round =
          new Round(
              services(size),
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  InputResponses.none(),
                  object(FORM),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);
      round.step("s", String.class, key -> "v");

      assertThat(round.overCap()).isEmpty();
    }

    @Test
    void pending_elicit_over_cap_sets_over_cap() {
      Round round =
          new Round(
              services(60),
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  InputResponses.none(),
                  object(FORM),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);

      Throwable thrown = askName(round);

      assertThat(thrown).isExactlyInstanceOf(IllegalStateException.class);
      assertThat(round.overCap()).isPresent();
      assertThat(round.suspended()).isFalse();
      assertThat(round.pendingInput()).isEmpty();
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void answer_over_cap_is_invalid_params_too_large() {
      String big = "x".repeat(200);
      Round round =
          new Round(
              services(150),
              new Round.Execution(
                  EXEC,
                  Journal.empty(),
                  responses(
                      "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\""
                          + big
                          + "\"}}}"),
                  object(FORM),
                  NO_ARGUMENTS,
                  NO_ARGUMENTS),
              false);

      Throwable thrown = askName(round);

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Input response 'user_name' is too large");
      assertThat(round.overCap()).isEmpty();
      assertThat(round.failure()).containsSame((JsonRpcException) thrown);
    }

    @Test
    void answer_exactly_at_cap_is_accepted() {
      Round probe = round(Journal.empty(), ADA);
      probe.elicit(KEY, MESSAGE, Name.class);
      int size = probe.journal().encodedSize();

      Round round =
          new Round(
              services(size),
              new Round.Execution(
                  EXEC, Journal.empty(), responses(ADA), object(FORM), NO_ARGUMENTS, NO_ARGUMENTS),
              false);

      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
    }
  }

  @Nested
  class Caught_step_failures {

    private static final String WARNING =
        "Step 'a' failed and was caught, then 'fallback' was journaled at the same position; the"
            + " next round will diverge. Fall back inside the step's work or let the failure"
            + " propagate.";

    @Test
    void a_step_journaled_after_a_caught_failure_warns_once() {
      Round round = fresh();
      catchThrowable(() -> round.step("a", String.class, failing()));

      round.step("fallback", String.class, key -> "F");
      catchThrowable(() -> round.step("again", String.class, failing()));
      round.step("other", String.class, key -> "O");

      assertThat(warnings()).containsExactly(WARNING);
    }

    @Test
    void an_elicit_journaled_after_a_caught_failure_warns() {
      Round round = fresh();
      catchThrowable(() -> round.step("a", String.class, failing()));

      catchThrowable(() -> round.elicit("fallback", MESSAGE, Name.class));

      assertThat(round.suspended()).isTrue();
      assertThat(warnings()).containsExactly(WARNING);
    }

    @Test
    void an_answered_elicit_journaled_after_a_caught_failure_warns() {
      Round round =
          round(
              Journal.empty(),
              "{\"fallback\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}");
      catchThrowable(() -> round.step("a", String.class, failing()));

      round.elicit("fallback", MESSAGE, Name.class);

      assertThat(warnings()).containsExactly(WARNING);
    }

    @Test
    void a_caught_round_trip_failure_counts_as_a_failed_step() {
      Round round = fresh();
      Opaque opaque = new Seven();
      catchThrowable(() -> round.step("a", Opaque.class, key -> opaque));

      round.step("fallback", String.class, key -> "F");

      assertThat(warnings()).containsExactly(WARNING);
    }

    @Test
    void a_propagated_failure_does_not_warn() {
      Round round = fresh();

      Throwable thrown = catchThrowable(() -> round.step("a", String.class, failing()));

      assertThat(thrown).hasMessage("flaky");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_caught_failure_with_nothing_journaled_afterwards_does_not_warn() {
      Round round = fresh();
      catchThrowable(() -> round.step("a", String.class, failing()));

      round.requireFullyReplayed();

      assertThat(warnings()).isEmpty();
    }

    @Test
    void retrying_the_same_step_does_not_warn_and_replays() {
      Round first = fresh();
      catchThrowable(() -> first.step("a", String.class, failing()));
      String retried = first.step("a", String.class, key -> "A");
      first.step("b", String.class, key -> "B");

      Round second = round(first.journal());
      String replayed = second.step("a", String.class, never());

      assertThat(retried).isEqualTo("A");
      assertThat(replayed).isEqualTo("A");
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class Handoff {

    private final AtomicInteger work = new AtomicInteger();

    private Round handingOff(Journal recorded, String responses) {
      return new Round(
          SERVICES,
          new Round.Execution(
              EXEC, recorded, responses(responses), object(FORM), NO_ARGUMENTS, NO_ARGUMENTS),
          true);
    }

    private Throwable doWork(Round round) {
      return catchThrowable(() -> round.step("work", Integer.class, key -> work.incrementAndGet()));
    }

    @Test
    void the_first_fresh_step_hands_off_and_runs_nothing() {
      Round round = handingOff(Journal.empty(), ADA);
      round.elicit(KEY, MESSAGE, Name.class);

      Throwable thrown = doWork(round);
      Throwable later = doWork(round);

      assertThat(thrown).isExactlyInstanceOf(TaskHandoffSignal.class);
      assertThat(thrown.getStackTrace()).isEmpty();
      assertThat(later).isSameAs(thrown);
      assertThat(work).hasValue(0);
      assertThat(round.handedOff()).isTrue();
      assertThat(round.suspended()).isFalse();
      assertThat(round.failure()).isEmpty();
      assertThat(round.journal().size()).isOne();
      assertThat(round.journal().at(0).orElseThrow().kind()).isEqualTo(Kind.ELICIT);
      assertThat(round.journalJson())
          .isEqualTo(
              JSON.readTree(
                  "[{\"k\":\"elicit\",\"n\":\"user_name\",\"f\":\""
                      + round.journal().at(0).orElseThrow().fingerprint()
                      + "\",\"v\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}]"));
    }

    @Test
    void a_task_begun_from_a_handoff_replays_its_elicits_and_runs_the_step_with_the_same_key() {
      JsonNode arguments = JSON.readTree("{\"greeting\":\"Hi\"}");
      Round handing =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), responses(ADA), object(FORM), arguments, arguments),
              true);
      handing.elicit(KEY, MESSAGE, Name.class);
      doWork(handing);
      List<StepKey> keys = new ArrayList<>();
      Round task =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(
                  handing.executionId(), handing.journalJson(), null, null, handing.arguments()),
              65_536,
              journal -> {});

      ElicitResult<Name> answer = task.elicit(KEY, MESSAGE, Name.class);
      int result =
          task.step(
              "work",
              Integer.class,
              key -> {
                keys.add(key);
                return work.incrementAndGet();
              });

      assertThat(answer).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(result).isOne();
      assertThat(keys).containsExactly(new StepKey(EXEC, "work", 1));
      assertThat(task.arguments()).isEqualTo(arguments);
      assertThat(task.suspended()).isFalse();
    }

    @Test
    void a_handler_with_no_elicits_hands_off_with_an_empty_journal() {
      Round round = handingOff(Journal.empty(), "{}");

      assertThat(doWork(round)).isExactlyInstanceOf(TaskHandoffSignal.class);
      assertThat(round.journalJson()).isEmpty();
    }

    @Test
    void elicits_before_the_first_step_suspend_for_input() {
      Round round = handingOff(Journal.empty(), "{}");

      Throwable thrown = askName(round);

      assertThat(thrown).isExactlyInstanceOf(InputRequiredSignal.class);
      assertThat(round.suspended()).isTrue();
      assertThat(round.handedOff()).isFalse();
      assertThat(round.pendingInput()).isPresent();
      assertThat(work).hasValue(0);
    }

    @Test
    void a_recorded_step_replays_and_the_next_fresh_step_hands_off() {
      Round round = handingOff(answeredName(), "{}");

      String replayed = round.step("a", String.class, never());
      assertThat(replayed).isEqualTo("A");
      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(doWork(round)).isExactlyInstanceOf(TaskHandoffSignal.class);
      assertThat(round.journal()).isEqualTo(answeredName());
    }

    @Test
    void a_handoff_is_not_a_divergence() {
      Round round = handingOff(Journal.empty(), "{}");
      doWork(round);

      assertThat(catchThrowable(round::requireFullyReplayed))
          .isExactlyInstanceOf(TaskHandoffSignal.class);
      assertThat(round.failure()).isEmpty();
    }

    @Test
    void a_round_that_does_not_hand_off_runs_its_first_step() {
      Round round = fresh();

      round.step("work", Integer.class, key -> work.incrementAndGet());

      assertThat(work).hasValue(1);
      assertThat(round.handedOff()).isFalse();
    }

    @Test
    void the_journal_json_is_a_new_tree_each_time() {
      Round round = round(answeredName());

      assertThat(round.journalJson())
          .isEqualTo(answeredName().toJson())
          .isNotSameAs(round.journalJson());
    }
  }

  @Nested
  class Task_rounds {

    private final List<ArrayNode> recorded = new ArrayList<>();

    private static Round.TaskInputs inputs(Journal journal, String responses) {
      return new Round.TaskInputs(
          EXEC,
          journal.toJson(),
          responses == null ? null : JSON.readTree(responses),
          object(FORM),
          NO_ARGUMENTS);
    }

    private Round task(Journal journal, String responses) {
      return Round.forTask(SERVICES, inputs(journal, responses), 65_536, recorded::add);
    }

    @Test
    void a_journaled_step_replays_without_handing_off() {
      AtomicInteger runs = new AtomicInteger();
      Round round = task(answeredName(), null);

      String replayed = round.step("a", String.class, never());
      assertThat(replayed).isEqualTo("A");
      assertThat(round.elicit(KEY, MESSAGE, Name.class)).isEqualTo(new Accepted<>(new Name("Ada")));
      int next = round.step("next", Integer.class, key -> runs.incrementAndGet());

      assertThat(next).isOne();
      assertThat(runs).hasValue(1);
      assertThat(round.handedOff()).isFalse();
      assertThat(round.executionId()).isEqualTo(EXEC);
      assertThat(round.journal().size()).isEqualTo(3);
    }

    @Test
    void the_recorder_sees_every_append_before_the_handler_continues() {
      Round round = task(Journal.empty(), ADA);

      round.step(
          "a",
          String.class,
          key -> {
            assertThat(recorded).isEmpty();
            return "A";
          });
      assertThat(recorded).hasSize(1);
      assertThat(recorded.getLast()).isEqualTo(round.journalJson()).hasSize(1);

      round.elicit(KEY, MESSAGE, Name.class);
      assertThat(recorded).hasSize(2);
      assertThat(recorded.getLast()).isEqualTo(round.journalJson()).hasSize(2);

      round.step(
          "b",
          String.class,
          key -> {
            assertThat(recorded).hasSize(2);
            return "B";
          });
      assertThat(recorded).hasSize(3);
      assertThat(recorded.getLast()).isEqualTo(round.journalJson()).hasSize(3);
    }

    @Test
    void replayed_entries_are_not_recorded_again() {
      Round round = task(answeredName(), null);

      round.step("a", String.class, never());
      round.elicit(KEY, MESSAGE, Name.class);

      assertThat(recorded).isEmpty();
    }

    @Test
    void an_answer_to_the_pending_elicit_is_recorded() {
      Round round = task(pendingName(), ADA);

      round.step("a", String.class, never());
      ElicitResult<Name> result = round.elicit(KEY, MESSAGE, Name.class);

      assertThat(result).isEqualTo(new Accepted<>(new Name("Ada")));
      assertThat(recorded).hasSize(1);
      assertThat(recorded.getLast()).isEqualTo(answeredName().toJson());
    }

    @Test
    void an_unanswered_elicit_suspends_without_recording() {
      Round round = task(Journal.empty(), null);
      round.step("a", String.class, key -> "A");

      Throwable thrown = askName(round);

      assertThat(thrown).isExactlyInstanceOf(InputRequiredSignal.class);
      assertThat(round.pendingInput().orElseThrow().key()).isEqualTo(KEY);
      assertThat(recorded).hasSize(1);
      assertThat(round.journalJson()).isEqualTo(pendingName().toJson());
    }

    @Test
    void a_task_round_caps_at_its_own_limit() {
      String big = "y".repeat(200);
      Round roomy =
          Round.forTask(services(100), inputs(Journal.empty(), null), 65_536, recorded::add);
      Round tight = Round.forTask(SERVICES, inputs(Journal.empty(), null), 100, recorded::add);

      roomy.step("big", String.class, key -> big);
      recorded.clear();
      Throwable thrown = catchThrowable(() -> tight.step("big", String.class, key -> big));

      assertThat(roomy.overCap()).isEmpty();
      assertThat(thrown)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The journal is over clew.tasks.max-journal-size");
      assertThat(tight.overCap()).hasValue(tight.journal().encodedSize());
      assertThat(recorded).isEmpty();
    }

    @Test
    void an_answer_over_the_task_cap_is_too_large_and_not_recorded() {
      String big = "x".repeat(200);
      Round round =
          Round.forTask(
              SERVICES,
              inputs(
                  Journal.empty(),
                  "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"" + big + "\"}}}"),
              150,
              recorded::add);

      Throwable thrown = askName(round);

      assertThat(thrown)
          .isExactlyInstanceOf(InvalidParams.class)
          .hasMessage("Input response 'user_name' is too large");
      assertThat(recorded).isEmpty();
    }

    @Test
    void a_task_round_never_hands_off() {
      Round round = task(Journal.empty(), null);

      String ran = round.step("a", String.class, key -> "A");

      assertThat(ran).isEqualTo("A");
      assertThat(round.handedOff()).isFalse();
    }

    @Test
    void a_task_round_binds_its_arguments() {
      JsonNode arguments = JSON.readTree("{\"greeting\":\"Hi\"}");
      Round round =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(EXEC, JSON.createArrayNode(), null, null, arguments),
              65_536,
              recorded::add);

      assertThat(round.arguments()).isEqualTo(arguments);
      assertThat(round.sealedArguments()).isEqualTo(arguments);
    }

    @Test
    void a_task_round_without_capabilities_cannot_elicit() {
      Round round =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(EXEC, JSON.createArrayNode(), null, null, NO_ARGUMENTS),
              65_536,
              recorded::add);

      assertThat(askName(round))
          .isExactlyInstanceOf(ProtocolError.class)
          .extracting(e -> ((ProtocolError) e).code())
          .isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
    }

    @Test
    void a_json_node_step_result_is_the_handlers_own_copy() {
      Round first = task(Journal.empty(), null);
      ObjectNode fresh = first.step("node", ObjectNode.class, key -> object("{\"a\":1}"));
      fresh.put("a", 99);
      ArrayNode journal = first.journalJson();
      ArrayNode copy = journal.deepCopy();

      assertThat(recorded.getLast().get(0).get("v")).isEqualTo(object("{\"a\":1}"));
      assertThat(journal.get(0).get("v")).isEqualTo(object("{\"a\":1}"));
      assertThat(first.journal().encodedSize()).isEqualTo(JSON.writeValueAsBytes(journal).length);

      Round second =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(EXEC, journal, null, object(FORM), NO_ARGUMENTS),
              65_536,
              recorded::add);
      ObjectNode replayed = second.step("node", ObjectNode.class, never());
      replayed.put("a", 7);
      JsonNode untyped = second.journalJson().get(0).get("v");
      Round third =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(EXEC, journal, null, object(FORM), NO_ARGUMENTS),
              65_536,
              recorded::add);
      ObjectNode again = third.step("node", ObjectNode.class, never());
      JsonNode untypedFresh = third.step("tree", JsonNode.class, key -> object("{\"b\":2}"));
      ((ObjectNode) untypedFresh).put("b", 3);

      assertThat(journal).isEqualTo(copy);
      assertThat(untyped).isEqualTo(object("{\"a\":1}"));
      assertThat(again).isEqualTo(object("{\"a\":1}")).isNotSameAs(journal.get(0).get("v"));
      assertThat(recorded.getLast().get(1).get("v")).isEqualTo(object("{\"b\":2}"));
    }

    @Test
    void a_recorder_failure_latches() {
      IllegalStateException lost = new IllegalStateException("lease lost");
      AtomicInteger runs = new AtomicInteger();
      Round round =
          Round.forTask(
              SERVICES,
              inputs(Journal.empty(), null),
              65_536,
              journal -> {
                throw lost;
              });

      Throwable first = catchThrowable(() -> round.step("a", String.class, key -> "A"));
      Throwable next =
          catchThrowable(() -> round.step("b", String.class, key -> "B" + runs.incrementAndGet()));
      Throwable elicit = askName(round);

      assertThat(first).isSameAs(lost);
      assertThat(next).isSameAs(lost);
      assertThat(elicit).isSameAs(lost);
      assertThat(runs).hasValue(0);
    }

    @Test
    void arrays_recorded_earlier_stay_unchanged_after_later_appends() {
      Round round = task(pendingName(), ADA);
      round.step("a", String.class, never());
      round.elicit(KEY, MESSAGE, Name.class);
      ArrayNode answered = recorded.getFirst();
      ArrayNode snapshot = answered.deepCopy();

      round.step("b", String.class, key -> "B");
      round.step("c", String.class, key -> "C");

      assertThat(recorded).hasSize(3);
      assertThat(recorded.getFirst()).isSameAs(answered).isEqualTo(snapshot).hasSize(2);
      assertThat(recorded.get(1)).hasSize(3);
    }

    @Test
    void the_task_journal_is_not_changed() {
      ArrayNode journal = pendingName().toJson();
      ArrayNode copy = journal.deepCopy();
      Round round =
          Round.forTask(
              SERVICES,
              new Round.TaskInputs(EXEC, journal, JSON.readTree(ADA), object(FORM), NO_ARGUMENTS),
              65_536,
              recorded::add);

      round.step("a", String.class, never());
      round.elicit(KEY, MESSAGE, Name.class);
      round.step("b", String.class, key -> "B");

      assertThat(journal).isEqualTo(copy);
    }

    @Test
    void task_inputs_require_an_execution_id_a_journal_and_arguments() {
      ArrayNode journal = JSON.createArrayNode();

      assertThatThrownBy(() -> new Round.TaskInputs(null, journal, null, null, NO_ARGUMENTS))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("executionId");
      assertThatThrownBy(() -> new Round.TaskInputs(EXEC, null, null, null, NO_ARGUMENTS))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("journal");
      assertThatThrownBy(() -> new Round.TaskInputs(EXEC, journal, null, null, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("arguments");
    }

    @Test
    void input_responses_must_be_an_object() {
      JsonNode notAnObject = JSON.readTree("[1]");
      ArrayNode journal = JSON.createArrayNode();

      assertThatThrownBy(() -> new Round.TaskInputs(EXEC, journal, notAnObject, null, NO_ARGUMENTS))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("inputResponses must be an object");
    }

    @Test
    void a_malformed_journal_is_rejected() {
      Round.TaskInputs malformed =
          new Round.TaskInputs(
              EXEC, (ArrayNode) JSON.readTree("[\"step\"]"), null, null, NO_ARGUMENTS);

      assertThatThrownBy(() -> Round.forTask(SERVICES, malformed, 65_536, recorded::add))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("The journal is malformed");
    }

    @Test
    void the_cap_must_be_positive_and_the_services_and_recorder_present() {
      Round.TaskInputs none = inputs(Journal.empty(), null);

      assertThatThrownBy(() -> Round.forTask(SERVICES, none, 0, recorded::add))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-journal-size: must be positive");
      assertThatThrownBy(() -> Round.forTask(SERVICES, none, 100, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("recorder");
      assertThatThrownBy(() -> Round.forTask(null, none, 100, recorded::add))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("services");
      assertThatThrownBy(() -> Round.forTask(SERVICES, null, 100, recorded::add))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("inputs");
    }
  }

  @Nested
  class Stopped {

    @Test
    void a_fresh_round_has_not_stopped() {
      assertThat(fresh().stopped()).isFalse();
    }

    @Test
    void a_round_that_ran_a_step_has_not_stopped() {
      Round round = fresh();
      round.step("a", String.class, key -> "x");

      assertThat(round.stopped()).isFalse();
    }

    @Test
    void a_suspended_round_has_stopped() {
      Round round = fresh();
      askName(round);

      assertThat(round.stopped()).isTrue();
    }

    @Test
    void a_round_that_handed_off_has_stopped() {
      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  EXEC, Journal.empty(), responses("{}"), object(FORM), NO_ARGUMENTS, NO_ARGUMENTS),
              true);
      catchThrowable(() -> round.step("work", Integer.class, key -> 1));

      assertThat(round.stopped()).isTrue();
    }
  }
}
