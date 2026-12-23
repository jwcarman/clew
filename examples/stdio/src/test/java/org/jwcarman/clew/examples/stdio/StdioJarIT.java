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

package org.jwcarman.clew.examples.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jwcarman.clew.examples.support.StdioServer.JSON;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.StdioServer;
import org.jwcarman.clew.examples.support.TestKeys;

/**
 * Runs the packaged jar exactly as the README's command does: the {@code -Xlog} flags, then {@code
 * -jar}, with {@code requests.jsonl} on standard input. It runs after {@code package}.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioJarIT {

  @Test
  void the_readme_command_writes_only_json_rpc_lines_to_stdout() throws IOException {
    StdioServer server =
        StdioServer.command(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xlog:disable",
                "-Xlog:all=warning:stderr",
                "-jar",
                Path.of("target", "example-stdio.jar").toString()),
            Map.of("CLEW_ENCRYPTION_ACTIVEKEY", TestKeys.ENCRYPTION_KEY));
    try {
      List<String> requests = Files.readAllLines(Path.of("requests.jsonl"));
      requests.forEach(server::send);
      for (int id = 1; id <= requests.size(); id++) {
        server.result(id);
      }
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout())
          .hasSize(requests.size())
          .allSatisfy(
              line -> assertThat(JSON.readTree(line).path("jsonrpc").asString()).isEqualTo("2.0"));
    } finally {
      server.kill();
    }
  }
}
