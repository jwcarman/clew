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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolErrorTest {

  private static final String MESSAGE = "No such order";
  private static final String CODE = "ORDER_NOT_FOUND";

  @Nested
  class Creation {

    @Test
    void of_has_only_a_message() {
      ToolError error = ToolError.of(MESSAGE);

      assertThat(error.message()).isEqualTo(MESSAGE);
      assertThat(error.code()).isNull();
      assertThat(error.details()).isNull();
    }

    @Test
    void with_methods_return_copies_keeping_other_fields() {
      ToolError base = ToolError.of(MESSAGE);

      ToolError full = base.withCode(CODE).withDetails(Map.of("order", 7));

      assertThat(full).isEqualTo(new ToolError(MESSAGE, CODE, Map.of("order", 7)));
      assertThat(base).isEqualTo(new ToolError(MESSAGE, null, null));
    }

    @Test
    void equal_components_make_equal_errors() {
      assertThat(ToolError.of(MESSAGE).withCode(CODE))
          .isEqualTo(ToolError.of(MESSAGE).withCode(CODE))
          .hasSameHashCodeAs(ToolError.of(MESSAGE).withCode(CODE))
          .isNotEqualTo(ToolError.of(MESSAGE));
    }
  }

  @Nested
  class Validation {

    @Test
    void null_message_is_rejected() {
      assertThatNullPointerException().isThrownBy(() -> ToolError.of(null)).withMessage("message");
    }

    @Test
    void blank_message_is_rejected() {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> ToolError.of(" \t"))
          .withMessage("message must not be blank");
    }
  }
}
