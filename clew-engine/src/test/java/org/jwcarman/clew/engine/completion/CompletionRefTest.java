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
package org.jwcarman.clew.engine.completion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CompletionRefTest {

  private final JsonMapper json = JsonMapper.builder().build();

  @Nested
  class Creating {

    @Test
    void factories_use_the_spec_reference_types() {
      assertThat(CompletionRef.prompt("greeting").type()).isEqualTo("ref/prompt");
      assertThat(CompletionRef.resourceTemplate("files://{id}").type()).isEqualTo("ref/resource");
    }

    @Test
    void an_unknown_type_is_rejected() {
      assertThatThrownBy(() -> new CompletionRef("ref/tool", "x"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("ref/tool");
    }

    @Test
    void describes_what_it_refers_to() {
      assertThat(CompletionRef.prompt("greeting").describe()).isEqualTo("prompt 'greeting'");
      assertThat(CompletionRef.resourceTemplate("files://{id}").describe())
          .isEqualTo("resource template 'files://{id}'");
    }
  }

  @Nested
  class Parsing {

    @Test
    void parses_a_prompt_reference() {
      JsonNode ref =
          json.readTree("{\"type\":\"ref/prompt\",\"name\":\"greeting\",\"title\":\"G\"}");

      assertThat(CompletionRef.parse(ref)).isEqualTo(CompletionRef.prompt("greeting"));
    }

    @Test
    void parses_a_resource_template_reference() {
      JsonNode ref = json.readTree("{\"type\":\"ref/resource\",\"uri\":\"files://{id}\"}");

      assertThat(CompletionRef.parse(ref))
          .isEqualTo(CompletionRef.resourceTemplate("files://{id}"));
    }

    @Test
    void an_unknown_type_is_invalid_params_with_a_log_safe_name() {
      JsonNode ref = json.readTree("{\"type\":\"ref/to\\nol\",\"name\":\"x\"}");

      assertThatThrownBy(() -> CompletionRef.parse(ref))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Unknown reference type: ref/tool");
    }

    @Test
    void a_prompt_reference_without_a_name_is_invalid_params() {
      JsonNode ref = json.readTree("{\"type\":\"ref/prompt\",\"uri\":\"x\"}");

      assertThatThrownBy(() -> CompletionRef.parse(ref))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessageContaining("name");
    }

    @Test
    void a_missing_reference_is_invalid_params() {
      assertThatThrownBy(() -> CompletionRef.parse(null))
          .isInstanceOf(JsonRpcException.InvalidParams.class);
    }
  }
}
