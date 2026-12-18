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
package org.jwcarman.clew.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewToolExceptionTest {

  private static final String MESSAGE = "Not found";
  private static final String CODE = "NOT_FOUND";

  @Nested
  class MessageConstructors {

    @Test
    void message_only_has_no_code_details_or_cause() {
      ClewToolException exception = new ClewToolException(MESSAGE);

      assertThat(exception).hasMessage(MESSAGE).hasNoCause();
      assertThat(exception.code()).isNull();
      assertThat(exception.details()).isNull();
    }

    @Test
    void message_and_cause_keep_the_cause() {
      IllegalStateException cause = new IllegalStateException("boom");

      ClewToolException exception = new ClewToolException(MESSAGE, cause);

      assertThat(exception).hasMessage(MESSAGE).hasCause(cause);
      assertThat(exception.code()).isNull();
    }
  }

  @Nested
  class ErrorConstructors {

    private final ToolError error =
        ToolError.of(MESSAGE).withCode(CODE).withDetails(Map.of("k", 1));

    @Test
    void error_supplies_message_code_and_details() {
      ClewToolException exception = new ClewToolException(error);

      assertThat(exception).hasMessage(MESSAGE).hasNoCause();
      assertThat(exception.code()).isEqualTo(CODE);
      assertThat(exception.details()).isEqualTo(Map.of("k", 1));
    }

    @Test
    void error_and_cause_keep_the_cause() {
      IllegalStateException cause = new IllegalStateException("boom");

      ClewToolException exception = new ClewToolException(error, cause);

      assertThat(exception).hasCause(cause);
      assertThat(exception.code()).isEqualTo(CODE);
    }

    @Test
    void to_tool_error_round_trips_the_error() {
      assertThat(new ClewToolException(error).toolError()).isEqualTo(error);
    }

    @Test
    void null_error_is_rejected() {
      assertThatNullPointerException()
          .isThrownBy(() -> new ClewToolException((ToolError) null))
          .withMessage("error");
    }
  }
}
