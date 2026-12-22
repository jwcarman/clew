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
package org.jwcarman.clew.autoconfigure.stdio;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.stdio.StdioSettings;
import org.jwcarman.clew.stdio.StdioTransport;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewStdioAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final ApplicationArguments NO_ARGS = new DefaultApplicationArguments();

  private static final String CALL =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\","
          + "\"arguments\":{\"name\":\"stdio\"},\"_meta\":{"
          + "\"io.modelcontextprotocol/protocolVersion\":\""
          + ProtocolVersion.CURRENT
          + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}\n";

  /** A tool to call over the transport. */
  public static class Greeter {
    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  private ApplicationContextRunner runner(String input) {
    StdioStreams streams =
        new StdioStreams(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out);
    return ClewTestRunners.applicationContext()
        .withConfiguration(
            AutoConfigurations.of(
                ClewEngineAutoConfiguration.class, ClewStdioAutoConfiguration.class))
        .withBean(StdioStreams.class, () -> streams)
        .withBean(Greeter.class);
  }

  @Nested
  class Activation {

    @Test
    void the_transport_starts_when_stdio_is_on_the_classpath() {
      runner(CALL)
          .run(context -> {
            assertThat(context).hasSingleBean(StdioTransport.class);

            context.getBean(ApplicationRunner.class).run(NO_ARGS);

            JsonNode response = JSON.readTree(out.toString(StandardCharsets.UTF_8));
            assertThat(response.path("id").asInt()).isEqualTo(1);
            assertThat(response.at("/result/content/0/text").asString()).isEqualTo("Hello, stdio");
          });
    }

    @Test
    void clew_stdio_enabled_false_backs_off() {
      runner("")
          .withPropertyValues("clew.stdio.enabled=false")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(StdioTransport.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
          });
    }

    @Test
    void it_backs_off_in_a_spring_boot_test_context() {
      runner("")
          .withPropertyValues(StdioActivation.TEST_CONTEXT + "=true")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(StdioTransport.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
          });
    }

    @Test
    void it_backs_off_in_a_test_slice() {
      runner("")
          .withInitializer(context ->
              context
                  .getEnvironment()
                  .getPropertySources()
                  .addFirst(
                      new MapPropertySource(StdioActivation.INLINED_TEST_PROPERTIES, Map.of())))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(StdioTransport.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
          });
    }

    @Test
    void an_explicit_enable_wins_in_a_spring_boot_test_context() {
      runner("")
          .withPropertyValues(StdioActivation.TEST_CONTEXT + "=true", "clew.stdio.enabled=true")
          .run(context -> assertThat(context).hasSingleBean(StdioTransport.class));
    }

    @Test
    void with_both_starters_a_web_application_serves_http_only() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewStdioAutoConfiguration.class))
          .withBean(Greeter.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ClewHttpController.class);
            assertThat(context).doesNotHaveBean(StdioTransport.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
          });
    }

    @Test
    void it_backs_off_without_the_stdio_module() {
      runner("")
          .withClassLoader(new FilteredClassLoader(StdioTransport.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
          });
    }

    @Test
    void the_default_streams_are_standard_input_and_the_guarded_output() {
      PrintStream originalOut = System.out;
      StdioOutputGuard.release();
      try {
        StdioStreams streams = new ClewStdioAutoConfiguration().clewStdioStreams();

        assertThat(streams.out()).isSameAs(StdioOutputGuard.protocolOut());
        assertThat(streams.in()).isSameAs(System.in);
      } finally {
        System.setOut(originalOut);
        StdioOutputGuard.release();
      }
    }
  }

  @Nested
  class Lifecycle {

    @Test
    void eof_closes_the_context() {
      runner(CALL)
          .run(context -> {
            ConfigurableApplicationContext source = context.getSourceApplicationContext();

            context.getBean(ApplicationRunner.class).run(NO_ARGS);

            assertThat(source.isActive()).isFalse();
          });
    }
  }

  @Nested
  class Properties {

    @Test
    void properties_bind() {
      runner("")
          .withPropertyValues("clew.stdio.max-message-bytes=1KB", "clew.stdio.shutdown-grace=3s")
          .run(context ->
              assertThat(context.getBean(StdioSettings.class))
                  .isEqualTo(new StdioSettings(1024, Duration.ofSeconds(3))));
    }

    @Test
    void the_defaults_are_four_mebibytes_and_ten_seconds() {
      runner("")
          .run(context ->
              assertThat(context.getBean(StdioSettings.class))
                  .isEqualTo(new StdioSettings(4 * 1024 * 1024, Duration.ofSeconds(10))));
    }

    @Test
    void a_bad_limit_names_its_property() {
      runner("")
          .withPropertyValues("clew.stdio.max-message-bytes=3GB")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(failureNaming(context.getStartupFailure(), "clew.stdio.max-message-bytes: "))
                .contains("must be at most 2147483646 bytes");
          });
    }

    @Test
    void the_line_limit_reaches_the_transport() {
      runner("{\"jsonrpc\":\"2.0\",\"pad\":\"" + "x".repeat(64) + "\"}\n")
          .withPropertyValues("clew.stdio.max-message-bytes=64B")
          .run(context -> {
            context.getBean(ApplicationRunner.class).run(NO_ARGS);

            JsonNode response = JSON.readTree(out.toString(StandardCharsets.UTF_8));
            assertThat(response.at("/error/code").asInt()).isEqualTo(ErrorCodes.INVALID_REQUEST);
            assertThat(response.at("/error/message").asString())
                .isEqualTo("Message exceeds the 64-byte limit");
          });
    }

    /**
     * Returns the message of the first failure in the cause chain that starts with {@code name}.
     */
    private static String failureNaming(Throwable failure, String name) {
      Throwable current = failure;
      while (!String.valueOf(current.getMessage()).startsWith(name)) {
        current = current.getCause();
        assertThat(current).as("a cause naming the property").isNotNull();
      }
      return current.getMessage();
    }
  }

  @Nested
  class Banner {

    @Test
    void the_banner_names_the_stdio_transport() {
      Logger logger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.autoconfigure");
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      logger.addAppender(logs);
      logger.setAdditive(false);
      logger.setLevel(Level.INFO);
      try {
        runner("")
            .run(context -> {
              ConfigurableApplicationContext source = context.getSourceApplicationContext();
              source.publishEvent(
                  new ApplicationStartedEvent(
                      new SpringApplication(), new String[0], source, Duration.ZERO));
            });
      } finally {
        logger.detachAppender(logs);
        logger.setAdditive(true);
        logger.setLevel(null);
      }

      assertThat(logs.list)
          .anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("· stdio"));
    }
  }
}
