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
package org.jwcarman.clew.engine.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.keyword.UnknownKeywordFactory;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SchemaValidatorTest {

  private final JsonMapper json = JsonMapper.builder().build();

  private JsonNode tree(String text) {
    return json.readTree(text);
  }

  private SchemaValidator compile(String schema) {
    return SchemaValidator.compile(tree(schema));
  }

  @Nested
  class Compiling {

    @Test
    void a_pattern_the_jdk_cannot_compile_is_rejected_naming_it() {
      assertThatThrownBy(() -> compile("{\"type\": \"string\", \"pattern\": \"[a-\"}"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("[a-");
    }

    @Test
    void a_reference_to_a_missing_definition_is_rejected() {
      assertThatThrownBy(() -> compile("{\"$ref\": \"#/$defs/nowhere\"}"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("the validator rejects the schema");
    }

    @Test
    void a_file_reference_is_rejected() {
      assertThatThrownBy(() -> compile("{\"$ref\": \"file:///etc/passwd\"}"))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void an_unknown_keyword_is_an_annotation_without_a_warning() {
      Logger unknown = (Logger) LoggerFactory.getLogger(UnknownKeywordFactory.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      unknown.addAppender(logs);
      try {
        SchemaValidator validator =
            compile("{\"type\": \"string\", \"x-mcp-header\": \"Region\", \"x-other\": 1}");

        assertThat(validator.validate(tree("\"east\""))).isEmpty();
      } finally {
        unknown.detachAppender(logs);
      }
      assertThat(logs.list).isEmpty();
    }

    @Test
    void local_definitions_resolve() {
      SchemaValidator validator =
          compile(
              "{\"$defs\": {\"n\": {\"type\": \"integer\"}},"
                  + " \"properties\": {\"a\": {\"$ref\": \"#/$defs/n\"}}}");

      assertThat(validator.validate(tree("{\"a\": 1}"))).isEmpty();
      assertThat(validator.validate(tree("{\"a\": \"x\"}")))
          .containsExactly(new SchemaViolation("/a", "string found, integer expected"));
    }
  }

  @Nested
  class Violations {

    @Test
    void a_valid_value_has_none() {
      assertThat(compile("{\"type\": \"string\"}").validate(tree("\"ok\""))).isEmpty();
    }

    @Test
    void a_root_violation_has_the_empty_pointer() {
      assertThat(compile("{\"type\": \"string\"}").validate(tree("1")))
          .containsExactly(new SchemaViolation("", "integer found, string expected"));
    }

    @Test
    void a_missing_property_is_named_in_the_pointer_escaped() {
      List<SchemaViolation> violations =
          compile("{\"type\": \"object\", \"required\": [\"a/b~c\"]}").validate(tree("{}"));

      assertThat(violations)
          .singleElement()
          .extracting(SchemaViolation::pointer)
          .isEqualTo("/a~1b~0c");
    }

    @Test
    void an_unexpected_property_is_named_in_the_pointer() {
      List<SchemaViolation> violations =
          compile("{\"type\": \"object\", \"additionalProperties\": false}")
              .validate(tree("{\"extra\": 1}"));

      assertThat(violations)
          .singleElement()
          .extracting(SchemaViolation::pointer)
          .isEqualTo("/extra");
    }

    @Test
    void formats_are_asserted() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"format\": \"email\"}");

      assertThat(validator.validate(tree("\"a@example.com\""))).isEmpty();
      assertThat(validator.validate(tree("\"not an email\""))).hasSize(1);
    }

    @Test
    void messages_are_english_whatever_the_default_locale() {
      Locale original = Locale.getDefault();
      Locale.setDefault(Locale.GERMAN);
      try {
        assertThat(compile("{\"type\": \"string\"}").validate(tree("1")))
            .extracting(SchemaViolation::message)
            .containsExactly("integer found, string expected");
      } finally {
        Locale.setDefault(original);
      }
    }

    @Test
    void the_const_alternatives_of_a_failed_one_of_are_left_out() {
      SchemaValidator validator =
          compile(
              "{\"type\": \"object\", \"properties\": {\"city\": {\"type\": \"string\", \"oneOf\": ["
                  + "{\"const\": \"cle\", \"title\": \"Cleveland\"},"
                  + "{\"const\": \"cin\", \"title\": \"Cincinnati\"}]}}}");

      List<SchemaViolation> violations = validator.validate(tree("{\"city\": \"Cleveland\"}"));

      assertThat(violations)
          .singleElement()
          .satisfies(violation -> {
            assertThat(violation.pointer()).isEqualTo("/city");
            assertThat(violation.message()).contains("one and only one schema");
          });
    }

    @Test
    void other_errors_under_an_alternative_are_kept() {
      SchemaValidator validator =
          compile("{\"anyOf\": [{\"type\": \"integer\"}, {\"type\": \"boolean\"}]}");

      assertThat(validator.validate(tree("\"x\""))).hasSizeGreaterThan(1);
    }

    @Test
    void non_finite_numbers_are_rejected() {
      JsonNode huge = tree("1e400");
      String applicators =
          "{\"allOf\": [{\"anyOf\": [{\"$ref\": \"#/$defs/n\"}]}],"
              + " \"$defs\": {\"n\": {\"type\": \"number\"}}}";

      for (String schema :
          List.of(
              "{\"type\": \"number\"}",
              "{\"type\": [\"number\", \"null\"]}",
              "{}",
              applicators,
              "{\"if\": {\"type\": \"number\"}, \"then\": true, \"else\": false}")) {
        assertThat(compile(schema).validate(huge))
            .as(schema)
            .contains(new SchemaViolation("", SchemaValidator.OUT_OF_RANGE));
      }
      assertThat(compile("{}").validate(tree("{\"a\": [1, -1e400], \"b~/\": 1e999}")))
          .containsExactlyInAnyOrder(
              new SchemaViolation("/a/1", SchemaValidator.OUT_OF_RANGE),
              new SchemaViolation("/b~0~1", SchemaValidator.OUT_OF_RANGE));
      assertThat(compile("{\"type\": \"string\"}").validate(huge))
          .containsExactly(new SchemaViolation("", SchemaValidator.OUT_OF_RANGE));
      assertThat(compile("{\"type\": \"number\"}").validate(tree("1e300"))).isEmpty();
    }

    @Test
    void a_const_outside_any_alternative_is_kept() {
      assertThat(compile("{\"const\": 1}").validate(tree("2"))).hasSize(1);
    }
  }

  @Nested
  class Patterns {

    @Test
    void a_pattern_is_found_anywhere_in_the_value() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"pattern\": \"b+\"}");

      assertThat(validator.validate(tree("\"abbc\""))).isEmpty();
      assertThat(validator.validate(tree("\"ac\"")))
          .extracting(SchemaViolation::message)
          .containsExactly("does not match the regex pattern b+");
    }

    @Test
    void a_call_that_runs_out_of_budget_has_one_violation_saying_so() {
      SchemaValidator validator =
          SchemaValidator.compile(
              tree(
                  "{\"type\": \"object\", \"properties\": {\"a\": {\"pattern\": \"^x\"},"
                      + " \"b\": {\"pattern\": \"z$\"}, \"c\": {\"type\": \"integer\"}}}"),
              5);

      List<SchemaViolation> violations =
          validator.validate(
              tree("{\"a\": \"y\", \"b\": \"" + "q".repeat(50) + "\", \"c\": \"no\"}"));

      assertThat(violations)
          .containsExactly(
              new SchemaViolation("/a", SchemaValidator.TOO_COSTLY),
              new SchemaViolation("/c", "string found, integer expected"));
      // The budget is per validation: the next one starts afresh.
      assertThat(validator.validate(tree("{\"a\": \"x\"}"))).isEmpty();
    }

    @Test
    void an_array_of_hostile_strings_shares_one_budget() {
      SchemaValidator validator =
          compile(
              "{\"type\": \"array\", \"items\": {\"type\": \"string\", \"pattern\": \"^(.*a){12}$\"}}");
      ArrayNode hostile = json.createArrayNode();
      for (int i = 0; i < 200; i++) {
        hostile.add("a".repeat(28) + "!");
      }

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(hostile);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(2));
      assertThat(violations).containsExactly(new SchemaViolation("/0", SchemaValidator.TOO_COSTLY));
    }

    @Test
    void exhausted_budget_under_not_or_pattern_properties_is_a_violation() {
      String hostile = "\"" + "a".repeat(4 << 10) + "!\"";
      SchemaValidator negated =
          SchemaValidator.compile(tree("{\"not\": {\"pattern\": \"(a+)+$\"}}"), 10_000);
      SchemaValidator keyed =
          SchemaValidator.compile(
              tree(
                  "{\"type\": \"object\", \"patternProperties\": {\"(a+)+$\": {\"type\": \"integer\"}}}"),
              10_000);
      SchemaValidator conditional =
          SchemaValidator.compile(
              tree("{\"if\": {\"pattern\": \"(a+)+$\"}, \"then\": false}"), 10_000);

      assertThat(negated.validate(tree(hostile)))
          .containsExactly(new SchemaViolation("", SchemaValidator.TOO_COSTLY));
      assertThat(keyed.validate(tree("{" + hostile + ": \"not an integer\"}")))
          .contains(new SchemaViolation("", SchemaValidator.TOO_COSTLY));
      assertThat(conditional.validate(tree(hostile)))
          .contains(new SchemaViolation("", SchemaValidator.TOO_COSTLY));
      // Without exhaustion the same schemas judge normally.
      assertThat(negated.validate(tree("\"b\""))).isEmpty();
    }

    @Test
    void a_regex_stack_overflow_is_a_violation_not_a_crash() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"pattern\": \"^(a|b)*$\"}");

      List<SchemaViolation> violations =
          validator.validate(json.getNodeFactory().stringNode("ab".repeat(50_000)));

      assertThat(violations).containsExactly(new SchemaViolation("", SchemaValidator.TOO_COSTLY));
      assertThat(validator.validate(tree("\"abab\""))).isEmpty();
    }

    @Test
    void an_invalid_client_regex_is_a_violation_and_leaves_no_state() {
      BudgetedPatterns patterns = new BudgetedPatterns();
      patterns.compiled();
      SchemaValidator validator = compile("{\"type\": \"string\", \"format\": \"regex\"}");

      assertThat(validator.validate(tree("\"(\"")))
          .singleElement()
          .extracting(SchemaViolation::message)
          .asString()
          .contains("regex");
      assertThat(validator.validate(tree("\"" + "(".repeat(100_000) + "\""))).hasSize(1);
      assertThat(validator.validate(tree("\"^[a-z]+$\""))).isEmpty();
      assertThatThrownBy(() -> patterns.getRegularExpression("("))
          .isInstanceOf(PatternSyntaxException.class);
      assertThat(patterns.invalid()).isEmpty();
    }

    @Test
    void a_hostile_pattern_cannot_hang_validation() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"pattern\": \"(a+)+$\"}");
      JsonNode hostile = json.getNodeFactory().stringNode("a".repeat(4 << 20) + "!");

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(hostile);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(2));
      assertThat(violations).containsExactly(new SchemaViolation("", SchemaValidator.TOO_COSTLY));
    }

    @Test
    void a_nested_validate_keeps_the_outer_budget() {
      SchemaValidator hostile =
          SchemaValidator.compile(tree("{\"type\": \"string\", \"pattern\": \"^x\"}"), 0);
      Pattern letter = Pattern.compile("a");

      BudgetedPatterns.Budget none = BudgetedPatterns.begin(100);
      try {
        assertThat(hostile.validate(tree("\"yyyy\"")))
            .containsExactly(new SchemaViolation("", SchemaValidator.TOO_COSTLY));

        // The inner call ran out; the outer one still has its budget and is not exhausted.
        assertThat(BudgetedPatterns.matches(letter, "a")).isTrue();
      } finally {
        assertThat(BudgetedPatterns.end(none)).isFalse();
      }
      // Back to no validation at all.
      assertThat(BudgetedPatterns.matches(letter, "a")).isFalse();
    }

    @Test
    void a_match_outside_a_validation_fails_closed() {
      assertThat(BudgetedPatterns.matches(Pattern.compile("a"), "a")).isFalse();
    }

    @Test
    void a_long_benign_value_fits_the_budget() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"pattern\": \"^[a-z]+$\"}");

      assertThat(validator.validate(json.getNodeFactory().stringNode("a".repeat(1 << 20))))
          .isEmpty();
    }
  }

  @Nested
  class Bounds {

    @Test
    void a_huge_failing_array_stops_early_and_says_so() {
      SchemaValidator validator =
          compile(
              "{\"type\": \"object\", \"properties\": {\"x\": {\"type\": \"array\","
                  + " \"items\": {\"type\": \"string\"}}}}");
      // 2,000,000 wrong-typed items: about 4 MB of JSON, under the 4 MiB request cap.
      StringBuilder text = new StringBuilder("{\"x\":[1");
      text.append(",1".repeat(1_999_999)).append("]}");
      JsonNode huge = tree(text.toString());

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(huge);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(10));
      assertThat(violations)
          .hasSize(SchemaValidator.MAX_ERRORS + 1)
          .startsWith(
              new SchemaViolation("", SchemaValidator.TOO_MANY),
              new SchemaViolation("/x/0", "integer found, string expected"));
      assertThat(SchemaValidator.describe(violations))
          .startsWith("(root): " + SchemaValidator.TOO_MANY)
          .endsWith(
              "…and " + (SchemaValidator.MAX_ERRORS + 1 - SchemaValidator.MAX_LINES) + " more");
    }

    @Test
    void a_branch_that_fails_past_the_bound_stops_the_call() {
      SchemaValidator validator =
          compile(
              "{\"anyOf\": [{\"type\": \"array\", \"items\": {\"type\": \"string\"}},"
                  + " {\"type\": \"null\"}]}");
      ArrayNode huge = json.createArrayNode();
      for (int i = 0; i < 200_000; i++) {
        huge.add(1);
      }

      assertThat(validator.validate(huge))
          .containsExactly(new SchemaViolation("", SchemaValidator.TOO_MANY));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "{\"type\": \"array\", \"items\": {\"anyOf\": [{\"type\": \"string\"}, {\"type\": \"integer\"}]}}",
          "{\"type\": \"array\", \"items\": {\"oneOf\": [{\"type\": \"string\"}, {\"type\": \"integer\"}]}}",
          "{\"type\": \"array\", \"items\": {\"not\": {\"type\": \"string\"}}}",
          "{\"type\": \"array\", \"items\": {\"if\": {\"type\": \"string\"}, \"then\": true}}",
          "{\"anyOf\": [{\"type\": \"null\"}, {\"type\": \"array\", \"items\": {\"type\": \"integer\"}}]}"
        })
    void a_large_valid_value_whose_branches_fail_is_still_valid(String schema) {
      ArrayNode many = json.createArrayNode();
      for (int i = 0; i < 3 * SchemaValidator.MAX_ERRORS; i++) {
        many.add(i);
      }

      assertThat(compile(schema).validate(many)).isEmpty();
    }

    @Test
    void branches_that_fail_over_and_over_stop_the_call_in_bounded_time() {
      // 40 alternatives that fail for every item before the last one matches: 39 discarded
      // errors per item, 1.56M in all, past the total bound although the value is valid.
      StringBuilder alternatives = new StringBuilder();
      for (int i = 0; i < 39; i++) {
        alternatives.append("{\"const\": ").append(-1 - i).append("}, ");
      }
      SchemaValidator validator =
          compile(
              "{\"type\": \"array\", \"items\": {\"anyOf\": ["
                  + alternatives
                  + "{\"type\": \"integer\"}]}}");
      ArrayNode many = json.createArrayNode();
      for (int i = 0; i < 40_000; i++) {
        many.add(i);
      }

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(many);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(10));
      assertThat(violations).containsExactly(new SchemaViolation("", SchemaValidator.TOO_MANY));
    }

    @Test
    void failed_alternatives_appended_to_the_call_list_are_bounded() {
      // Each item fails both branches of a oneOf, which appends their errors to the call's list
      // without addError; the list is still held to the bound.
      SchemaValidator validator =
          compile(
              "{\"type\": \"array\", \"items\": {\"oneOf\": [{\"type\": \"string\"},"
                  + " {\"type\": \"boolean\"}]}}");
      ArrayNode many = json.createArrayNode();
      for (int i = 0; i < 2_000_000; i++) {
        many.add(i);
      }

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(many);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(10));
      assertThat(violations)
          .hasSizeLessThanOrEqualTo(SchemaValidator.MAX_ERRORS + 1)
          .startsWith(new SchemaViolation("", SchemaValidator.TOO_MANY));
    }

    @Test
    void leaving_out_alternative_noise_stays_fast_with_many_alternatives() {
      // 2,400 properties, each a failed oneOf of three consts: 9,600 errors under 2,400
      // distinct alternatives.
      StringBuilder properties = new StringBuilder();
      ObjectNode value = json.createObjectNode();
      for (int i = 0; i < 2_400; i++) {
        if (i > 0) {
          properties.append(", ");
        }
        properties
            .append("\"p")
            .append(i)
            .append(
                "\": {\"oneOf\": [{\"const\": \"a\"}, {\"const\": \"b\"}, {\"const\": \"c\"}]}");
        value.put("p" + i, "z");
      }
      SchemaValidator validator = compile("{\"properties\": {" + properties + "}}");

      long start = System.nanoTime();
      List<SchemaViolation> violations = validator.validate(value);
      Duration took = Duration.ofNanos(System.nanoTime() - start);

      assertThat(took).isLessThan(Duration.ofSeconds(5));
      assertThat(violations)
          .hasSize(2_400)
          .extracting(SchemaViolation::message)
          .allMatch(message -> !message.contains("constant"));
    }

    @Test
    void just_under_the_bound_everything_is_listed() {
      SchemaValidator validator =
          compile("{\"type\": \"array\", \"items\": {\"type\": \"string\"}}");
      ArrayNode many = json.createArrayNode();
      for (int i = 0; i < SchemaValidator.MAX_ERRORS; i++) {
        many.add(1);
      }

      assertThat(validator.validate(many))
          .hasSize(SchemaValidator.MAX_ERRORS)
          .doesNotContain(new SchemaViolation("", SchemaValidator.TOO_MANY));
    }

    @Test
    void out_of_range_numbers_are_listed_up_to_the_bound() {
      ArrayNode huge = json.createArrayNode();
      JsonNode infinite = tree("1e400");
      for (int i = 0; i < SchemaValidator.MAX_ERRORS + 5; i++) {
        huge.add(infinite);
      }

      assertThat(compile("{}").validate(huge))
          .hasSize(SchemaValidator.MAX_ERRORS + 1)
          .startsWith(
              new SchemaViolation("", SchemaValidator.TOO_MANY),
              new SchemaViolation("/0", SchemaValidator.OUT_OF_RANGE));
    }

    @Test
    void a_format_check_that_overflows_the_stack_is_one_violation() {
      SchemaValidator hostname = compile("{\"type\": \"string\", \"format\": \"hostname\"}");
      SchemaValidator template = compile("{\"type\": \"string\", \"format\": \"uri-template\"}");

      assertThat(hostname.validate(json.getNodeFactory().stringNode("a.".repeat(50_000) + "@x")))
          .containsExactly(new SchemaViolation("", SchemaValidator.TOO_LARGE));
      assertThat(template.validate(json.getNodeFactory().stringNode("{a}".repeat(50_000))))
          .containsExactly(new SchemaViolation("", SchemaValidator.TOO_LARGE));
      // The validators are still usable afterwards.
      assertThat(hostname.validate(tree("\"example.com\""))).isEmpty();
      assertThat(template.validate(tree("\"/users/{id}\""))).isEmpty();
    }

    @Test
    void a_client_regex_over_the_cap_is_refused_without_compiling() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"format\": \"regex\"}");
      String atCap = "a".repeat(BudgetedPatterns.MAX_CLIENT_REGEX);

      assertThat(validator.validate(json.getNodeFactory().stringNode(atCap))).isEmpty();
      assertThat(validator.validate(json.getNodeFactory().stringNode(atCap + "a")))
          .singleElement()
          .extracting(SchemaViolation::message)
          .asString()
          .contains("regex");
      long start = System.nanoTime();
      assertThat(validator.validate(json.getNodeFactory().stringNode("P1Y".repeat(400_000))))
          .hasSize(1);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }
  }

  @Nested
  class Describing {

    @Test
    void each_violation_is_a_line_and_the_root_is_named() {
      String text =
          SchemaValidator.describe(
              List.of(new SchemaViolation("", "bad"), new SchemaViolation("/a", "worse")));

      assertThat(text).isEqualTo("(root): bad\n/a: worse");
    }

    @Test
    void at_most_the_limit_is_listed_then_a_count() {
      List<SchemaViolation> many =
          IntStream.range(0, SchemaValidator.MAX_LINES + 3)
              .mapToObj(i -> new SchemaViolation("/" + i, "bad"))
              .toList();

      List<String> lines = SchemaValidator.describe(many).lines().toList();

      assertThat(lines).hasSize(SchemaValidator.MAX_LINES + 1).endsWith("…and 3 more");
    }

    @Test
    void exactly_the_limit_has_no_count() {
      List<SchemaViolation> many =
          IntStream.range(0, SchemaValidator.MAX_LINES)
              .mapToObj(i -> new SchemaViolation("/" + i, "bad"))
              .toList();

      assertThat(SchemaValidator.describe(many).lines()).hasSize(SchemaValidator.MAX_LINES);
    }

    @Test
    void a_line_is_made_log_safe_and_cut() {
      String text =
          SchemaValidator.describe(List.of(new SchemaViolation("/x\r\ny", "z".repeat(500))));

      assertThat(text)
          .doesNotContain("\r")
          .doesNotContain("\n")
          .startsWith("/xy: zzz")
          .hasSize(SchemaValidator.MAX_LINE_LENGTH + 3);
    }
  }
}
