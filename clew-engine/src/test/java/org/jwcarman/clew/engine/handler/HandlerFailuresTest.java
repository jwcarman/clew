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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.Serial;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.elicit.ClewElicitationDeclinedException;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.error.TranslatedError;
import org.jwcarman.clew.engine.access.DenialTranslator;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.methodical.MethodInvocationException;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerFailuresTest {

  private static final String LABEL = "prompt 'greeting'";
  private static final String HINT = "Throw ClewProtocolException to send a protocol error";

  static class CityMissing extends Exception {
    @Serial private static final long serialVersionUID = 1L;

    CityMissing(String message) {
      super(message);
    }
  }

  static class Translated extends ClewProtocolException {
    @Serial private static final long serialVersionUID = 1L;

    Translated() {
      super(ProtocolError.of(-32000, "own error"));
    }
  }

  static class ToolTranslatedProtocol extends ClewProtocolException {
    @Serial private static final long serialVersionUID = 1L;

    ToolTranslatedProtocol() {
      super(ProtocolError.of(-32000, "own error"));
    }
  }

  static class ToolTranslated extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    ToolTranslated() {
      super("tool secret");
    }
  }

  static class Fragile extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    Fragile() {
      super("fragile secret");
    }
  }

  static class ReturnsNothing extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;
  }

  public static class Unserializable {
    public String getValue() {
      throw new IllegalStateException("cannot serialize");
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final HandlerFailures failures =
      new HandlerFailures(
          new ExceptionTranslators(
              List.of(
                  ClewExceptionTranslator.of(
                      CityMissing.class,
                      e -> ProtocolError.invalidParams("No such city").withData(Map.of("id", 7))),
                  ClewExceptionTranslator.of(
                      Translated.class, e -> ProtocolError.of(-32001, "translated")),
                  ClewExceptionTranslator.of(ToolTranslated.class, e -> ToolError.of("for tools")),
                  ClewExceptionTranslator.of(
                      ToolTranslatedProtocol.class, e -> ToolError.of("for tools")),
                  ClewExceptionTranslator.of(
                      Fragile.class,
                      e -> {
                        throw new IllegalStateException("translator secret");
                      }),
                  ClewExceptionTranslator.of(ReturnsNothing.class, e -> null))),
          json,
          json);
  private final Logger logger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void attach_log_appender() {
    originalLevel = logger.getLevel();
    originalAdditive = logger.isAdditive();
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(originalLevel);
    logger.setAdditive(originalAdditive);
    logs.stop();
    Thread.interrupted();
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  private JsonRpcException failure(RuntimeException thrown) {
    return failures.toProtocolFailure(LABEL, thrown);
  }

  private void assertInternalError(JsonRpcException error, String secret) {
    assertThat(error).isInstanceOf(JsonRpcException.InternalError.class);
    assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
    assertThat(error).hasMessage("Internal error");
    assertThat(error.data()).isNull();
    assertThat(error.getMessage()).doesNotContain(secret);
  }

  @Nested
  class From_a_protocol_error {

    @Test
    void code_message_and_data_are_kept() {
      JsonRpcException error =
          failures.fromProtocolError(
              LABEL, ProtocolError.of(-32000, "bad").withData(Map.of("id", 7)));

      assertThat(error).isInstanceOf(JsonRpcException.ProtocolError.class);
      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error).hasMessage("bad");
      assertThat(error.data().get("id").asInt()).isEqualTo(7);
    }

    @Test
    void no_data_means_no_data_node() {
      JsonRpcException error =
          failures.fromProtocolError(LABEL, ProtocolError.invalidParams("bad"));

      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.data()).isNull();
    }

    @Test
    void data_that_will_not_serialize_is_an_internal_error_and_a_warning() {
      JsonRpcException error =
          failures.fromProtocolError(
              LABEL, ProtocolError.of(-32000, "bad").withData(new Unserializable()));

      assertInternalError(error, "cannot serialize");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("-32000").contains(LABEL);
            assertThat(event.getThrowableProxy()).isNotNull();
          });
    }
  }

  @Nested
  class An_argument_failure {

    @Test
    void is_invalid_params_naming_the_argument() {
      JsonRpcException error =
          failure(new ArgumentException("city", "Missing required argument: city"));

      assertThat(error).isInstanceOf(JsonRpcException.InvalidParams.class);
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error).hasMessage("Missing required argument: city");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void is_logged_at_debug_with_the_cause_class_and_never_the_client_value() {
      failure(
          new ArgumentException(
              "count",
              "Argument 'count' is not a valid integer",
              new NumberFormatException("For input string: \"secret-value\"")));

      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .contains(LABEL)
                .contains("'count'")
                .contains(NumberFormatException.class.getName())
                .doesNotContain("secret-value");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void without_a_cause_is_logged_as_missing() {
      failure(new ArgumentException("city", "Missing required argument: city"));

      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> assertThat(event.getFormattedMessage()).contains("(missing)"));
    }
  }

  @Nested
  class A_clew_protocol_exception {

    @Test
    void sends_its_code_message_and_data() {
      JsonRpcException error =
          failure(
              new ClewProtocolException(
                  ProtocolError.of(-32000, "Unknown city").withData(Map.of("city", "Atlantis")),
                  new IllegalStateException("cause secret")));

      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error).hasMessage("Unknown city");
      assertThat(error.data().get("city").asString()).isEqualTo("Atlantis");
      assertThat(error.data().toString()).doesNotContain("cause secret");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void with_a_tool_error_translator_is_an_internal_error_with_the_hint() {
      JsonRpcException error = failure(new ToolTranslatedProtocol());

      assertInternalError(error, "own error");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> assertThat(event.getFormattedMessage()).contains(HINT));
    }

    @Test
    void with_a_translator_is_translated_first() {
      JsonRpcException error = failure(new Translated());

      assertThat(error.code()).isEqualTo(-32001);
      assertThat(error).hasMessage("translated");
    }
  }

  @Nested
  class A_translator {

    @Test
    void protocol_error_is_sent() {
      JsonRpcException error =
          failure(new MethodInvocationException("wrapped", new CityMissing("city secret")));

      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error).hasMessage("No such city");
      assertThat(error.data().get("id").asInt()).isEqualTo(7);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void tool_error_is_an_internal_error_with_the_hint() {
      JsonRpcException error = failure(new ToolTranslated());

      assertInternalError(error, "for tools");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(LABEL)
                .contains(ToolTranslated.class.getName())
                .contains(HINT);
            assertThat(event.getThrowableProxy()).isNotNull();
          });
    }

    @Test
    void that_throws_is_an_internal_error_logging_both_failures() {
      JsonRpcException error = failure(new Fragile());

      assertInternalError(error, "secret");
      assertThat(warnings()).hasSize(2);
      assertThat(warnings().get(0).getFormattedMessage())
          .contains(LABEL)
          .contains(Fragile.class.getName())
          .contains("IllegalStateException");
      assertThat(warnings().get(0).getThrowableProxy().getClassName())
          .isEqualTo(Fragile.class.getName());
      assertThat(warnings().get(1).getThrowableProxy().getMessage()).isEqualTo("translator secret");
    }

    @Test
    void that_returns_null_is_an_internal_error_and_one_warning() {
      JsonRpcException error = failure(new ReturnsNothing());

      assertInternalError(error, "null");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(ReturnsNothing.class.getName())
                .contains("returned null");
            assertThat(event.getThrowableProxy().getClassName())
                .isEqualTo(ReturnsNothing.class.getName());
          });
    }
  }

  @Nested
  class Any_other_exception {

    @Test
    void is_an_internal_error_hiding_its_message_with_one_warning() {
      JsonRpcException error = failure(new RuntimeException("secret"));

      assertInternalError(error, "secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(LABEL)
                .contains(RuntimeException.class.getName())
                .doesNotContain(HINT);
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo("secret");
          });
    }

    @Test
    void an_unexpected_exception_never_reaches_the_client() {
      JsonRpcException error = failure(new IllegalStateException("db password is hunter2"));

      assertThat(error)
          .isInstanceOf(JsonRpcException.InternalError.class)
          .hasMessage("Internal error");
      assertThat(error.data()).isNull();
      assertThat(error.getMessage()).doesNotContain("hunter2");
      assertThat(error.getCause()).isNull();
    }

    @Test
    void a_clew_tool_exception_is_an_internal_error_with_the_hint() {
      JsonRpcException error = failure(new ClewToolException("tool secret"));

      assertInternalError(error, "tool secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(LABEL)
                .contains(ClewToolException.class.getName())
                .contains(HINT);
            assertThat(event.getThrowableProxy()).isNotNull();
          });
    }

    @Test
    void a_wrapped_checked_exception_without_a_translator_is_logged_unwrapped() {
      JsonRpcException error =
          failure(new MethodInvocationException("wrapped", new Exception("checked secret")));

      assertInternalError(error, "checked secret");
      assertThat(warnings().get(0).getThrowableProxy().getClassName())
          .isEqualTo(Exception.class.getName());
    }
  }

  @Nested
  class A_declined_elicitation {

    @Test
    void declined_in_a_prompt_is_internal_error_logged_at_debug_not_warn() {
      JsonRpcException error = failure(ClewElicitationDeclinedException.declined());

      assertInternalError(error, "declined");
      assertThat(warnings()).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "prompt 'greeting' stopped because the user declined the elicitation; the"
                        + " client was told only \"Internal error\"");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void cancelled_is_internal_error_logged_at_debug_naming_the_cancel() {
      JsonRpcException error = failure(ClewElicitationDeclinedException.cancelled());

      assertInternalError(error, "cancelled");
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "prompt 'greeting' stopped because the user cancelled the elicitation; the"
                        + " client was told only \"Internal error\"");
          });
    }

    @Test
    void a_translators_protocol_error_wins() {
      HandlerFailures translated =
          new HandlerFailures(
              new ExceptionTranslators(
                  List.of(
                      ClewExceptionTranslator.of(
                          ClewElicitationDeclinedException.class,
                          e -> ProtocolError.of(-32001, "declined")))),
              json,
              json);

      JsonRpcException error =
          translated.toProtocolFailure(LABEL, ClewElicitationDeclinedException.declined());

      assertThat(error.code()).isEqualTo(-32001);
      assertThat(error).hasMessage("declined");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_translators_tool_error_is_still_logged_at_debug() {
      HandlerFailures translated =
          new HandlerFailures(
              new ExceptionTranslators(
                  List.of(
                      ClewExceptionTranslator.of(
                          ClewElicitationDeclinedException.class, e -> ToolError.of("no")))),
              json,
              json);

      JsonRpcException error =
          translated.toProtocolFailure(LABEL, ClewElicitationDeclinedException.declined());

      assertInternalError(error, "no");
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class A_null_result {

    @Test
    void is_an_internal_error_with_one_warning_naming_the_handler() {
      JsonRpcException error = failures.nullResult(LABEL);

      assertInternalError(error, "null");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(LABEL)
                .contains("returned null")
                .contains("Internal error");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void a_bad_result_is_an_internal_error_with_one_warning_naming_the_problem() {
      JsonRpcException error = failures.badResult(LABEL, "returned a null message");

      assertInternalError(error, "message");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains(LABEL)
                  .contains("returned a null message"));
    }
  }

  @Nested
  class Failures_that_are_rethrown {

    @Test
    void an_error_cause_is_rethrown() {
      var thrown = new MethodInvocationException("wrapped", new AssertionError("an Error"));

      assertThatThrownBy(() -> failure(thrown))
          .isExactlyInstanceOf(AssertionError.class)
          .hasMessage("an Error");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void cancellation_is_rethrown() {
      var thrown = new IllegalStateException(new InterruptedException("cancelled"));

      assertThatThrownBy(() -> failure(thrown)).isSameAs(thrown);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_interrupted_thread_is_rethrown() {
      var thrown = new RuntimeException("anything");
      Thread.currentThread().interrupt();

      assertThatThrownBy(() -> failure(thrown)).isSameAs(thrown);
    }

    @Test
    void a_clew_exception_is_rethrown() {
      var thrown = new JsonRpcException.InvalidParams("nope");

      assertThatThrownBy(() -> failure(thrown)).isSameAs(thrown);
    }
  }

  @Nested
  class Writing_a_result {

    @Test
    void returns_what_the_renderer_built() {
      JsonNode built = json.createObjectNode();

      assertThat(HandlerFailures.write(LABEL, () -> built)).isSameAs(built);
    }

    @Test
    void a_value_the_renderer_cannot_write_is_an_internal_error_with_one_warning() {
      Supplier<JsonNode> failing = () -> json.valueToTree(new Unserializable());

      assertThatThrownBy(() -> HandlerFailures.write(LABEL, failing))
          .isInstanceOf(JsonRpcException.InternalError.class)
          .hasMessage("Internal error")
          .satisfies(error -> assertThat(((JsonRpcException) error).data()).isNull());
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "The result of prompt 'greeting' could not be written; the client was told"
                        + " only \"Internal error\"");
            assertThat(event.getThrowableProxy().getMessage()).contains("cannot serialize");
          });
    }

    @Test
    void any_other_renderer_failure_leaves_for_the_transport() {
      Supplier<JsonNode> failing =
          () -> {
            throw new IllegalStateException("renderer bug");
          };

      assertThatThrownBy(() -> HandlerFailures.write(LABEL, failing))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("renderer bug");
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class For_events {

    static class Refused extends RuntimeException {
      @Serial private static final long serialVersionUID = 1L;

      Refused() {
        super("refused secret");
      }
    }

    static class RefusedByVote extends Refused {
      @Serial private static final long serialVersionUID = 1L;
    }

    /** An integration that recognises {@link Refused}. */
    private final HandlerAccess access =
        new HandlerAccess() {
          @Override
          public HandlerGate gate(HandlerMethod handler, Object bean) {
            return HandlerGate.OPEN;
          }

          @Override
          public boolean isDenial(Throwable failure) {
            return failure instanceof Refused;
          }
        };

    /** The integration's own translator. */
    private final DenialTranslator<Refused> integrations =
        new DenialTranslator<>() {
          @Override
          public Class<Refused> exceptionType() {
            return Refused.class;
          }

          @Override
          public TranslatedError translate(Refused exception) {
            return ProtocolError.of(-32001, "Forbidden");
          }
        };

    private HandlerFailures policy(ClewExceptionTranslator<?>... translators) {
      return new HandlerFailures(new ExceptionTranslators(List.of(translators)), json, json);
    }

    private JsonRpcException eventFailure(HandlerFailures policy, RuntimeException thrown) {
      return policy.forEvents(access).withoutExceptionMessages().toProtocolFailure(LABEL, thrown);
    }

    private void assertForbidden(JsonRpcException error) {
      assertThat(error.code()).isEqualTo(-32024);
      assertThat(error).hasMessage("Forbidden");
      assertThat(error.data()).isNull();
      assertThat(logs.list)
          .noneSatisfy(event -> assertThat(event.getFormattedMessage()).contains("secret"));
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_denial_is_the_events_forbidden() {
      assertForbidden(eventFailure(policy(), new RefusedByVote()));
    }

    @Test
    void an_integrations_own_translator_is_passed_over() {
      HandlerFailures policy = policy(integrations);

      assertForbidden(eventFailure(policy, new RefusedByVote()));
      assertThat(policy.toProtocolFailure(LABEL, new RefusedByVote()).code()).isEqualTo(-32001);
    }

    @Test
    void a_translator_for_every_exception_does_not_take_denials_from_the_integration() {
      var every =
          ClewExceptionTranslator.of(
              RuntimeException.class, e -> ProtocolError.of(-32050, "Something failed"));

      assertForbidden(eventFailure(policy(every, integrations), new Refused()));
    }

    @Test
    void an_applications_translator_for_the_denial_wins() {
      var same = ClewExceptionTranslator.of(Refused.class, e -> ProtocolError.of(-32050, "No"));
      var narrower =
          ClewExceptionTranslator.of(RefusedByVote.class, e -> ProtocolError.of(-32051, "Voted"));
      HandlerFailures policy = policy(same, narrower, integrations);

      assertThat(eventFailure(policy, new Refused()).code()).isEqualTo(-32050);
      assertThat(eventFailure(policy, new RefusedByVote()).code()).isEqualTo(-32051);
    }

    @Test
    void any_other_failure_is_answered_as_a_handlers() {
      JsonRpcException error = eventFailure(policy(integrations), new RuntimeException("secret"));

      assertInternalError(error, "secret");
    }

    @Test
    void an_integration_that_recognises_nothing_changes_nothing() {
      JsonRpcException error =
          policy().forEvents(HandlerAccess.OPEN).toProtocolFailure(LABEL, new Refused());

      assertInternalError(error, "secret");
    }
  }

  @Nested
  class Without_exception_messages {

    private final HandlerFailures quiet = failures.withoutExceptionMessages();

    /**
     * No warning carries the exception or {@code secret}, its message, and each is logged again at
     * DEBUG with the exception.
     */
    private void assertQuiet(String secret) {
      assertThat(warnings())
          .isNotEmpty()
          .allSatisfy(event -> {
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getFormattedMessage()).contains(LABEL).doesNotContain(secret);
          });
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.DEBUG)
          .hasSameSizeAs(warnings())
          .allSatisfy(event -> assertThat(event.getThrowableProxy()).isNotNull());
    }

    @Test
    void a_failure_is_warned_about_by_its_class() {
      JsonRpcException error = quiet.toProtocolFailure(LABEL, new RuntimeException("secret"));

      assertInternalError(error, "secret");
      assertQuiet("secret");
      assertThat(warnings().getFirst().getFormattedMessage())
          .contains(RuntimeException.class.getName());
    }

    @Test
    void a_translator_that_throws_is_warned_about_by_its_class() {
      JsonRpcException error = quiet.toProtocolFailure(LABEL, new Fragile());

      assertInternalError(error, "secret");
      assertQuiet("secret");
      assertThat(warnings()).hasSize(2);
      assertThat(warnings().getFirst().getFormattedMessage())
          .contains(Fragile.class.getName(), IllegalStateException.class.getName());
    }

    @Test
    void data_that_will_not_serialize_is_warned_about_without_its_message() {
      JsonRpcException error =
          quiet.fromProtocolError(
              LABEL, ProtocolError.of(-32000, "bad").withData(new Unserializable()));

      assertInternalError(error, "cannot serialize");
      assertQuiet("cannot serialize");
    }

    @Test
    void a_translator_still_applies() {
      JsonRpcException error = quiet.toProtocolFailure(LABEL, new Translated());

      assertThat(error).hasMessage("translated");
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class A_label_as_a_sentence {

    @Test
    void starts_with_a_capital() {
      assertThat(HandlerFailures.capitalised("resource 'files://x'"))
          .isEqualTo("Resource 'files://x'");
    }
  }
}
