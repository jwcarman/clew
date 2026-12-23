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
package org.jwcarman.clew.api.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewExceptionTranslatorTest {

  @Nested
  class Of {

    @Test
    void reports_the_declared_exception_type() {
      ClewExceptionTranslator<IllegalStateException> translator =
          ClewExceptionTranslator.of(IllegalStateException.class, e -> ToolError.of("x"));

      assertThat(translator.exceptionType()).isEqualTo(IllegalStateException.class);
    }

    @Test
    void translate_applies_the_function() {
      ClewExceptionTranslator<IllegalStateException> translator =
          ClewExceptionTranslator.of(
              IllegalStateException.class, e -> ToolError.of("Failed: " + e.getMessage()));

      TranslatedError result = translator.translate(new IllegalStateException("boom"));

      assertThat(result).isEqualTo(ToolError.of("Failed: boom"));
    }

    @Test
    void null_type_is_rejected() {
      assertThatNullPointerException()
          .isThrownBy(() -> ClewExceptionTranslator.of(null, e -> ToolError.of("x")))
          .withMessage("type");
    }

    @Test
    void null_function_is_rejected() {
      assertThatNullPointerException()
          .isThrownBy(() -> ClewExceptionTranslator.of(RuntimeException.class, null))
          .withMessage("fn");
    }
  }
}
