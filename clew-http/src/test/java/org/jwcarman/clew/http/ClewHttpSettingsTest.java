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

  @Nested
  class Defaults {

    @Test
    void defaults_to_loopback_origins_4_mib_and_five_minutes() {
      ClewHttpSettings settings = ClewHttpSettings.defaults();

      assertThat(settings.allowedOrigins()).isEmpty();
      assertThat(settings.maxRequestBytes()).isEqualTo(4 * 1024 * 1024);
      assertThat(settings.requestTimeout()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void a_missing_origin_list_is_empty() {
      assertThat(new ClewHttpSettings(null, 10, null).allowedOrigins()).isEmpty();
    }

    @Test
    void a_missing_timeout_falls_back_to_the_default() {
      assertThat(new ClewHttpSettings(null, 10, null).requestTimeout())
          .isEqualTo(Duration.ofMinutes(5));
    }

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

      assertThatThrownBy(() -> new ClewHttpSettings(origins, 10, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("allowed origin")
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
      assertThat(new ClewHttpSettings(List.of(origin), 10, null).allowedOrigins())
          .containsExactly(origin);
    }

    @Test
    void a_null_origin_is_rejected() {
      List<String> origins = new ArrayList<>();
      origins.add(null);

      assertThatThrownBy(() -> new ClewHttpSettings(origins, 10, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("allowed origin");
    }
  }

  @Nested
  class Body_limit {

    @Test
    void a_non_positive_body_limit_is_rejected() {
      assertThatThrownBy(() -> new ClewHttpSettings(null, 0, null))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_body_limit_of_integer_max_value_is_rejected_because_the_reader_needs_one_more_byte() {
      assertThatThrownBy(() -> new ClewHttpSettings(null, Integer.MAX_VALUE, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("maxRequestBytes")
          .hasMessageContaining(String.valueOf(Integer.MAX_VALUE - 1));
    }

    @Test
    void the_largest_body_limit_is_accepted() {
      assertThat(new ClewHttpSettings(null, Integer.MAX_VALUE - 1, null).maxRequestBytes())
          .isEqualTo(Integer.MAX_VALUE - 1);
    }
  }

  @Nested
  class Timeout {

    @Test
    void a_negative_timeout_is_rejected() {
      Duration negative = Duration.ofSeconds(-1);

      assertThatThrownBy(() -> new ClewHttpSettings(null, 10, negative))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_timeout_beyond_the_nanosecond_range_is_rejected() {
      Duration tooLong = ClewHttpSettings.MAX_REQUEST_TIMEOUT.plusNanos(1);

      assertThatThrownBy(() -> new ClewHttpSettings(null, 10, tooLong))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("requestTimeout");
    }

    @Test
    void the_largest_timeout_is_accepted() {
      assertThat(
              new ClewHttpSettings(null, 10, ClewHttpSettings.MAX_REQUEST_TIMEOUT).requestTimeout())
          .isEqualTo(Duration.ofNanos(Long.MAX_VALUE));
    }
  }
}
