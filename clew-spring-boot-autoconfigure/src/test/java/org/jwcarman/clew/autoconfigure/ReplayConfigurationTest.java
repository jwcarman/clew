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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ReplayConfigurationTest {

  private static final String EPHEMERAL_WARNING =
      "No encryption key is configured; using an ephemeral key. Requests waiting for input"
          + " will not survive a restart or work across nodes. Configure an encryption key,"
          + " usually with clew.encryption.active-key"
          + " (generate one with openssl rand -base64 32).";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A tool that journals a step, so it needs the replay. */
  public static class Stepper {
    @ClewTool(description = "Stepped")
    public String stepped(ClewToolContext ctx) {
      return ctx.step("greeting", String.class, () -> "hello");
    }
  }

  /** A tool that takes no context. */
  public static class Plain {
    @ClewTool(description = "Plain")
    public String plain() {
      return "plain";
    }
  }

  /** A prompt that takes a context, so it can elicit. */
  public static class Asker {
    @ClewPrompt(description = "Asks")
    public String asks(ClewPromptContext ctx) {
      return ctx.identity().toString();
    }
  }

  /** A resource that takes a context, so it can elicit. */
  public static class Reader {
    @ClewResource(uri = "clew://reader", description = "Reads")
    public String reads(ClewResourceContext ctx) {
      return ctx.identity().toString();
    }
  }

  /** A completer that takes a context, which cannot elicit, and the prompt it completes. */
  public static class Completer {
    @ClewPrompt(name = "asks", description = "Asks")
    public String asks(@Schema(description = "A name") String name) {
      return name;
    }

    @ClewCompletion(prompt = "asks", argument = "name")
    public List<String> completes(String name, ClewCompletionContext ctx) {
      return List.of(name + ctx.identity());
    }
  }

  /** Discards notifications and responses: the handlers under test only return their result. */
  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  private static String key(int seed) {
    byte[] bytes = new byte[32];
    Arrays.fill(bytes, (byte) seed);
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  /** What the {@code clew.encryption} properties failed startup with. */
  private static Throwable keyFailure(AssertableApplicationContext context) {
    Throwable current = context.getStartupFailure();
    while (!(current instanceof IllegalStateException)) {
      current = current.getCause();
    }
    return current;
  }

  private static JsonNode callTool(AssertableApplicationContext context, String name) {
    return context
        .getBean(MethodRegistry.class)
        .find("tools/call")
        .orElseThrow(() -> new AssertionError("No tools/call"))
        .handle(JSON.readTree("{\"name\":\"" + name + "\",\"arguments\":{}}"), CTX, new NoSink());
  }

  /** Runs {@code runner}, which must start, and returns what the scanner logged at WARN. */
  private static List<ILoggingEvent> scannerWarnings(
      ApplicationContextRunner runner, ContextConsumer<AssertableApplicationContext> check) {
    Logger scanner = (Logger) LoggerFactory.getLogger(ClewHandlerScanner.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    boolean additive = scanner.isAdditive();
    scanner.setAdditive(false);
    logs.start();
    scanner.addAppender(logs);
    try {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        check.accept(context);
      });
    } finally {
      scanner.detachAppender(logs);
      scanner.setAdditive(additive);
      logs.stop();
    }
    return logs.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
  }

  @Nested
  class Without_a_key {

    @Test
    void no_key_starts_and_steps_work() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Stepper.class),
              context -> {
                assertThat(context).hasSingleBean(Replay.class);
                JsonNode result = callTool(context, "stepped");
                assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("hello");
              });

      assertThat(warnings).hasSize(1);
    }

    @Test
    void no_key_uses_an_ephemeral_key_and_warns_when_a_handler_takes_a_context() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Stepper.class),
              context -> assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isTrue());

      assertThat(warnings)
          .singleElement()
          .satisfies(event -> assertThat(event.getFormattedMessage()).isEqualTo(EPHEMERAL_WARNING));
    }

    @Test
    void no_key_and_a_prompt_context_warns() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Asker.class),
              context -> assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isTrue());

      assertThat(warnings).hasSize(1);
    }

    @Test
    void no_key_and_a_resource_context_warns() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Reader.class),
              context -> assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isTrue());

      assertThat(warnings).hasSize(1);
    }

    @Test
    void no_key_and_only_a_completion_context_logs_no_warn() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Completer.class),
              context -> assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isTrue());

      assertThat(warnings).isEmpty();
    }

    @Test
    void no_key_and_no_context_handler_logs_no_warn() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner.withBean(Plain.class),
              context -> assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isTrue());

      assertThat(warnings).isEmpty();
    }
  }

  @Nested
  class With_a_blank_key {

    @Test
    void an_empty_key_fails_startup() {
      runner
          .withBean(Stepper.class)
          .withPropertyValues("clew.encryption.active-key=")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context))
                .hasMessage("clew.encryption.active-key: must not be blank");
          });
    }

    @Test
    void a_whitespace_key_fails_startup() {
      runner
          .withPropertyValues("clew.encryption.active-key=   ")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context))
                .hasMessage("clew.encryption.active-key: must not be blank");
          });
    }

    @Test
    void a_blank_key_with_previous_keys_fails_startup() {
      runner
          .withPropertyValues(
              "clew.encryption.active-key=", "clew.encryption.previous-keys=" + key(2))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context))
                .hasMessage("clew.encryption.active-key: must not be blank");
          });
    }
  }

  @Nested
  class With_keys {

    @Test
    void a_configured_key_logs_no_warn() {
      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner
                  .withBean(Stepper.class)
                  .withPropertyValues("clew.encryption.active-key=" + key(1)),
              context -> {
                assertThat(context.getBean(EncryptionKeys.class).isEphemeral()).isFalse();
                JsonNode result = callTool(context, "stepped");
                assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("hello");
              });

      assertThat(warnings).isEmpty();
    }

    @Test
    void valid_keys_start() {
      runner
          .withPropertyValues(
              "clew.encryption.active-key=" + key(1),
              "clew.encryption.previous-keys=" + key(2) + "," + key(3))
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void bad_base64_fails_startup_naming_the_property_without_the_value() {
      runner
          .withPropertyValues("clew.encryption.active-key=not*base64*at-all")
          .run(context -> {
            assertThat(context).hasFailed();
            String message = keyFailure(context).getMessage();
            assertThat(message).startsWith("clew.encryption.active-key");
            assertThat(message).doesNotContain("not*base64*at-all");
          });
    }

    @Test
    void short_key_fails_startup() {
      runner
          .withPropertyValues(
              "clew.encryption.active-key=" + Base64.getEncoder().encodeToString(new byte[16]))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context).getMessage()).startsWith("clew.encryption.active-key");
          });
    }

    @Test
    void duplicate_key_fails_startup() {
      runner
          .withPropertyValues(
              "clew.encryption.active-key=" + key(1), "clew.encryption.previous-keys=" + key(1))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context).getMessage())
                .startsWith("clew.encryption.previous-keys[0]");
          });
    }

    @Test
    void previous_without_active_fails_startup() {
      runner
          .withPropertyValues("clew.encryption.previous-keys=" + key(2))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(keyFailure(context).getMessage()).startsWith("clew.encryption.active-key");
          });
    }
  }

  /** The keys had {@code clew.replay} names before 0.4.0. */
  @Nested
  class With_a_renamed_property {

    private static final String VALUE = "OLD-KEY-TEXT";

    private void assertRefused(ApplicationContextRunner application, String name) {
      application.run(context -> {
        assertThat(context).hasFailed();
        assertThat(context.getStartupFailure()).message().doesNotContain(VALUE);
        assertThat(rootCause(context.getStartupFailure()))
            .isExactlyInstanceOf(IllegalStateException.class)
            .hasMessage(
                "clew.replay."
                    + name
                    + " is now clew.encryption."
                    + name
                    + ", and the old name is not read; rename it");
      });
    }

    @ParameterizedTest
    @CsvSource({
      "clew.replay.active-key, active-key",
      "clew.replay.activeKey, active-key",
      "clew.replay.active_key, active-key",
      "clew.replay.previous-keys, previous-keys",
      "clew.replay.previousKeys[0], previous-keys"
    })
    void a_property_fails_startup_naming_the_new_one(String property, String name) {
      assertRefused(runner.withPropertyValues(property + "=" + VALUE), name);
    }

    @ParameterizedTest
    @CsvSource({
      "CLEW_REPLAY_ACTIVEKEY, active-key",
      "CLEW_REPLAY_ACTIVE_KEY, active-key",
      "CLEW_REPLAY_PREVIOUSKEYS, previous-keys",
      "CLEW_REPLAY_PREVIOUSKEYS_0, previous-keys",
      "CLEW_REPLAY_PREVIOUS_KEYS_0_, previous-keys"
    })
    void an_environment_variable_fails_startup_naming_the_new_one(String variable, String name) {
      SystemEnvironmentPropertySource variables =
          new SystemEnvironmentPropertySource(
              "test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
              Map.of(variable, VALUE));

      assertRefused(
          runner.withInitializer(
              context -> context.getEnvironment().getPropertySources().addFirst(variables)),
          name);
    }

    @Test
    void a_blank_one_fails_too() {
      assertRefused(runner.withPropertyValues("clew.replay.active-key="), "active-key");
    }

    @Test
    void one_fails_beside_the_new_name_and_the_applications_own_keys() {
      assertRefused(
          runner
              .withBean(EncryptionKeys.class, () -> EncryptionKeys.of(key(1), List.of()))
              .withPropertyValues(
                  "clew.replay.active-key=" + VALUE, "clew.encryption.active-key=" + key(1)),
          "active-key");
    }
  }

  @Nested
  class With_the_applications_own_keys {

    @Test
    void they_replace_clews_and_the_properties_are_not_read() {
      EncryptionKeys own = EncryptionKeys.of(key(1), List.of(key(2)));

      List<ILoggingEvent> warnings =
          scannerWarnings(
              runner
                  .withBean(Stepper.class)
                  .withBean(EncryptionKeys.class, () -> own)
                  .withPropertyValues("clew.encryption.active-key=not*base64*at-all"),
              context -> assertThat(context.getBean(EncryptionKeys.class)).isSameAs(own));

      assertThat(warnings).isEmpty();
    }
  }

  @Nested
  class Limits {

    @Test
    void ttl_and_size_bind() {
      runner
          .withPropertyValues("clew.replay.token-ttl=2m", "clew.replay.max-journal-size=32KB")
          .run(context -> {
            ClewProperties.Replay replay = context.getBean(ClewProperties.class).replay();
            assertThat(replay.tokenTtl()).isEqualTo(Duration.ofMinutes(2));
            assertThat(replay.maxJournalSize().toBytes()).isEqualTo(32_768);
          });
    }

    @Test
    void defaults_are_ten_minutes_and_64_kilobytes() {
      runner.run(context -> {
        ClewProperties.Replay replay = context.getBean(ClewProperties.class).replay();
        assertThat(replay.tokenTtl()).isEqualTo(Duration.ofMinutes(10));
        assertThat(replay.maxJournalSize()).isEqualTo(DataSize.ofKilobytes(64));
      });
    }

    @Test
    void a_zero_ttl_fails_naming_the_property() {
      runner
          .withPropertyValues("clew.replay.token-ttl=0s")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .startsWith("clew.replay.token-ttl");
          });
    }

    @Test
    void a_zero_size_fails_naming_the_property() {
      runner
          .withPropertyValues("clew.replay.max-journal-size=0B")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .startsWith("clew.replay.max-journal-size");
          });
    }

    @Test
    void a_negative_size_fails_naming_the_property() {
      runner
          .withPropertyValues("clew.replay.max-journal-size=-3GB")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .startsWith("clew.replay.max-journal-size");
          });
    }

    @Test
    void replay_size_over_int_max_fails_naming_the_property() {
      runner
          .withPropertyValues("clew.replay.max-journal-size=3GB")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .startsWith("clew.replay.max-journal-size");
          });
    }
  }
}
