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
package org.jwcarman.clew.oauth2;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** Which requests the MCP path's authentication filter guards. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class McpAuthenticationFilterTest {

  private static boolean guards(String mcpPath, String requestPath) {
    McpAuthenticationFilter filter =
        new McpAuthenticationFilter(mcpPath, (request, response, e) -> response.sendError(401));
    return filter.guards(new MockHttpServletRequest("POST", requestPath));
  }

  @Nested
  class Under_a_path {

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/", "/mcp/anything", "/mcp/a/b"})
    void the_path_and_everything_below_it_are_guarded(String requestPath) {
      assertThat(guards("/mcp", requestPath)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/mcpx", "/other", "/other/mcp", "/.well-known/mcp"})
    void other_paths_are_not(String requestPath) {
      assertThat(guards("/mcp", requestPath)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/mcp", "/api/mcp/"})
    void a_nested_path_is_guarded_with_its_trailing_slash(String requestPath) {
      assertThat(guards("/api/mcp", requestPath)).isTrue();
    }
  }

  @Nested
  class At_the_root {

    @ParameterizedTest
    @ValueSource(strings = {"/", "/anything", "/a/b/"})
    void every_path_is_guarded(String requestPath) {
      assertThat(guards("/", requestPath)).isTrue();
    }
  }
}
