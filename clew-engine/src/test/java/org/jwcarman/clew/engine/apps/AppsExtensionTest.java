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

package org.jwcarman.clew.engine.apps;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppsExtensionTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static ObjectNode json(String json) {
    return (ObjectNode) MAPPER.readTree(json);
  }

  @Nested
  class Supports {

    @Test
    void declares_the_ui_mime_type() {
      assertThat(
              AppsExtension.supports(
                  json(
                      """
                      {"extensions":{"io.modelcontextprotocol/ui":
                        {"mimeTypes":["text/html;profile=mcp-app"]}}}
                      """)))
          .isTrue();
    }

    @Test
    void finds_the_mime_type_among_others() {
      assertThat(
              AppsExtension.supports(
                  json(
                      """
                      {"extensions":{"io.modelcontextprotocol/ui":
                        {"mimeTypes":["text/html","text/html;profile=mcp-app"]}}}
                      """)))
          .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "{}",
          "{\"extensions\":{}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":true}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{}}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":\"text/html;profile=mcp-app\"}}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[]}}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":null}}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[\"text/html\"]}}}",
          "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[1]}}}",
          "{\"extensions\":true}"
        })
    void does_not_support_anything_else(String capabilities) {
      assertThat(AppsExtension.supports(json(capabilities))).isFalse();
    }

    @Test
    void does_not_support_null_capabilities() {
      assertThat(AppsExtension.supports(null)).isFalse();
    }
  }
}
