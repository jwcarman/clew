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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpSettingsTest {

  private static final Duration TIMEOUT = Duration.ofMinutes(1);

  @Nested
  class Valid_settings {

    @Test
    void the_origin_list_is_copied() {
      List<String> origins = new ArrayList<>(List.of("https://a.example"));
      ClewHttpSettings settings = new ClewHttpSettings(origins, 10, Duration.ZERO);
      origins.add("https://b.example");

      assertThat(settings.allowedOrigins()).containsExactly("https://a.example");
    }
  }

  @Nested
  class Origins {

    static Stream<Arguments> rejected() {
      String shape =
          "scheme://host with an optional :port and nothing else (no path, trailing slash or wildcard)";
      return Stream.of(
          arguments("https://app.example/", shape),
          arguments("https://app.example/path", shape),
          arguments("*", shape),
          arguments("HTTPS://app.example", "lower case"),
          arguments("https://App.Example", "lower case"),
          arguments("http://[::A]:3000", "lower case"),
          arguments("http://app.example:80", "default port"),
          arguments("https://app.example:443", "default port"),
          arguments("https://user@app.example", shape),
          arguments("https://app.example?x=1", shape),
          arguments("https://app.example#top", shape),
          arguments("app.example", shape),
          arguments("https://", shape),
          arguments("https://app.example.", "trailing dot"));
    }

    @ParameterizedTest
    @MethodSource("rejected")
    void an_origin_a_browser_would_never_send_is_rejected(String origin, String fragment) {
      List<String> origins = List.of(origin);

      assertThatThrownBy(() -> new ClewHttpSettings(origins, 10, TIMEOUT))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("allowed-origins: ")
          .hasMessageContaining(fragment)
          .hasMessageContaining(origin);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "https://app.example",
          "http://localhost:8080",
          "http://[::1]:3000",
          "http://app.example:443",
          "https://app.example:80"
        })
    void an_origin_as_a_browser_sends_it_is_accepted(String origin) {
      assertThat(new ClewHttpSettings(List.of(origin), 10, TIMEOUT).allowedOrigins())
          .containsExactly(origin);
    }

    @Test
    void a_null_origin_is_rejected() {
      List<String> origins = new ArrayList<>();
      origins.add(null);

      assertThatThrownBy(() -> new ClewHttpSettings(origins, 10, TIMEOUT))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("allowed-origins: ");
    }
  }

  @Nested
  class Body_limit {

    @Test
    void a_non_positive_body_limit_is_rejected() {
      List<String> none = List.of();

      assertThatThrownBy(() -> new ClewHttpSettings(none, 0, TIMEOUT))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("max-request-bytes: must be positive");
    }

    @Test
    void a_body_limit_of_integer_max_value_is_rejected_because_the_reader_needs_one_more_byte() {
      List<String> none = List.of();

      assertThatThrownBy(() -> new ClewHttpSettings(none, Integer.MAX_VALUE, TIMEOUT))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("max-request-bytes: must be at most 2147483646 bytes");
    }

    @Test
    void the_largest_body_limit_is_accepted() {
      assertThat(new ClewHttpSettings(List.of(), Integer.MAX_VALUE - 1, TIMEOUT).maxRequestBytes())
          .isEqualTo(Integer.MAX_VALUE - 1);
    }
  }

  @Nested
  class Timeout {

    @Test
    void a_negative_timeout_is_rejected() {
      List<String> none = List.of();
      Duration negative = Duration.ofSeconds(-1);

      assertThatThrownBy(() -> new ClewHttpSettings(none, 10, negative))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("request-timeout: must not be negative, but is PT-1S");
    }

    @Test
    void zero_means_no_timeout_and_is_accepted() {
      assertThat(new ClewHttpSettings(List.of(), 10, Duration.ZERO).requestTimeout()).isZero();
    }
  }
}
