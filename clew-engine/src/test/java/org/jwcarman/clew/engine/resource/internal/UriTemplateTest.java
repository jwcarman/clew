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
package org.jwcarman.clew.engine.resource.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.jwcarman.clew.engine.resource.ResourceRegistry.MAX_TEMPLATE_URI_LENGTH;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class UriTemplateTest {

  @Nested
  class Matching {

    @Test
    void matches_and_extracts_one_variable() {
      UriTemplate template = UriTemplate.parse("test://template/{id}/data");

      assertThat(template.match("test://template/123/data")).contains(Map.of("id", "123"));
      assertThat(template.match("test://template/123/other")).isEmpty();
      assertThat(template.match("test://template/123/data/more")).isEmpty();
      assertThat(template.match("prefix-test://template/123/data")).isEmpty();
    }

    @Test
    void matches_several_variables() {
      UriTemplate template = UriTemplate.parse("users://{org}/{user}/profile");

      assertThat(template.match("users://acme/ada/profile"))
          .contains(Map.of("org", "acme", "user", "ada"));
    }

    @Test
    void reserved_variable_spans_segments() {
      UriTemplate template = UriTemplate.parse("files://{bucket}/{+path}");

      assertThat(template.match("files://docs/guides/setup/install.md"))
          .contains(Map.of("bucket", "docs", "path", "guides/setup/install.md"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"files://docs/a/b?x=1", "files://docs/a/b#top", "files://docs/a?b/c"})
    void reserved_variable_stops_at_query_and_fragment(String uri) {
      UriTemplate template = UriTemplate.parse("files://{bucket}/{+path}");

      assertThat(template.match(uri)).isEmpty();
    }

    @Test
    void a_literal_query_after_a_reserved_variable_matches() {
      UriTemplate template = UriTemplate.parse("files://{+path}?raw");

      assertThat(template.match("files://a/b/c?raw")).contains(Map.of("path", "a/b/c"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"test://template/a/b/data", "test://template/a?b/data"})
    void simple_variable_stops_at_slash_query_and_fragment(String uri) {
      UriTemplate template = UriTemplate.parse("test://template/{id}/data");

      assertThat(template.match(uri)).isEmpty();
    }

    @Test
    void simple_variable_stops_at_slash() {
      UriTemplate template = UriTemplate.parse("test://{id}");

      assertThat(template.match("test://a/b")).isEmpty();
      assertThat(template.match("test://a#b")).isEmpty();
    }

    @Test
    void decodes_percent_escapes() {
      UriTemplate template = UriTemplate.parse("test://template/{id}/data");

      assertThat(template.match("test://template/a%2Fb/data")).contains(Map.of("id", "a/b"));
      assertThat(template.match("test://template/caf%C3%A9/data")).contains(Map.of("id", "café"));
      assertThat(template.match("test://template/%2fx%3F/data")).contains(Map.of("id", "/x?"));
    }

    @Test
    void reserved_variable_decodes_too() {
      UriTemplate template = UriTemplate.parse("files://{+path}");

      assertThat(template.match("files://a%20b/c%23d")).contains(Map.of("path", "a b/c#d"));
    }

    @Test
    void plus_is_literal() {
      UriTemplate template = UriTemplate.parse("test://{id}");

      assertThat(template.match("test://a+b")).contains(Map.of("id", "a+b"));
    }

    @Test
    void empty_segment_does_not_match() {
      UriTemplate template = UriTemplate.parse("test://template/{id}/data");

      assertThat(template.match("test://template//data")).isEmpty();
    }

    @Test
    void empty_reserved_value_does_not_match() {
      UriTemplate template = UriTemplate.parse("files://{bucket}/{+path}");

      assertThat(template.match("files://docs/")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "%", "%2", "%zz", "a%2", "%C3", "%C3%28", "%FF", "%/0", "%0/", "%:0", "%@0", "%`0", "%G0",
          "%0g"
        })
    void malformed_escape_does_not_match(String value) {
      UriTemplate template = UriTemplate.parse("test://template/{id}/data");

      assertThat(template.match("test://template/" + value + "/data")).isEmpty();
    }

    @Test
    void literal_regex_characters_match_only_themselves() {
      UriTemplate template = UriTemplate.parse("test://a.b/(x)/{id}");

      assertThat(template.match("test://a.b/(x)/1")).contains(Map.of("id", "1"));
      assertThat(template.match("test://aXb/(x)/1")).isEmpty();
    }

    @Test
    void a_template_without_variables_matches_only_itself() {
      UriTemplate template = UriTemplate.parse("test://fixed");

      assertThat(template.match("test://fixed")).contains(Map.of());
      assertThat(template.match("test://fixed2")).isEmpty();
    }
  }

  @Nested
  class Following_literal {

    @Test
    void a_simple_value_cannot_contain_the_character_that_follows_it() {
      UriTemplate template = UriTemplate.parse("dates://{y}-{m}-{d}");

      assertThat(template.match("dates://2026-12-18"))
          .contains(Map.of("y", "2026", "m", "12", "d", "18"));
      assertThat(template.match("dates://20-26-12-18"))
          .contains(Map.of("y", "20", "m", "26", "d", "12-18"));
    }

    @Test
    void a_value_holding_the_following_character_does_not_match() {
      UriTemplate template = UriTemplate.parse("keys://{key}-end");

      assertThat(template.match("keys://a-b-end")).isEmpty();
      assertThat(template.match("keys://a%2Db-end")).contains(Map.of("key", "a-b"));
    }

    @Test
    void the_encoded_form_of_that_character_matches_decoded() {
      UriTemplate template = UriTemplate.parse("dates://{y}-{m}-{d}");

      assertThat(template.match("dates://20%2D26-12-18"))
          .contains(Map.of("y", "20-26", "m", "12", "d", "18"));
    }

    @Test
    void a_letter_after_a_variable_is_excluded_too() {
      UriTemplate template = UriTemplate.parse("notes://{id}x");

      assertThat(template.match("notes://abx")).contains(Map.of("id", "ab"));
      assertThat(template.match("notes://axbx")).isEmpty();
    }
  }

  @Nested
  class Bounded_matching {

    private static final Duration FAST = Duration.ofMillis(200);

    @Test
    void separated_simple_variables_fail_fast_on_a_long_near_miss() {
      UriTemplate template = UriTemplate.parse("dates://{y}-{m}-{d}");
      String uri = "dates://" + "a-".repeat(1000) + "#";

      Optional<Map<String, String>> result =
          assertTimeoutPreemptively(FAST, () -> template.match(uri));

      assertThat(result).isEmpty();
    }

    @Test
    void a_reserved_then_simple_variable_fails_fast_on_a_long_near_miss() {
      UriTemplate template = UriTemplate.parse("files://{+dir}/{file}");
      String uri = "files://" + "a/".repeat(1019) + "#";

      Optional<Map<String, String>> result =
          assertTimeoutPreemptively(FAST, () -> template.match(uri));

      assertThat(uri).hasSizeLessThanOrEqualTo(2048);
      assertThat(result).isEmpty();
    }

    @Test
    void a_simple_value_of_the_longest_matched_length_matches() {
      UriTemplate template = UriTemplate.parse("notes://{id}");
      String value = "a".repeat(MAX_TEMPLATE_URI_LENGTH - "notes://".length());

      Optional<Map<String, String>> result =
          assertTimeoutPreemptively(FAST, () -> template.match("notes://" + value));

      assertThat(result).contains(Map.of("id", value));
    }

    @Test
    void a_reserved_value_of_the_longest_matched_length_matches() {
      UriTemplate template = UriTemplate.parse("files://{+path}");
      String value = "a/".repeat(1019) + "bc";
      String uri = "files://" + value;

      Optional<Map<String, String>> result =
          assertTimeoutPreemptively(FAST, () -> template.match(uri));

      assertThat(uri).hasSize(MAX_TEMPLATE_URI_LENGTH);
      assertThat(result).contains(Map.of("path", value));
    }

    @Test
    void a_reserved_then_simple_variable_still_matches() {
      UriTemplate template = UriTemplate.parse("files://{+dir}/{file}");

      assertThat(template.match("files://a/b/c.txt"))
          .contains(Map.of("dir", "a/b", "file", "c.txt"));
    }
  }

  @Nested
  class Parsing {

    @ParameterizedTest
    @ValueSource(
        strings = {"test://{a}{b}", "test://{+a}{b}", "test://{a}{+b}", "test://x/{a}{b}/y"})
    void rejects_adjacent_expressions(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("adjacent");
    }

    @ParameterizedTest
    @ValueSource(strings = {"test://{+a}/{+b}", "test://{+a}/{+b}/{+c}"})
    void rejects_more_than_one_reserved_variable(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("one {+name}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"test://{a}%2D{b}", "test://{a}%20", "test://x/{a}%/y"})
    void rejects_a_percent_right_after_a_simple_variable(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("'%'");
    }

    @Test
    void allows_a_percent_after_a_reserved_variable_or_later_in_a_literal() {
      assertThat(UriTemplate.parse("test://{+a}%20x").match("test://p/q%20x"))
          .contains(Map.of("a", "p/q"));
      assertThat(UriTemplate.parse("test://{a}-%20").match("test://p-%20"))
          .contains(Map.of("a", "p"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#", ".", "/", ";", "?", "&", "=", ",", "!", "@", "|"})
    void rejects_each_operator(String operator) {
      String text = "test://{" + operator + "id}";

      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("operator");
    }

    @ParameterizedTest
    @ValueSource(strings = {"test://{id*}", "test://{id:3}", "test://{+id*}", "test://{+id:10}"})
    void rejects_modifiers(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("modifier");
    }

    @ParameterizedTest
    @ValueSource(strings = {"test://{a,b}", "test://{+a,b}"})
    void rejects_lists(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text)
          .hasMessageContaining("list");
    }

    @Test
    void rejects_repeated_variable() {
      assertThatThrownBy(() -> UriTemplate.parse("test://{id}/{+id}"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("'id'")
          .hasMessageContaining("more than once");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "test://{}",
          "test://{+}",
          "test://{id",
          "test://id}",
          "test://{a{b}}",
          "test://{a b}",
          "test://{a-b}",
          "test://{.a}"
        })
    void rejects_empty_unbalanced_and_malformed_expressions(String text) {
      assertThatThrownBy(() -> UriTemplate.parse(text))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(text);
    }

    @Test
    void accepts_a_long_dotted_variable_name() {
      String name = "a.".repeat(2000) + "z";

      assertThat(UriTemplate.parse("test://{" + name + "}").variables()).containsExactly(name);
    }

    @Test
    void lists_variables_in_order() {
      UriTemplate template = UriTemplate.parse("files://{bucket}/{+path}/v{version}");

      assertThat(template.variables()).containsExactly("bucket", "path", "version");
      assertThat(template.reservedCount()).isEqualTo(1);
      assertThat(template.template()).isEqualTo("files://{bucket}/{+path}/v{version}");
    }

    @Test
    void allows_underscores_digits_and_dotted_names() {
      UriTemplate template = UriTemplate.parse("test://{a_1}/{b.c}");

      assertThat(template.variables()).containsExactly("a_1", "b.c");
      assertThat(template.match("test://x/y")).contains(Map.of("a_1", "x", "b.c", "y"));
    }

    @Test
    void literal_length_counts_literals_only() {
      assertThat(UriTemplate.parse("test://template/{id}/data").literalLength())
          .isEqualTo("test://template/".length() + "/data".length());
      assertThat(UriTemplate.parse("files://{bucket}/{+path}").literalLength())
          .isEqualTo("files://".length() + "/".length());
      assertThat(UriTemplate.parse("test://fixed").literalLength())
          .isEqualTo("test://fixed".length());
    }

    @Test
    void skeleton_drops_the_variable_names() {
      assertThat(UriTemplate.parse("files://{bucket}/{+path}").skeleton())
          .isEqualTo("files://{}/{+}");
      assertThat(UriTemplate.parse("files://{b}/{+p}").skeleton())
          .isEqualTo(UriTemplate.parse("files://{bucket}/{+path}").skeleton());
    }
  }
}
