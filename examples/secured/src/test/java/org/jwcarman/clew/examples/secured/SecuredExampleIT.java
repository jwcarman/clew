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

import dasniko.testcontainers.keycloak.KeycloakContainer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The example against a real Keycloak in a container, with the realm Compose imports. Tokens come
 * from the client credentials grant, as a machine client would get them.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "logging.level.root=WARN",
      // The container below replaces the compose.yaml service.
      "spring.docker.compose.enabled=false",
      // A fixed key for the test only: real apps generate their own (openssl rand -base64 32).
      "clew.replay.active-key=ACV4YqiQ6/Jo8fQZFeHDQFWqX538EydlODrKpQhHR2U="
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SecuredExampleIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TRAIL = "fernhollow-loop";
  private static final String TRAIL_ID = "trailId";
  private static final String SIGN_LOGBOOK = "sign_logbook";

  private static final String HIKER = "trailhead-hiker";
  private static final String RANGER = "trailhead-ranger";

  // The realm's local-only client secrets (keycloak/trailhead-realm.json): never reuse them.
  private static final String HIKER_SECRET = "trailhead-hiker-secret";
  private static final String RANGER_SECRET = "trailhead-ranger-secret";

  // The realm fixes each service account's id, which is its tokens' sub.
  private static final String HIKER_SUB = "7c0a8f3e-5b1d-4a2e-9f60-1d2c3b4a5e01";
  private static final String RANGER_SUB = "7c0a8f3e-5b1d-4a2e-9f60-1d2c3b4a5e02";

  /** The Spring context owns Keycloak, and points the app at its issuer. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Keycloak {

    @Bean
    KeycloakContainer keycloak() {
      return new KeycloakContainer("quay.io/keycloak/keycloak:26.8.3")
          .withRealmImportFile("keycloak/trailhead-realm.json");
    }

    @Bean
    DynamicPropertyRegistrar keycloakIssuer(KeycloakContainer keycloak) {
      return registry ->
          registry.add(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> issuer(keycloak));
    }
  }

  @LocalServerPort private int port;

  @Autowired private KeycloakContainer keycloak;

  /** The realm's issuer, as Keycloak names it for a client that reaches it at the mapped port. */
  private static String issuer(KeycloakContainer keycloak) {
    return keycloak.getAuthServerUrl() + "/realms/trailhead";
  }

  /** A client of the MCP endpoint that sends the access token of {@code clientId}. */
  private McpTestClient clientOf(String clientId, String secret) {
    return new McpTestClient(URI.create("http://localhost:" + port + "/mcp"))
        .withBearer(token(clientId, secret));
  }

  /** An access token from the client credentials grant. */
  private String token(String clientId, String secret) {
    String form =
        "grant_type=client_credentials&client_id=%s&client_secret=%s".formatted(clientId, secret);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(issuer(keycloak) + "/protocol/openid-connect/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(BodyPublishers.ofString(form))
            .build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      HttpResponse<String> response = http.send(request, BodyHandlers.ofString());
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      return JSON.readTree(response.body()).path("access_token").asString();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static Stream<String> toolNames(McpTestClient client) {
    return client
        .send("tools/list", null, JSON.createObjectNode())
        .result()
        .path("tools")
        .valueStream()
        .map(tool -> tool.path("name").asString());
  }

  private static String text(McpResponse response) {
    return response.result().path("content").path(0).path("text").asString();
  }

  /** A hidden tool answers exactly as a tool that does not exist: HTTP 400, -32602. */
  private static void assertHidden(McpTestClient client, String tool, Map<String, Object> args) {
    McpResponse hidden = client.callTool(tool, args);
    McpResponse absent = client.callTool("no_such_tool", args);

    assertThat(hidden.status()).isEqualTo(absent.status()).isEqualTo(400);
    assertThat(hidden.error().path("code").asInt()).isEqualTo(-32602);
    assertThat(hidden.body().toString().replace(tool, "<name>"))
        .isEqualTo(absent.body().toString().replace("no_such_tool", "<name>"));
  }

  /** A refusal during the call: HTTP 200, -32001 Forbidden, and no data but the server's _meta. */
  private static void assertForbidden(McpResponse response) {
    assertThat(response.status()).isEqualTo(200);
    assertThat(response.error().path("code").asInt()).isEqualTo(-32001);
    assertThat(response.error().path("message").asString()).isEqualTo("Forbidden");
    assertThat(response.error().path("data").propertyNames()).containsExactly("_meta");
  }

  @Nested
  class Hiker {

    private McpTestClient hiker;

    @BeforeEach
    void signIn() {
      hiker = clientOf(HIKER, HIKER_SECRET);
    }

    @Test
    void a_hiker_sees_only_trail_report_and_sign_logbook() {
      assertThat(toolNames(hiker)).containsExactlyInAnyOrder("trail_report", SIGN_LOGBOOK);
    }

    @Test
    void a_hiker_reads_a_trail_report() {
      McpResponse response = hiker.callTool("trail_report", Map.of(TRAIL_ID, TRAIL));

      assertThat(text(response)).isEqualTo(TRAIL + ": clear and dry. Reported to " + HIKER);
    }

    @Test
    void a_hiker_calling_close_trail_gets_unknown_tool() {
      assertHidden(hiker, "close_trail", Map.of(TRAIL_ID, TRAIL, "reason", "washout"));
    }

    @Test
    void a_hiker_calling_survey_trail_gets_unknown_tool() {
      assertHidden(hiker, "survey_trail", Map.of(TRAIL_ID, TRAIL));
    }

    @Test
    void a_hiker_signs_the_logbook_as_itself() {
      McpResponse response =
          hiker.callTool(SIGN_LOGBOOK, Map.of(TRAIL_ID, TRAIL, "signer", HIKER_SUB));

      assertThat(text(response)).isEqualTo(HIKER_SUB + " signed the logbook at " + TRAIL);
    }

    @Test
    void a_hiker_signing_as_the_ranger_is_forbidden() {
      assertForbidden(hiker.callTool(SIGN_LOGBOOK, Map.of(TRAIL_ID, TRAIL, "signer", RANGER_SUB)));
    }
  }

  @Nested
  class Ranger {

    private McpTestClient ranger;

    @BeforeEach
    void signIn() {
      ranger = clientOf(RANGER, RANGER_SECRET);
    }

    @Test
    void a_ranger_sees_all_four_tools() {
      assertThat(toolNames(ranger))
          .containsExactlyInAnyOrder("trail_report", SIGN_LOGBOOK, "close_trail", "survey_trail");
    }

    @Test
    void trail_report_is_signed_by_the_client() {
      McpResponse response = ranger.callTool("trail_report", Map.of(TRAIL_ID, TRAIL));

      assertThat(text(response)).isEqualTo(TRAIL + ": clear and dry. Reported to " + RANGER);
    }

    @Test
    void a_ranger_closes_a_trail() {
      McpResponse response =
          ranger.callTool("close_trail", Map.of(TRAIL_ID, TRAIL, "reason", "washout"));

      assertThat(text(response)).isEqualTo(TRAIL + " is closed: washout");
    }

    @Test
    void a_ranger_survey_task_completes() {
      String taskId =
          ranger
              .callTool("survey_trail", Map.of(TRAIL_ID, TRAIL))
              .result()
              .path("taskId")
              .asString();

      JsonNode task = ranger.awaitTask(taskId);

      assertThat(task.path("status").asString()).isEqualTo("completed");
      // The run had no request: it saw the caller clew rebuilt from the scope claim.
      assertThat(task.path("result").path("content").path(0).path("text").asString())
          .isEqualTo(
              TRAIL + " surveyed by " + RANGER + " with SCOPE_trails:read, SCOPE_trails:write");
    }

    @Test
    void a_ranger_signs_the_logbook_as_itself() {
      McpResponse response =
          ranger.callTool(SIGN_LOGBOOK, Map.of(TRAIL_ID, TRAIL, "signer", RANGER_SUB));

      assertThat(text(response)).isEqualTo(RANGER_SUB + " signed the logbook at " + TRAIL);
    }

    @Test
    void a_ranger_signing_as_the_hiker_is_forbidden() {
      assertForbidden(ranger.callTool(SIGN_LOGBOOK, Map.of(TRAIL_ID, TRAIL, "signer", HIKER_SUB)));
    }
  }
}
