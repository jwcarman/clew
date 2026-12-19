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
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
    void a_number_too_large_for_a_double_is_still_a_number() {
      JsonNode huge = tree("1e400");

      assertThat(compile("{\"type\": \"number\"}").validate(huge)).isEmpty();
      assertThat(compile("{\"type\": [\"number\", \"null\"]}").validate(huge)).isEmpty();
      assertThat(compile("{\"type\": \"string\"}").validate(huge)).hasSize(1);
      assertThat(compile("{\"type\": [\"string\", \"null\"]}").validate(huge)).hasSize(1);
      assertThat(compile("{\"type\": \"integer\"}").validate(huge)).hasSize(1);
      assertThat(compile("{\"type\": \"number\", \"maximum\": 5}").validate(huge)).hasSize(1);
      assertThat(
              compile("{\"$defs\": {\"n\": {\"type\": \"number\"}}, \"$ref\": \"#/$defs/n\"}")
                  .validate(huge))
          .isEmpty();
      assertThat(
              compile(
                      "{\"$defs\": {\"n\": {\"type\": \"number\", \"minimum\": 0}},"
                          + " \"$ref\": \"#/$defs/n\"}")
                  .validate(huge))
          .hasSize(1);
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
    void a_match_that_runs_out_of_budget_is_a_violation_saying_so() {
      SchemaValidator validator =
          SchemaValidator.compile(
              tree(
                  "{\"type\": \"object\", \"properties\": {\"a\": {\"pattern\": \"^x\"},"
                      + " \"b\": {\"pattern\": \"z$\"}}}"),
              5);

      List<SchemaViolation> violations =
          validator.validate(tree("{\"a\": \"y\", \"b\": \"" + "q".repeat(50) + "\"}"));

      assertThat(violations)
          .containsExactlyInAnyOrder(
              new SchemaViolation("/a", "does not match the regex pattern ^x"),
              new SchemaViolation("/b", SchemaValidator.TOO_COSTLY));
      // The budget is per validation: the next one starts clean.
      assertThat(validator.validate(tree("{\"a\": \"x\"}"))).isEmpty();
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
    void a_long_benign_value_fits_the_budget() {
      SchemaValidator validator = compile("{\"type\": \"string\", \"pattern\": \"^[a-z]+$\"}");

      assertThat(validator.validate(json.getNodeFactory().stringNode("a".repeat(1 << 20))))
          .isEmpty();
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
