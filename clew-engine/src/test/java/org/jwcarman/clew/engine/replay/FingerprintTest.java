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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class FingerprintTest {

  private final JsonMapper json = JsonMapper.builder().build();

  private JsonNode schema(String text) {
    return json.readTree(text);
  }

  @Nested
  class Known_answers {

    // Computed outside Java: SHA-256 over each field as a 4-byte big-endian length plus UTF-8
    // bytes ("clew-journal-1", kind, name, then the kind's fields), base64url without padding.
    // An elicit's schema field is compact JSON with keys sorted at every level; the schema below
    // is deliberately unsorted. These pin the domain, the length prefixes and that encoding.

    @Test
    void step_digest_is_frozen() {
      assertThat(Fingerprint.step("lookup", "java.util.List<java.lang.String>"))
          .isEqualTo("Z3Px2CAecee0zheEtB6SOlJwGdLUKPKkwgpL7Ac800I");
    }

    @Test
    void elicit_digest_is_frozen() {
      JsonNode schema =
          schema(
              "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},"
                  + "\"age\":{\"type\":\"integer\"}},\"required\":[\"name\"]}");

      assertThat(Fingerprint.elicit("user_name", "What is your name?", schema))
          .isEqualTo("MlcqVum4ceK7dJ-0_ymL354uEQ-bfyJbVlU0fEQExsk");
    }
  }

  @Nested
  class Stability {

    @Test
    void same_inputs_same_fingerprint() {
      JsonNode schema =
          schema("{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}");

      assertThat(Fingerprint.step("lookup", "java.lang.String"))
          .isEqualTo(Fingerprint.step("lookup", "java.lang.String"));
      assertThat(Fingerprint.elicit("ask", "Your name?", schema))
          .isEqualTo(Fingerprint.elicit("ask", "Your name?", schema.deepCopy()));
    }

    @Test
    void schema_key_order_does_not_matter() {
      JsonNode one =
          schema(
              "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"title\":\"A\"},"
                  + "\"b\":{\"type\":\"integer\"}}}");
      JsonNode two =
          schema(
              "{\"properties\":{\"b\":{\"type\":\"integer\"},"
                  + "\"a\":{\"title\":\"A\",\"type\":\"string\"}},\"type\":\"object\"}");

      assertThat(Fingerprint.elicit("ask", "Fill in", one))
          .isEqualTo(Fingerprint.elicit("ask", "Fill in", two));
    }

    @Test
    void result_is_43_base64url_characters() {
      JsonNode schema = schema("{\"type\":\"object\"}");

      assertThat(Fingerprint.step("lookup", "java.lang.String")).matches("[A-Za-z0-9_-]{43}");
      assertThat(Fingerprint.elicit("ask", "Your name?", schema)).matches("[A-Za-z0-9_-]{43}");
    }
  }

  @Nested
  class Distinctness {

    @Test
    void name_and_message_boundaries_are_unambiguous() {
      JsonNode schema = schema("{\"type\":\"object\"}");

      assertThat(Fingerprint.step("ab", "c")).isNotEqualTo(Fingerprint.step("a", "bc"));
      assertThat(Fingerprint.elicit("ab", "c", schema))
          .isNotEqualTo(Fingerprint.elicit("a", "bc", schema));
    }

    @Test
    void step_and_elicit_with_the_same_name_differ() {
      JsonNode schema = schema("{\"type\":\"object\"}");

      assertThat(Fingerprint.step("same", "java.lang.String"))
          .isNotEqualTo(Fingerprint.elicit("same", "java.lang.String", schema));
    }

    @Test
    void a_different_schema_differs() {
      JsonNode one = schema("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}");
      JsonNode two = schema("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"integer\"}}}");

      assertThat(Fingerprint.elicit("ask", "Fill in", one))
          .isNotEqualTo(Fingerprint.elicit("ask", "Fill in", two));
    }
  }
}
