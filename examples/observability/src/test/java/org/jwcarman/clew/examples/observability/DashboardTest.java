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
package org.jwcarman.clew.examples.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Pins the provisioned dashboard's queries to the names clew emits, as Prometheus stores them. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DashboardTest {

  private static final Set<String> KEYS = Set.of("expr", "query", "uid");

  private static String queries;

  @BeforeAll
  static void readDashboard() {
    // Maven runs the tests from the module's directory.
    JsonNode dashboard = JsonMapper.builder().build().readTree(Path.of("grafana/clew-mcp.json"));
    StringBuilder all = new StringBuilder();
    collect(dashboard, all);
    queries = all.toString();
  }

  /**
   * Every {@code expr} and {@code query} string, and every datasource UID, anywhere in the tree.
   */
  private static void collect(JsonNode node, StringBuilder all) {
    if (!node.isObject()) {
      node.values().forEach(child -> collect(child, all));
      return;
    }
    node.properties()
        .forEach(field -> {
          JsonNode value = field.getValue();
          if (value.isString() && KEYS.contains(field.getKey())) {
            all.append(value.asString()).append('\n');
          }
          collect(value, all);
        });
  }

  @Test
  void queries_use_only_the_current_names() {
    assertThat(queries)
        .doesNotContain(
            "rpc_response_status_code",
            "tool_error",
            "error_type!=\"none\"",
            "clew_task_round_seconds",
            "clew_step_seconds",
            "mcp_tool",
            "jsonrpc_protocol_version");
  }

  @Test
  void queries_cover_every_panel_the_readme_names() {
    assertThat(queries)
        .contains(
            "mcp_server_operation_duration_seconds_bucket",
            "error_type",
            "clew_task_outcome",
            "clew_step_duration_seconds_bucket",
            "tempo",
            "loki");
  }
}
