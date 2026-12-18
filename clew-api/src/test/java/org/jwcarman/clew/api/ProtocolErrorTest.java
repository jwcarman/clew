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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ProtocolErrorTest {

  private static final String MESSAGE = "Unknown city";
  private static final int CUSTOM_CODE = -32050;
  private static final int INVALID_PARAMS_CODE = -32602;

  @Nested
  class Creation {

    @Test
    void of_keeps_code_and_message_with_no_data() {
      ProtocolError error = ProtocolError.of(CUSTOM_CODE, MESSAGE);

      assertThat(error.code()).isEqualTo(CUSTOM_CODE);
      assertThat(error.message()).isEqualTo(MESSAGE);
      assertThat(error.data()).isNull();
    }

    @Test
    void invalid_params_uses_code_minus_32602() {
      ProtocolError error = ProtocolError.invalidParams(MESSAGE);

      assertThat(error.code()).isEqualTo(INVALID_PARAMS_CODE);
      assertThat(error.message()).isEqualTo(MESSAGE);
      assertThat(error.data()).isNull();
    }

    @Test
    void resource_not_found_carries_the_uri_as_data() {
      ProtocolError error = ProtocolError.resourceNotFound("file:///missing");

      assertThat(error.code()).isEqualTo(INVALID_PARAMS_CODE);
      assertThat(error.message()).isEqualTo("Resource not found");
      assertThat(error.data()).isEqualTo(Map.of("uri", "file:///missing"));
    }

    @Test
    void resource_not_found_rejects_a_null_uri() {
      assertThatNullPointerException()
          .isThrownBy(() -> ProtocolError.resourceNotFound(null))
          .withMessage("uri");
    }
  }

  @Nested
  class Validation {

    @ParameterizedTest
    @ValueSource(ints = {-32700, -32600, -32601, -32603, -32020, -32021, -32022})
    void reserved_codes_are_rejected(int code) {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> ProtocolError.of(code, MESSAGE))
          .withMessage("Error code " + code + " is reserved by clew; use another code");
    }

    @Test
    void null_message_is_rejected() {
      assertThatNullPointerException()
          .isThrownBy(() -> ProtocolError.of(CUSTOM_CODE, null))
          .withMessage("message");
    }

    @Test
    void blank_message_is_rejected() {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> ProtocolError.of(CUSTOM_CODE, "  "))
          .withMessage("message must not be blank");
    }
  }

  @Nested
  class WithData {

    @Test
    void with_data_returns_a_copy_carrying_the_data() {
      ProtocolError original = ProtocolError.of(CUSTOM_CODE, MESSAGE);

      ProtocolError copy = original.withData(Map.of("city", "Oz"));

      assertThat(copy.data()).isEqualTo(Map.of("city", "Oz"));
      assertThat(copy.code()).isEqualTo(CUSTOM_CODE);
      assertThat(copy.message()).isEqualTo(MESSAGE);
      assertThat(original.data()).isNull();
    }

    @Test
    void errors_with_equal_components_are_equal() {
      assertThat(ProtocolError.of(CUSTOM_CODE, MESSAGE).withData("x"))
          .isEqualTo(ProtocolError.of(CUSTOM_CODE, MESSAGE).withData("x"))
          .hasSameHashCodeAs(ProtocolError.of(CUSTOM_CODE, MESSAGE).withData("x"))
          .isNotEqualTo(ProtocolError.of(CUSTOM_CODE, MESSAGE));
    }
  }
}
