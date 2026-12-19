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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ErrorStatusTest {

  @Nested
  class Client_errors {

    @Test
    void parse_error_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.PARSE_ERROR)).isEqualTo(400);
    }

    @Test
    void invalid_request_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.INVALID_REQUEST)).isEqualTo(400);
    }

    @Test
    void invalid_params_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.INVALID_PARAMS)).isEqualTo(400);
    }

    @Test
    void header_mismatch_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.HEADER_MISMATCH)).isEqualTo(400);
    }

    @Test
    void unsupported_protocol_version_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION)).isEqualTo(400);
    }

    @Test
    void missing_capability_is_400() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY))
          .isEqualTo(400);
    }

    @Test
    void method_not_found_is_404() {
      assertThat(ErrorStatus.httpStatus(ErrorCodes.METHOD_NOT_FOUND)).isEqualTo(404);
    }
  }

  @Nested
  class Everything_else {

    @Test
    void every_other_error_is_200() {
      List<Integer> codes = List.of(ErrorCodes.INTERNAL_ERROR, -32000, -32010);

      assertThat(codes).isNotEmpty().allMatch(code -> ErrorStatus.httpStatus(code) == 200);
    }
  }
}
