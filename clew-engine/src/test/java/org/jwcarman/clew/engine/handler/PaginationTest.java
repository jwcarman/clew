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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PaginationTest {

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void a_cursor_is_invalid_params() {
    JsonNode params = json.readTree("{\"cursor\":\"next\"}");

    assertThatThrownBy(() -> Pagination.requireNoCursor(params))
        .isInstanceOf(JsonRpcException.InvalidParams.class)
        .hasMessage("Invalid cursor");
  }

  @Test
  void params_without_a_cursor_are_accepted() {
    JsonNode params = json.readTree("{\"_meta\":{}}");

    assertThatCode(() -> Pagination.requireNoCursor(params)).doesNotThrowAnyException();
  }

  @Test
  void absent_params_are_accepted() {
    assertThatCode(() -> Pagination.requireNoCursor(null)).doesNotThrowAnyException();
  }
}
