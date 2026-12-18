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

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  @Nested
  class Binding {

    @Test
    void defaults_apply_when_nothing_is_configured() {
      runner.run(context -> {
        ClewProperties properties = context.getBean(ClewProperties.class);
        assertThat(properties.server().name()).isNull();
        assertThat(properties.server().version()).isEqualTo("0.0.0");
        assertThat(properties.server().title()).isNull();
        assertThat(properties.http().path()).isEqualTo("/mcp");
        assertThat(properties.http().allowedOrigins()).isEmpty();
        assertThat(properties.http().maxRequestBytes())
            .isEqualTo(DataSize.ofBytes(ClewHttpSettings.DEFAULT_MAX_REQUEST_BYTES));
        assertThat(properties.http().requestTimeout())
            .isEqualTo(ClewHttpSettings.DEFAULT_REQUEST_TIMEOUT);
      });
    }

    @Test
    void properties_bind() {
      runner
          .withPropertyValues(
              "clew.http.path=/x",
              "clew.http.allowed-origins=https://a.example,https://b.example",
              "clew.http.max-request-bytes=1MB",
              "clew.http.request-timeout=45s",
              "clew.server.name=y",
              "clew.server.version=1.2.3",
              "clew.server.title=Why")
          .run(context -> {
            ClewProperties properties = context.getBean(ClewProperties.class);
            assertThat(properties.http().path()).isEqualTo("/x");
            assertThat(properties.http().allowedOrigins())
                .isEqualTo(List.of("https://a.example", "https://b.example"));
            assertThat(properties.http().maxRequestBytes()).isEqualTo(DataSize.ofMegabytes(1));
            assertThat(properties.http().requestTimeout()).isEqualTo(Duration.ofSeconds(45));
            assertThat(properties.server().name()).isEqualTo("y");
            assertThat(properties.server().version()).isEqualTo("1.2.3");
            assertThat(properties.server().title()).isEqualTo("Why");
          });
    }

    @Test
    void a_port_that_is_only_another_schemes_default_binds() {
      runner
          .withPropertyValues(
              "clew.http.allowed-origins=http://app.example:443,https://app.example:80")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void origins_of_scheme_host_and_optional_port_bind() {
      runner
          .withPropertyValues(
              "clew.http.allowed-origins=https://app.example,http://localhost:8080,http://[::1]:3000")
          .run(context -> assertThat(context).hasNotFailed());
    }
  }

  @Nested
  class Path_validation {

    @Test
    void a_blank_path_fails_startup() {
      runner
          .withPropertyValues("clew.http.path=")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.path");
          });
    }

    @Test
    void a_path_without_a_leading_slash_fails_startup() {
      runner
          .withPropertyValues("clew.http.path=mcp")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.path")
                .contains("/");
          });
    }
  }

  @Nested
  class Origin_validation {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "*",
          "https://app.example/",
          "https://app.example/path",
          "app.example",
          "https://app.example?x=1",
          "https://app.example#top",
          "https://user@app.example",
          "https://"
        })
    void an_allowed_origin_that_is_not_scheme_host_and_port_fails_startup(String origin) {
      runner
          .withPropertyValues("clew.http.allowed-origins=" + origin)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.allowed-origins")
                .contains(origin);
          });
    }

    @ParameterizedTest
    @ValueSource(strings = {"HTTPS://app.example", "https://App.Example", "http://[::A]:3000"})
    void an_allowed_origin_that_is_not_lower_case_fails_startup(String origin) {
      runner
          .withPropertyValues("clew.http.allowed-origins=" + origin)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.allowed-origins")
                .contains("lower case")
                .contains(origin);
          });
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://app.example:80", "https://app.example:443"})
    void an_allowed_origin_with_its_default_port_fails_startup(String origin) {
      runner
          .withPropertyValues("clew.http.allowed-origins=" + origin)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.allowed-origins")
                .contains("default port")
                .contains(origin);
          });
    }
  }
}
