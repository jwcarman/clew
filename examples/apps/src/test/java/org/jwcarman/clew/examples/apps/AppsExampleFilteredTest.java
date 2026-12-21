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

package org.jwcarman.clew.examples.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

/**
 * With {@code clew.apps.listing=filtered}, the app-only {@code compare_trails} is listed only to a
 * client that declares the MCP Apps extension.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "clew.apps.listing=filtered",
      "spring.main.banner-mode=off",
      "logging.level.root=WARN"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppsExampleFilteredTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort private int port;

  private McpTestClient client;

  @BeforeEach
  void connect() {
    client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Test
  void a_plain_client_does_not_list_compare_trails() {
    assertThat(toolNames(client)).contains("show_trail").doesNotContain("compare_trails");
  }

  @Test
  void a_client_that_shows_views_lists_compare_trails() {
    assertThat(toolNames(client.withApps())).contains("show_trail", "compare_trails");
  }

  private static List<String> toolNames(McpTestClient lister) {
    List<String> names = new ArrayList<>();
    lister
        .send("tools/list", null, JSON.createObjectNode())
        .result()
        .path("tools")
        .forEach(tool -> names.add(tool.path("name").asString()));
    return names;
  }
}
