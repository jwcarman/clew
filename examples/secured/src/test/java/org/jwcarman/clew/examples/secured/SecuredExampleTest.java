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

package org.jwcarman.clew.examples.secured;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a client sees before it has a token. Nothing here needs Keycloak: Spring Boot's JWT decoder
 * fetches the issuer's discovery document only when the first token arrives, and these requests
 * carry none.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SecuredExampleTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort private int port;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @Nested
  class WithoutAToken {

    @Test
    void an_anonymous_call_is_challenged() {
      McpTestClient anonymous = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));

      McpResponse response = anonymous.callTool("trail_report", Map.of("trailId", "heron-marsh"));

      assertThat(response.status()).isEqualTo(401);
      assertThat(response.headers().firstValue("WWW-Authenticate"))
          .hasValue(
              "Bearer resource_metadata="
                  + "\"http://localhost:8095/.well-known/oauth-protected-resource/mcp\", "
                  + "scope=\"trails:read trails:write\"");
    }

    @Test
    void the_protected_resource_metadata_names_the_scopes()
        throws IOException, InterruptedException {
      URI metadataUrl =
          URI.create("http://localhost:" + port + "/.well-known/oauth-protected-resource/mcp");
      HttpResponse<String> response;
      try (HttpClient http = HttpClient.newHttpClient()) {
        response = http.send(HttpRequest.newBuilder(metadataUrl).build(), BodyHandlers.ofString());
      }

      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode metadata = JSON.readTree(response.body());
      assertThat(metadata.path("resource").asString()).isEqualTo("http://localhost:8095/mcp");
      assertThat(metadata.path("authorization_servers").path(0).asString())
          .isEqualTo("http://localhost:8096/realms/trailhead");
      assertThat(metadata.path("scopes_supported").valueStream().map(JsonNode::asString))
          .containsExactly("trails:read", "trails:write");
    }
  }
}
