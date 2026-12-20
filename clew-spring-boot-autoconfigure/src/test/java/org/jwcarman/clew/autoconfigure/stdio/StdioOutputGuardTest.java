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
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.stdio.StdioTransport;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioOutputGuardTest {

  private static final String WEB_TYPE = "spring.main.web-application-type";
  private static final DeferredLogFactory LOGS = Supplier::get;

  private final ByteArrayOutputStream realStdout = new ByteArrayOutputStream();
  private final PrintStream stderr =
      new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
  private final StdioOutputGuard guard = new StdioOutputGuard(() -> realStdout, () -> stderr, LOGS);
  private final MockEnvironment environment = new MockEnvironment();
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger guardLogger = (Logger) LoggerFactory.getLogger(StdioOutputGuard.class);

  private PrintStream originalOut;

  @BeforeEach
  void rememberSystemOut() {
    originalOut = System.out;
    StdioOutputGuard.release();
    logs.start();
    guardLogger.addAppender(logs);
    guardLogger.setLevel(Level.INFO);
  }

  @AfterEach
  void restoreSystemOut() {
    System.setOut(originalOut);
    StdioOutputGuard.release();
    guardLogger.detachAppender(logs);
    guardLogger.setLevel(null);
  }

  private static SpringApplication application(WebApplicationType deduced) {
    SpringApplication application = new SpringApplication();
    application.setWebApplicationType(deduced);
    return application;
  }

  private void assertUntouched() {
    assertThat(originalOut).isSameAs(System.out);
  }

  private long infoLines() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.INFO).count();
  }

  @Nested
  class Capturing {

    @Test
    void the_guard_redirects_system_out_to_stderr() {
      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));

      assertThat(stderr).isSameAs(System.out);
      assertThat(StdioOutputGuard.protocolOut()).isSameAs(realStdout);
      assertThat(environment.getProperty(WEB_TYPE)).isEqualTo("none");
    }

    @Test
    void the_guard_captures_once() {
      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));
      PrintStream other =
          new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

      new StdioOutputGuard(ByteArrayOutputStream::new, () -> other, LOGS)
          .postProcessEnvironment(new MockEnvironment(), application(WebApplicationType.NONE));

      assertThat(stderr).isSameAs(System.out);
      assertThat(StdioOutputGuard.protocolOut()).isSameAs(realStdout);
    }

    @Test
    void the_real_streams_are_the_process_standard_output_and_error() {
      OutputStream captured = StdioOutputGuard.protocolOut();

      assertThat(captured).isNotNull();
      assertThat(originalOut).isNotSameAs(System.out);
    }

    @Test
    void it_runs_after_the_config_data_is_loaded() {
      assertThat(guard.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
    }
  }

  @Nested
  class Web_applications {

    @Test
    void without_clew_http_the_web_type_defaults_to_none() {
      SpringApplication application = application(WebApplicationType.SERVLET);
      application.setResourceLoader(
          new DefaultResourceLoader(new FilteredClassLoader(ClewHttpController.class)));

      guard.postProcessEnvironment(environment, application);

      assertThat(stderr).isSameAs(System.out);
      assertThat(environment.getProperty(WEB_TYPE)).isEqualTo("none");
    }

    @Test
    void with_clew_http_a_web_application_turns_stdio_off_with_one_info_line() {
      guard.postProcessEnvironment(environment, application(WebApplicationType.SERVLET));

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isNull();
      assertThat(infoLines()).isEqualTo(1);
      assertThat(logs.list.getFirst().getFormattedMessage())
          .contains("servlet web application", "stdio transport is off");
    }

    @Test
    void a_web_type_the_user_set_turns_stdio_off() {
      environment.setProperty(WEB_TYPE, "reactive");

      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isEqualTo("reactive");
      assertThat(infoLines()).isEqualTo(1);
    }

    @Test
    void a_web_type_of_none_the_user_set_serves_stdio_even_with_clew_http() {
      environment.setProperty(WEB_TYPE, "none");

      guard.postProcessEnvironment(environment, application(WebApplicationType.SERVLET));

      assertThat(stderr).isSameAs(System.out);
      assertThat(infoLines()).isZero();
    }
  }

  @Nested
  class Backing_off {

    @Test
    void the_guard_does_nothing_when_stdio_is_disabled() {
      environment.setProperty("clew.stdio.enabled", "false");

      guard.postProcessEnvironment(environment, application(WebApplicationType.SERVLET));

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isNull();
      assertThat(infoLines()).isZero();
    }

    @Test
    void the_guard_does_nothing_without_the_stdio_module() {
      SpringApplication application = application(WebApplicationType.NONE);
      application.setResourceLoader(
          new DefaultResourceLoader(new FilteredClassLoader(StdioTransport.class)));

      guard.postProcessEnvironment(environment, application);

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isNull();
    }

    @Test
    void the_guard_does_nothing_in_a_spring_boot_test_context() {
      environment.setProperty(StdioActivation.TEST_CONTEXT, "true");

      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isNull();
    }

    @Test
    void the_guard_does_nothing_in_a_test_slice() {
      environment
          .getPropertySources()
          .addFirst(new MapPropertySource(StdioActivation.INLINED_TEST_PROPERTIES, Map.of()));

      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));

      assertUntouched();
      assertThat(environment.getProperty(WEB_TYPE)).isNull();
    }

    @Test
    void an_explicit_enable_wins_in_a_spring_boot_test_context() {
      environment.setProperty(StdioActivation.TEST_CONTEXT, "true");
      environment.setProperty("clew.stdio.enabled", "true");

      guard.postProcessEnvironment(environment, application(WebApplicationType.NONE));

      assertThat(stderr).isSameAs(System.out);
    }
  }

  @Nested
  class Probes {

    @Test
    void every_class_the_guard_probes_is_a_native_hint() {
      assertThat(ProbedNames.all()).contains(StdioOutputGuard.TRANSPORT, StdioOutputGuard.HTTP);
    }
  }
}
