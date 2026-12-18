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

package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewExceptionTranslator;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ToolError;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolErrorTypesTest {

  @Nested
  class ToolErrors {

    @Test
    void of_message_has_no_code_or_details() {
      ToolError error = ToolError.of("bad");

      assertThat(error.message()).isEqualTo("bad");
      assertThat(error.code()).isNull();
      assertThat(error.details()).isNull();
    }

    @Test
    void with_code_takes_the_code_then_the_message() {
      ToolError error = ToolError.withCode("E1", "bad");

      assertThat(error.code()).isEqualTo("E1");
      assertThat(error.message()).isEqualTo("bad");
      assertThat(error.details()).isNull();
    }

    @Test
    void with_code_and_details_keeps_all_three() {
      Map<String, Object> details = Map.of("id", 7);

      ToolError error = ToolError.withCode("E1", "bad", details);

      assertThat(error.code()).isEqualTo("E1");
      assertThat(error.message()).isEqualTo("bad");
      assertThat(error.details()).isSameAs(details);
    }

    @Test
    void the_canonical_constructor_puts_the_message_first() {
      ToolError error = new ToolError("bad", "E1", null);

      assertThat(error).isEqualTo(ToolError.withCode("E1", "bad"));
    }

    @Test
    void a_null_message_is_rejected() {
      String none = null;

      assertThatThrownBy(() -> ToolError.of(none)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void a_blank_message_is_rejected() {
      assertThatThrownBy(() -> ToolError.of("  ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_blank_message_with_a_code_is_rejected() {
      assertThatThrownBy(() -> ToolError.withCode("E1", " "))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class ToolExceptions {

    @Test
    void message_only_has_no_code_or_details() {
      var e = new ClewToolException("visible");

      assertThat(e).hasMessage("visible");
      assertThat(e.code()).isNull();
      assertThat(e.details()).isNull();
      assertThat(e.toolError()).isEqualTo(ToolError.of("visible"));
    }

    @Test
    void message_and_cause_keeps_the_cause() {
      var cause = new IllegalStateException("inner");

      var e = new ClewToolException("visible", cause);

      assertThat(e).hasCause(cause);
      assertThat(e.toolError()).isEqualTo(ToolError.of("visible"));
    }

    @Test
    void message_and_a_null_cause_compiles_and_has_no_cause() {
      var e = new ClewToolException("visible", null);

      assertThat(e).hasNoCause();
    }

    @Test
    void with_code_carries_the_code() {
      var e = ClewToolException.withCode("E1", "visible");

      assertThat(e).hasMessage("visible");
      assertThat(e.code()).isEqualTo("E1");
      assertThat(e.toolError()).isEqualTo(ToolError.withCode("E1", "visible"));
    }

    @Test
    void with_code_and_details_carries_all_three() {
      var e = ClewToolException.withCode("E1", "visible", Map.of("id", 7));

      assertThat(e.details()).isEqualTo(Map.of("id", 7));
      assertThat(e.toolError()).isEqualTo(ToolError.withCode("E1", "visible", Map.of("id", 7)));
    }

    @Test
    void a_tool_error_and_cause_carry_all_four() {
      var cause = new IllegalStateException("inner");
      var error = ToolError.withCode("E1", "visible", Map.of("id", 7));

      var e = new ClewToolException(error, cause);

      assertThat(e).hasMessage("visible").hasCause(cause);
      assertThat(e.code()).isEqualTo("E1");
      assertThat(e.details()).isEqualTo(Map.of("id", 7));
      assertThat(e.toolError()).isEqualTo(error);
    }

    @Test
    void a_tool_error_alone_has_no_cause() {
      var e = new ClewToolException(ToolError.withCode("E1", "visible"));

      assertThat(e).hasNoCause();
      assertThat(e.code()).isEqualTo("E1");
    }

    @Test
    void a_blank_message_is_rejected_at_construction() {
      assertThatThrownBy(() -> new ClewToolException(" "))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_null_message_is_rejected_at_construction() {
      String none = null;

      assertThatThrownBy(() -> ClewToolException.withCode("E1", none))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void a_null_tool_error_is_rejected_at_construction() {
      ToolError none = null;

      assertThatThrownBy(() -> new ClewToolException(none))
          .isInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Translators {

    @Test
    void of_reports_its_type_and_applies_its_function() {
      var translator =
          ClewExceptionTranslator.of(
              IllegalStateException.class, e -> ToolError.of(e.getMessage()));

      assertThat(translator.exceptionType()).isEqualTo(IllegalStateException.class);
      assertThat(translator.translate(new IllegalStateException("x"))).isEqualTo(ToolError.of("x"));
    }

    @Test
    void of_rejects_a_null_type() {
      assertThatThrownBy(() -> ClewExceptionTranslator.of(null, e -> ToolError.of("x")))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void of_rejects_a_null_function() {
      assertThatThrownBy(() -> ClewExceptionTranslator.of(RuntimeException.class, null))
          .isInstanceOf(NullPointerException.class);
    }
  }
}
