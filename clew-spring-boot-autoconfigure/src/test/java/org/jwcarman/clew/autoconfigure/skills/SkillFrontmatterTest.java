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

package org.jwcarman.clew.autoconfigure.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillFrontmatterTest {

  private static final String F = "classpath:skills/demo/SKILL.md";

  private static String withKey(String raw) {
    return "---\nname: a\ndescription: d\nkey: " + raw + "\n---\n";
  }

  private static Object valueOf(String raw) {
    return SkillFrontmatter.parse(withKey(raw), F).get("key");
  }

  @Nested
  class Plain_scalars {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            10         | 10         | Long
            -7         | -7         | Long
            0          | 0          | Long
            1.5        | 1.5        | Double
            -0.25      | -0.25      | Double
            1.5e+3     | 1500.0     | Double
            true       | true       | Boolean
            "010"      | 010        | String
            "yes"      | yes        | String
            plain text | plain text | String
            null       |            | null
            """)
    void plain_scalars_every_host_reads_alike_resolve(String raw, String expected, String type) {
      Object expectedValue =
          switch (type) {
            case "Long" -> Long.valueOf(expected);
            case "Double" -> Double.valueOf(expected);
            case "Boolean" -> Boolean.valueOf(expected);
            case "String" -> expected;
            default -> null;
          };
      Map<String, Object> frontmatter = SkillFrontmatter.parse(withKey(raw), F);
      assertThat(frontmatter).containsEntry("key", expectedValue);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "yes",
          "Yes",
          "no",
          "on",
          "OFF",
          "y",
          "N",
          "010",
          "-010",
          "0o17",
          "0b101",
          "-0x1F",
          "0x1_F",
          "1_000",
          "1:30",
          "1e3",
          "1.5e3",
          "-.5",
          "+.5",
          "1.5_0",
          "1._",
          "1.0_0e+3",
          "1_0.5e+3",
          "1_0e3",
          "1_e5",
          "._5",
          "._",
          "+._5e3",
          "1_0.5",
          "="
        })
    void a_scalar_yaml_1_1_and_1_2_read_differently_fails_saying_to_quote_it(String raw) {
      String skillMd = withKey(raw);
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 4: 'key: "
                  + raw
                  + "' is read differently by YAML 1.1 and YAML 1.2 hosts; quote it");
    }

    @Test
    void an_ambiguous_key_fails_naming_the_key() {
      String skillMd = "---\nname: a\ndescription: d\nyes: 1\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 4: key 'yes' is read differently by YAML 1.1 and YAML 1.2 hosts; quote it");
    }

    @Test
    void an_unquoted_date_key_fails_as_read_differently() {
      String skillMd = "---\nname: a\ndescription: d\n2026-01-01: x\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 4: key '2026-01-01' is read differently by YAML 1.1 and YAML 1.2 hosts;"
                  + " quote it");
    }

    @Test
    void an_ambiguous_list_item_names_the_key_holding_the_list() {
      String skillMd = "---\nname: a\ndescription: d\ntags: [ok, on]\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 4: 'tags: on' is read differently by YAML 1.1 and YAML 1.2 hosts; quote it");
    }

    @Test
    void an_ambiguous_nested_value_names_its_own_key() {
      String skillMd =
          "---\nname: a\ndescription: d\nmetadata:\n  items:\n    - enabled: off\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 6: 'enabled: off' is read differently by YAML 1.1 and YAML 1.2 hosts;"
                  + " quote it");
    }

    @Test
    void a_tilde_value_fails_saying_to_write_null() {
      String skillMd = withKey("~");
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F + ": line 4: 'key: ~' is read differently by YAML hosts; write null or quote it");
    }

    @Test
    void a_tilde_key_fails_saying_to_quote_it() {
      String skillMd = "---\nname: a\n~: x\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(F + ": line 3: key '~' is read differently by YAML hosts; quote it");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.2.3", "0.1.0", "-foo", ".hidden", "._x", "1e", "1_0e", "1.5e"})
    void a_scalar_no_host_reads_as_a_number_is_a_string(String raw) {
      assertThat(valueOf(raw)).isEqualTo(raw);
    }

    @Test
    void a_quoted_tilde_is_a_string() {
      assertThat(valueOf("\"~\"")).isEqualTo("~");
    }

    @Test
    void a_null_value_is_null() {
      assertThat(SkillFrontmatter.parse(withKey("null"), F)).containsEntry("key", null);
    }

    @Test
    void a_quoted_ambiguous_value_is_a_string() {
      assertThat(valueOf("'yes'")).isEqualTo("yes");
    }

    @Test
    void a_block_scalar_is_a_string() {
      Map<String, Object> frontmatter =
          SkillFrontmatter.parse("---\nname: a\nkey: |\n  10\n---\n", F);
      assertThat(frontmatter).containsEntry("key", "10\n");
    }

    @Test
    void a_quoted_key_is_a_string() {
      Map<String, Object> frontmatter = SkillFrontmatter.parse("---\nname: a\n'yes': 1\n---\n", F);
      assertThat(frontmatter).containsEntry("yes", 1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-01-01", "2026-01-01T10:00:00Z", "2026-1-1 10:00:00"})
    void an_unquoted_date_fails_saying_to_quote_it(String raw) {
      String skillMd = withKey(raw);
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F
                  + ": line 4: 'key: "
                  + raw
                  + "' is an unquoted date, which YAML 1.1 hosts read as a timestamp; quote it");
    }

    @ParameterizedTest
    @ValueSource(strings = {".inf", "-.Inf", ".nan", "1.0e+400"})
    void a_non_finite_number_fails_saying_to_quote_it(String raw) {
      String skillMd = withKey(raw);
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(F + ": line 4: 'key: " + raw + "' is not a finite number; quote it");
    }

    @Test
    void an_empty_value_is_null_and_kept() {
      assertThat(SkillFrontmatter.parse("---\nname: a\nlicense:\n---\n", F))
          .containsEntry("license", null)
          .hasSize(2);
    }

    @Test
    void an_integer_too_big_for_a_double_is_kept_exact() {
      assertThat(valueOf("1" + "0".repeat(400))).isEqualTo(BigInteger.TEN.pow(400));
    }

    @Test
    void a_big_integer_is_exact() {
      assertThat(valueOf("123456789012345678901234567890"))
          .isEqualTo(new BigInteger("123456789012345678901234567890"));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Null", "NULL", "True", "TRUE", "False", "FALSE", "+3", "0x1F", ".5", "1.", "+1.5"
        })
    void a_scalar_the_core_and_json_schemas_read_differently_fails_saying_to_quote_it(String raw) {
      String skillMd = withKey(raw);
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              F + ": line 4: 'key: " + raw + "' is read differently by YAML hosts; quote it");
    }

    @Test
    void a_key_the_core_and_json_schemas_read_differently_fails_naming_the_key() {
      String skillMd = "---\nname: a\nTrue: x\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(F + ": line 3: key 'True' is read differently by YAML hosts; quote it");
    }
  }

  @Nested
  class Structure {

    @Test
    void keys_keep_author_order() {
      Map<String, Object> frontmatter =
          SkillFrontmatter.parse("---\nname: a\nzeta: 1\ndescription: d\nalpha: 2\n---\n", F);
      assertThat(frontmatter.keySet()).containsExactly("name", "zeta", "description", "alpha");
    }

    @Test
    void lists_and_nested_maps_are_built() {
      Map<String, Object> frontmatter =
          SkillFrontmatter.parse(
              "---\nname: a\nmetadata:\n  team: core\n  tags: [x, 1]\n---\nbody\n", F);
      assertThat(frontmatter)
          .containsEntry("metadata", Map.of("team", "core", "tags", List.of("x", 1L)));
    }

    @Test
    void crlf_delimiters_are_accepted() {
      Map<String, Object> frontmatter =
          SkillFrontmatter.parse("---\r\nname: a\r\ndescription: d\r\n---\r\nbody\r\n", F);
      assertThat(frontmatter).containsEntry("name", "a").containsEntry("description", "d");
    }

    @Test
    void a_closing_line_may_end_in_spaces_or_tabs() {
      Map<String, Object> frontmatter = SkillFrontmatter.parse("---\nname: a\n--- \t\nbody", F);
      assertThat(frontmatter).containsEntry("name", "a");
    }

    @Test
    void a_closing_line_may_end_the_file() {
      Map<String, Object> frontmatter = SkillFrontmatter.parse("---\nname: a\n---", F);
      assertThat(frontmatter).containsEntry("name", "a");
    }

    @Test
    void a_duplicate_key_names_its_line_in_the_file() {
      String skillMd = "---\nname: a\ndescription: d\nname: b\n---\n";
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(F + ": line 4: key 'name' appears twice");
    }
  }

  @Nested
  class Refusals {

    private void assertRefused(String skillMd, String message) {
      assertThatThrownBy(() -> SkillFrontmatter.parse(skillMd, F))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(message);
    }

    @Test
    void a_bom_fails() {
      assertRefused(
          "﻿---\nname: a\n---\n",
          F + " starts with a byte order mark; save it as UTF-8 without one");
    }

    @ParameterizedTest
    @ValueSource(strings = {"name: a\n", "--- \nname: a\n---\n", "", "---"})
    void a_file_without_an_opening_line_fails(String skillMd) {
      assertRefused(
          skillMd, F + " must begin with a '---' line, then YAML frontmatter, then a '---' line");
    }

    @ParameterizedTest
    @ValueSource(strings = {"---\nname: a\n", "---\n", "---\nname: a\n--- x\n"})
    void a_frontmatter_without_a_closing_line_fails(String skillMd) {
      assertRefused(skillMd, F + ": the frontmatter has no closing '---' line");
    }

    @ParameterizedTest
    @ValueSource(strings = {"---\n---\n", "---\n# only a comment\n\n---\n"})
    void an_empty_frontmatter_fails(String skillMd) {
      assertRefused(skillMd, F + ": the frontmatter is empty; add name and description");
    }

    @Test
    void a_syntax_error_names_its_line_and_snakeyamls_problem() {
      assertRefused(
          "---\nname: a\n  bad: b\n---\n", F + ": line 3: mapping values are not allowed here");
    }

    @Test
    void a_character_yaml_forbids_fails() {
      assertRefused("---\nname: \u0001\n---\n", F + ": special characters are not allowed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"---\n- a\n---\n", "---\njust text\n---\n"})
    void a_frontmatter_that_is_not_a_mapping_fails(String skillMd) {
      assertRefused(skillMd, F + ": the frontmatter must be a mapping of keys to values");
    }

    @Test
    void a_number_key_fails() {
      assertRefused("---\nname: a\n1: x\n---\n", F + ": line 3: key 1 is not a string; quote it");
    }

    @Test
    void an_infinite_key_fails_as_not_a_string() {
      assertRefused(
          "---\nname: a\n.inf: x\n---\n", F + ": line 3: key .inf is not a string; quote it");
    }

    @Test
    void a_collection_key_fails_showing_it_as_written() {
      assertRefused(
          "---\nname: a\n[a, b]: x\n---\n", F + ": line 3: key [a, b] is not a string; quote it");
    }

    @Test
    void a_nested_collection_key_fails_showing_it_as_written() {
      assertRefused(
          "---\nname: a\n{a: [b]}: x\n---\n",
          F + ": line 3: key {a: [b]} is not a string; quote it");
    }

    @Test
    void a_merge_key_fails() {
      assertRefused(
          "---\nname: a\n<<: {b: c}\n---\n",
          F + ": line 3: merge keys (<<) are not allowed; write the keys out");
    }

    @Test
    void an_anchor_fails() {
      assertRefused(
          "---\nname: a\nbase: &b x\n---\n",
          F + ": line 3: anchors and aliases are not allowed; write the value out");
    }

    @Test
    void an_anchored_key_fails() {
      assertRefused(
          "---\nname: a\n&k key: v\n---\n",
          F + ": line 3: anchors and aliases are not allowed; write the value out");
    }

    @Test
    void a_tagged_key_fails() {
      assertRefused(
          "---\nname: a\n!!str key: v\n---\n",
          F + ": line 3: the tag '!!str' is not allowed; remove it");
    }

    @Test
    void an_alias_fails() {
      assertRefused(
          "---\nname: a\nother: *b\n---\n",
          F + ": line 3: anchors and aliases are not allowed; write the value out");
    }

    @Test
    void a_standard_tag_fails_as_written() {
      assertRefused(
          "---\nname: a\nkey: !!str 10\n---\n",
          F + ": line 3: the tag '!!str' is not allowed; remove it");
    }

    @Test
    void a_local_tag_fails() {
      assertRefused(
          "---\nname: a\nkey: !custom x\n---\n",
          F + ": line 3: the tag '!custom' is not allowed; remove it");
    }

    @Test
    void a_tagged_root_mapping_fails() {
      assertRefused(
          "---\n!!map\nname: a\n---\n", F + ": line 2: the tag '!!map' is not allowed; remove it");
    }

    @Test
    void a_second_document_fails() {
      assertRefused(
          "---\nname: a\n--- x\n---\n",
          F + ": only one YAML document is allowed in the frontmatter");
    }
  }

  @Nested
  class Independent_reparse {

    private static final String YAML =
        """
        name: demo-skill
        description: "Does: things, quoted"
        version: 3
        negative: -12
        ratio: 0.25
        scaled: 2.5e+2
        enabled: true
        disabled: false
        nothing: null
        empty:
        zero: 0
        minusZero: -0
        big: 123456789012345678901234567890
        minusHalf: -0.5
        zeroPoint: 0.0
        small: 1.5E-2
        negativeScaled: -0.5e+3
        folded: >
          one
          two
        literal: |
          keep
          lines
        tags:
          - alpha
          - 'beta'
          - 7
        metadata:
          owner: core
          nested:
            depth: 2
            flags: [true, false, null]
        """;

    @Test
    void parse_agrees_with_jacksons_yaml_module() {
      JsonMapper json = JsonMapper.builder().build();
      JsonNode expected = json.readTree(json.writeValueAsString(new YAMLMapper().readTree(YAML)));
      JsonNode actual =
          json.readTree(
              json.writeValueAsString(SkillFrontmatter.parse("---\n" + YAML + "---\n", F)));
      assertThat(actual).isEqualTo(expected);
    }
  }
}
