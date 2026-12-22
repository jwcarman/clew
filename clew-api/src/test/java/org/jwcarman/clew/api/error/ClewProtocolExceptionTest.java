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
class ClewProtocolExceptionTest {

  private static final ProtocolError ERROR = ProtocolError.invalidParams("Unknown city");

  @Nested
  class WithoutCause {

    @Test
    void exposes_the_error_and_uses_its_message() {
      ClewProtocolException exception = new ClewProtocolException(ERROR);

      assertThat(exception.protocolError()).isSameAs(ERROR);
      assertThat(exception).hasMessage("Unknown city").hasNoCause();
    }
  }

  @Nested
  class WithCause {

    @Test
    void keeps_the_cause_alongside_the_error() {
      IllegalStateException cause = new IllegalStateException("boom");

      ClewProtocolException exception = new ClewProtocolException(ERROR, cause);

      assertThat(exception.protocolError()).isSameAs(ERROR);
      assertThat(exception).hasMessage("Unknown city").hasCause(cause);
    }
  }

  @Nested
  class Validation {

    @Test
    void null_error_is_rejected() {
      assertThatNullPointerException()
          .isThrownBy(() -> new ClewProtocolException(null))
          .withMessage("error");
    }
  }
}
