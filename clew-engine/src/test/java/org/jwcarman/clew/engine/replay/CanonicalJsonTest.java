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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CanonicalJsonTest {

  private final JsonMapper wire = JsonRpcCodec.wireMapper();

  private String canonical(String json) {
    return new String(CanonicalJson.write(wire.readTree(json)), StandardCharsets.UTF_8);
  }

  @Test
  void properties_are_sorted_at_every_depth_with_no_whitespace() {
    assertThat(canonical("{ \"b\": [ { \"z\": 1, \"a\": { \"y\": 1, \"x\": 2 } } ], \"a\": 2 }"))
        .isEqualTo("{\"a\":2,\"b\":[{\"a\":{\"x\":2,\"y\":1},\"z\":1}]}");
  }

  // 1 and 1.0 stay two values: a client that changes one to the other changes its arguments.
  @ParameterizedTest
  @CsvSource({
    "1, 1",
    "1.0, 1.0",
    "9007199254740993, 9007199254740993",
    "123456789012345678901234567890, 123456789012345678901234567890"
  })
  void numbers_are_neither_merged_nor_rounded(String json, String expected) {
    assertThat(canonical(json)).isEqualTo(expected);
  }

  @Test
  void an_unpaired_surrogate_is_written_and_is_not_a_question_mark() {
    assertThat(canonical("\"\\ud800\"")).isEqualTo("\"\\uD800\"");
  }
}
