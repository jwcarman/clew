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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    classes = SmokeApp.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StarterSmokeIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String META =
      "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
          + ProtocolVersion.CURRENT
          + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @LocalServerPort private int port;

  @Autowired private SmokeApp.ServingProbe probe;

  @Autowired private ApplicationContext context;

  private final HttpClient client = HttpClient.newHttpClient();

  private HttpResponse<String> post(String path, String method, String name, String params)
      throws IOException, InterruptedException {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"%s\",\"params\":{%s%s}}"
            .formatted(method, params.isEmpty() ? "" : params + ",", META);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .POST(BodyPublishers.ofString(body));
    if (name != null) {
      request.header("Mcp-Name", name);
    }
    return client.send(request.build(), BodyHandlers.ofString());
  }

  private JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode message = JSON.readTree(response.body());
    assertThat(message.has("error")).as(response.body()).isFalse();
    return message.get("result");
  }

  @Nested
  class Startup {

    @Test
    void the_application_runs_on_embedded_tomcat_with_spring_mvc() {
      assertThat(context.getBeanNamesForType(TomcatServletWebServerFactory.class)).hasSize(1);
      assertThat(context.getBeanNamesForType(WebMvcAutoConfiguration.class)).hasSize(1);
    }

    @Test
    void tools_are_registered_before_the_web_server_serves() {
      assertThat(probe.toolsRegisteredWhenServing()).isTrue();
    }
  }

  @Nested
  class Protocol {

    @Test
    void server_discover_reports_the_server_and_the_tools_capability() throws Exception {
      JsonNode result = result(post("/mcp", "server/discover", null, ""));

      assertThat(result.get("supportedVersions").get(0).asString())
          .isEqualTo(ProtocolVersion.CURRENT);
      assertThat(result.get("capabilities").has("tools")).isTrue();
      assertThat(
              result.get("_meta").get("io.modelcontextprotocol/serverInfo").get("name").asString())
          .isEqualTo("clew-server");
    }

    @Test
    void tools_list_returns_the_tool_with_its_schema() throws Exception {
      JsonNode result = result(post("/mcp", "tools/list", null, ""));

      JsonNode tool = result.get("tools").get(0);
      assertThat(tool.get("name").asString()).isEqualTo("greet");
      assertThat(tool.get("description").asString()).isEqualTo("Says hello");
      assertThat(
              tool.get("inputSchema").get("properties").get("name").get("description").asString())
          .isEqualTo("Who to greet");
    }

    @Test
    void tools_call_runs_the_tool() throws Exception {
      JsonNode result =
          result(
              post(
                  "/mcp",
                  "tools/call",
                  "greet",
                  "\"name\":\"greet\",\"arguments\":{\"name\":\"Ada\"}"));

      assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("Hello, Ada");
    }
  }
}
