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

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.stdio.StdioTransport;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.core.Ordered;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioOutputGuardTest {

  private static final String WEB_TYPE = "spring.main.web-application-type";

  private final ByteArrayOutputStream realStdout = new ByteArrayOutputStream();
  private final PrintStream stderr =
      new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
  private final StdioOutputGuard guard = new StdioOutputGuard(() -> realStdout, () -> stderr);
  private final MockEnvironment environment = new MockEnvironment();

  private PrintStream originalOut;

  @BeforeEach
  void rememberSystemOut() {
    originalOut = System.out;
    StdioOutputGuard.release();
  }

  @AfterEach
  void restoreSystemOut() {
    System.setOut(originalOut);
    StdioOutputGuard.release();
  }

  @Test
  void the_guard_redirects_system_out_to_stderr() {
    guard.postProcessEnvironment(environment, new SpringApplication());

    assertThat(System.out).isSameAs(stderr);
    assertThat(StdioOutputGuard.protocolOut()).isSameAs(realStdout);
    assertThat(environment.getProperty(WEB_TYPE)).isEqualTo("none");
  }

  @Test
  void the_guard_captures_once() {
    guard.postProcessEnvironment(environment, new SpringApplication());
    PrintStream other = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

    new StdioOutputGuard(ByteArrayOutputStream::new, () -> other)
        .postProcessEnvironment(new MockEnvironment(), new SpringApplication());

    assertThat(System.out).isSameAs(stderr);
    assertThat(StdioOutputGuard.protocolOut()).isSameAs(realStdout);
  }

  @Test
  void a_web_application_type_the_user_set_wins() {
    environment.setProperty(WEB_TYPE, "servlet");

    guard.postProcessEnvironment(environment, new SpringApplication());

    assertThat(environment.getProperty(WEB_TYPE)).isEqualTo("servlet");
  }

  @Test
  void the_guard_does_nothing_when_stdio_is_disabled() {
    environment.setProperty("clew.stdio.enabled", "false");

    guard.postProcessEnvironment(environment, new SpringApplication());

    assertThat(System.out).isSameAs(originalOut);
    assertThat(environment.getProperty(WEB_TYPE)).isNull();
  }

  @Test
  void the_guard_does_nothing_without_the_stdio_module() {
    SpringApplication application = new SpringApplication();
    application.setResourceLoader(
        new DefaultResourceLoader(new FilteredClassLoader(StdioTransport.class)));

    guard.postProcessEnvironment(environment, application);

    assertThat(System.out).isSameAs(originalOut);
    assertThat(environment.getProperty(WEB_TYPE)).isNull();
  }

  @Test
  void the_real_streams_are_the_process_standard_output_and_error() {
    OutputStream captured = StdioOutputGuard.protocolOut();

    assertThat(captured).isNotNull();
    assertThat(System.out).isNotSameAs(originalOut);
  }

  @Test
  void it_runs_after_the_config_data_is_loaded() {
    assertThat(guard.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
  }
}
