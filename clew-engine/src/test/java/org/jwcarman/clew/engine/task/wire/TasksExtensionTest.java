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
package org.jwcarman.clew.engine.task.wire;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TasksExtensionTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static ObjectNode object(String json) {
    return (ObjectNode) JSON.readTree(json);
  }

  @Nested
  class Declared {

    @Test
    void an_object_under_the_extension_id_is_a_declaration() {
      assertThat(
              TasksExtension.declared(
                  object("{\"extensions\":{\"io.modelcontextprotocol/tasks\":{}}}")))
          .isTrue();
    }

    @Test
    void an_object_with_settings_is_a_declaration() {
      assertThat(
              TasksExtension.declared(
                  object("{\"extensions\":{\"io.modelcontextprotocol/tasks\":{\"x\":1}}}")))
          .isTrue();
    }

    @Test
    void no_capabilities_are_no_declaration() {
      assertThat(TasksExtension.declared(null)).isFalse();
    }

    @Test
    void no_extensions_are_no_declaration() {
      assertThat(TasksExtension.declared(object("{\"elicitation\":{}}"))).isFalse();
    }

    @Test
    void extensions_that_are_not_an_object_are_no_declaration() {
      assertThat(TasksExtension.declared(object("{\"extensions\":[]}"))).isFalse();
    }

    @Test
    void another_extension_is_no_declaration() {
      assertThat(TasksExtension.declared(object("{\"extensions\":{\"example/other\":{}}}")))
          .isFalse();
    }

    @Test
    void a_value_that_is_not_an_object_is_no_declaration() {
      assertThat(
              TasksExtension.declared(
                  object("{\"extensions\":{\"io.modelcontextprotocol/tasks\":true}}")))
          .isFalse();
    }
  }

  @Nested
  class Missing {

    @Test
    void is_32021_naming_the_extension() {
      JsonRpcException.ProtocolError error = TasksExtension.missing();

      assertThat(error.code()).isEqualTo(-32021);
      assertThat(error.getMessage()).isEqualTo("Missing required client capability");
      assertThat(error.data())
          .isEqualTo(
              JSON.readTree(
                  "{\"requiredCapabilities\":{\"extensions\":"
                      + "{\"io.modelcontextprotocol/tasks\":{}}}}"));
    }

    @Test
    void each_call_gets_its_own_data() {
      assertThat(TasksExtension.missing().data()).isNotSameAs(TasksExtension.missing().data());
    }
  }
}
