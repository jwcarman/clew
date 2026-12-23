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
package org.jwcarman.clew.engine.jsonrpc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ErrorCodesTest {

  @ParameterizedTest
  @ValueSource(ints = {-32700, -32600, -32601, -32602, -32002, -32023})
  void the_caller_errors_are_not_errors(int code) {
    assertThat(ErrorCodes.isError(code)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(ints = {-32603, -32001, -32000, -32020, -32021, -32022, -32024, -32050})
  void every_other_code_is_an_error(int code) {
    assertThat(ErrorCodes.isError(code)).isTrue();
  }

  @Test
  void resource_not_found_is_minus_32002() {
    assertThat(-32002).isEqualTo(ErrorCodes.RESOURCE_NOT_FOUND);
  }
}
