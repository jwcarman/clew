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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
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
    void with_code_returns_a_copy_with_the_code() {
      ToolError plain = ToolError.of("bad");

      ToolError coded = plain.withCode("E1");

      assertThat(coded.message()).isEqualTo("bad");
      assertThat(coded.code()).isEqualTo("E1");
      assertThat(coded.details()).isNull();
      assertThat(plain.code()).isNull();
    }

    @Test
    void with_details_returns_a_copy_with_the_details() {
      Map<String, Object> details = Map.of("id", 7);
      ToolError plain = ToolError.of("bad");

      ToolError detailed = plain.withDetails(details);

      assertThat(detailed.message()).isEqualTo("bad");
      assertThat(detailed.code()).isNull();
      assertThat(detailed.details()).isSameAs(details);
      assertThat(plain.details()).isNull();
    }

    @Test
    void withers_keep_every_other_field() {
      Map<String, Object> details = Map.of("id", 7);

      ToolError error = ToolError.of("bad").withDetails(details).withCode("E1");

      assertThat(error).isEqualTo(new ToolError("bad", "E1", details));
      assertThat(ToolError.of("bad").withCode("E1").withDetails(details)).isEqualTo(error);
    }

    @Test
    void the_canonical_constructor_puts_the_message_first() {
      ToolError error = new ToolError("bad", "E1", null);

      assertThat(error).isEqualTo(ToolError.of("bad").withCode("E1"));
    }

    @Test
    void of_is_the_only_static_factory() {
      List<String> statics =
          Arrays.stream(ToolError.class.getMethods())
              .filter(method -> Modifier.isStatic(method.getModifiers()))
              .map(Method::toString)
              .toList();

      assertThat(statics)
          .containsExactly(
              "public static org.jwcarman.clew.api.ToolError"
                  + " org.jwcarman.clew.api.ToolError.of(java.lang.String)");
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
    void a_tool_error_with_a_code_carries_the_code() {
      var error = ToolError.of("visible").withCode("E1");

      var e = new ClewToolException(error);

      assertThat(e).hasMessage("visible").hasNoCause();
      assertThat(e.code()).isEqualTo("E1");
      assertThat(e.details()).isNull();
      assertThat(e.toolError()).isEqualTo(error);
    }

    @Test
    void a_tool_error_and_cause_carry_all_four() {
      var cause = new IllegalStateException("inner");
      var error = ToolError.of("visible").withCode("E1").withDetails(Map.of("id", 7));

      var e = new ClewToolException(error, cause);

      assertThat(e).hasMessage("visible").hasCause(cause);
      assertThat(e.code()).isEqualTo("E1");
      assertThat(e.details()).isEqualTo(Map.of("id", 7));
      assertThat(e.toolError()).isEqualTo(error);
    }

    @Test
    void the_four_constructors_are_the_only_way_to_create_one() {
      List<String> constructors =
          Arrays.stream(ClewToolException.class.getConstructors())
              .map(constructor -> Arrays.toString(constructor.getParameterTypes()))
              .toList();
      List<Method> statics =
          Arrays.stream(ClewToolException.class.getDeclaredMethods())
              .filter(method -> Modifier.isStatic(method.getModifiers()))
              .filter(method -> Modifier.isPublic(method.getModifiers()))
              .toList();

      assertThat(constructors)
          .containsExactlyInAnyOrder(
              "[class java.lang.String]",
              "[class java.lang.String, class java.lang.Throwable]",
              "[class org.jwcarman.clew.api.ToolError]",
              "[class org.jwcarman.clew.api.ToolError, class java.lang.Throwable]");
      assertThat(statics).isEmpty();
    }

    @Test
    void a_blank_message_is_rejected_at_construction() {
      assertThatThrownBy(() -> new ClewToolException(" "))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_null_message_is_rejected_at_construction() {
      String none = null;

      assertThatThrownBy(() -> new ClewToolException(none))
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
