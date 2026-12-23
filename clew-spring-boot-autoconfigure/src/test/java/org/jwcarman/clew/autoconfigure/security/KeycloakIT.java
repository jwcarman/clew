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
package org.jwcarman.clew.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;

import dasniko.testcontainers.keycloak.KeycloakContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * clew-oauth2 end to end against a real authorization server: Keycloak, in a container, with the
 * realm in {@code keycloak/clew-realm.json}. The application is the starter stack with only the
 * resource and the issuer configured; Spring Boot builds the JWT decoder from Keycloak's discovery
 * document. Keycloak is interop proof here, not the source of truth: every rule the server enforces
 * is proven with locally signed tokens in clew-oauth2's own tests.
 *
 * <p>Keycloak puts the resource in {@code aud} through an audience mapper on {@code mcp-client},
 * not through the RFC 8707 {@code resource} parameter. Its service-account and user IDs are fixed
 * by the realm import, so the expected subjects are known up front.
 */
@Testcontainers
@SpringBootTest(
    classes = KeycloakIT.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      // application.properties excludes OAuth2 and Boot's security; this test is about them.
      "spring.autoconfigure.exclude=",
      "clew.oauth2.resource=" + KeycloakIT.RESOURCE,
      "clew.oauth2.identity-claims=azp,preferred_username"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class KeycloakIT {

  /** The protected resource: what the realm's audience mapper puts in {@code mcp-client} tokens. */
  static final String RESOURCE = "https://localhost/mcp";

  private static final String IMAGE = "quay.io/keycloak/keycloak:26.8.3";
  private static final String REALM = "clew";

  /** The fixed IDs the realm import gives its users, which are their tokens' {@code sub}. */
  private static final String MCP_CLIENT_SERVICE_ACCOUNT = "6f1d0c52-6a3e-4d8b-9a51-3c1b8f0e2a01";

  private static final String ALICE = "6f1d0c52-6a3e-4d8b-9a51-3c1b8f0e2a03";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TASKS = "io.modelcontextprotocol/tasks";
  private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
  private static final String TOOLS_CALL = "tools/call";
  private static final String TASKS_GET = "tasks/get";
  private static final String STATUS = "status";
  private static final String ERROR = "error";

  /** Only reached when a test fails: every wait ends as soon as what it waits for happens. */
  private static final Duration DEADLINE = Duration.ofSeconds(30);

  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");

  /** The length of the token windows that must not appear in a stored task. */
  private static final int WINDOW = 16;

  @Container
  private static final KeycloakContainer KEYCLOAK =
      new KeycloakContainer(IMAGE).withRealmImportFile("keycloak/clew-realm.json");

  @BeforeAll
  static void routeJulToLogback() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void restoreJul() {
    SLF4JBridgeHandler.uninstall();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", KeycloakIT::issuer);
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    String encoded = Base64.getEncoder().encodeToString(key);
    registry.add("clew.encryption.active-key", () -> encoded);
  }

  /** The realm's issuer, as Keycloak names it for a client that reaches it at this address. */
  private static String issuer() {
    return KEYCLOAK.getAuthServerUrl() + "/realms/" + REALM;
  }

  @LocalServerPort private int port;

  @Autowired private TaskStore store;

  private final HttpClient http = HttpClient.newHttpClient();

  @AfterEach
  void closeClient() {
    http.close();
  }

  /** The application: the starter, clew-oauth2 and the test tools. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  static class App {

    @Bean
    Tools tools() {
      return new Tools();
    }
  }

  /** Who called a tool, as its handler sees them. */
  public record Caller(String issuer, String subject, ClewClaims claims) {}

  /** The tools under test. */
  public static class Tools {

    @ClewTool(description = "Says who called it")
    public Caller whoami(ClewToolContext ctx) {
      ClewIdentity identity = ctx.identity();
      return new Caller(identity.issuer(), identity.subject(), identity.claims());
    }

    @ClewTool(description = "Remembers who called it, as a task")
    @ClewTask
    public String remember(ClewToolContext ctx) {
      String subject = ctx.identity().subject();
      return ctx.step("remember", String.class, () -> "Remembered " + subject);
    }
  }

  // ------------------------------------------------------------------------------------------
  // Keycloak
  // ------------------------------------------------------------------------------------------

  /** An access token for {@code mcp-client}'s or {@code other-client}'s service account. */
  private String clientToken(String clientId) {
    return token(
        Map.of(
            "grant_type",
            "client_credentials",
            "client_id",
            clientId,
            "client_secret",
            clientId + "-secret"));
  }

  /** An access token for a realm user, through {@code mcp-client}. */
  private String userToken(String username) {
    return token(
        Map.of(
            "grant_type", "password",
            "client_id", "mcp-client",
            "client_secret", "mcp-client-secret",
            "username", username,
            "password", username + "-password"));
  }

  private String token(Map<String, String> form) {
    String body =
        form.entrySet().stream()
            .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
            .collect(Collectors.joining("&"));
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(issuer() + "/protocol/openid-connect/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> response = send(request);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body()).get("access_token").asString();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  // ------------------------------------------------------------------------------------------
  // MCP
  // ------------------------------------------------------------------------------------------

  private HttpResponse<String> send(HttpRequest request) {
    try {
      return http.send(request, BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private HttpResponse<String> get(String path) {
    return send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build());
  }

  /**
   * One JSON-RPC request from a client that declares the tasks extension, with {@code Mcp-Method}
   * set to {@code method}, {@code Mcp-Name} to {@code name}, and the bearer {@code token} unless it
   * is null.
   */
  private HttpResponse<String> mcp(String token, String method, String name, ObjectNode params) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.putObject("io.modelcontextprotocol/clientCapabilities")
        .putObject("extensions")
        .putObject(TASKS);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .header("Mcp-Name", name)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return send(request.build());
  }

  private HttpResponse<String> call(String token, String tool) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    return mcp(token, TOOLS_CALL, tool, params);
  }

  private HttpResponse<String> taskGet(String token, String taskId) {
    ObjectNode params = JSON.createObjectNode();
    params.put("taskId", taskId);
    return mcp(token, TASKS_GET, taskId, params);
  }

  private static JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode message = JSON.readTree(response.body());
    assertThat(message.has(ERROR)).as(response.body()).isFalse();
    return message.get("result");
  }

  /** Asserts {@code response} creates a task and returns its ID. */
  private static String created(HttpResponse<String> response) {
    JsonNode result = result(response);
    assertThat(result.get("resultType").asString()).isEqualTo("task");
    return result.get("taskId").asString();
  }

  /** Polls {@code tasks/get}, as {@code token}'s caller, until the task is terminal. */
  private JsonNode awaitTerminal(String token, String taskId) {
    Instant deadline = Instant.now().plus(DEADLINE);
    JsonNode task = result(taskGet(token, taskId));
    while (!TERMINAL.contains(task.get(STATUS).asString()) && Instant.now().isBefore(deadline)) {
      task = result(taskGet(token, taskId));
    }
    return task;
  }

  private static String challenge(HttpResponse<String> response) {
    return response.headers().firstValue(WWW_AUTHENTICATE).orElse("");
  }

  // ------------------------------------------------------------------------------------------
  // Tests
  // ------------------------------------------------------------------------------------------

  @Nested
  class Metadata {

    @Test
    void metadata_points_at_keycloak() {
      JsonNode discovery =
          JSON.readTree(
              send(HttpRequest.newBuilder(
                          URI.create(issuer() + "/.well-known/openid-configuration"))
                      .build())
                  .body());

      HttpResponse<String> response = get("/.well-known/oauth-protected-resource/mcp");

      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      JsonNode metadata = JSON.readTree(response.body());
      assertThat(metadata.get("resource").asString()).isEqualTo(RESOURCE);
      assertThat(metadata.get("authorization_servers").size()).isEqualTo(1);
      assertThat(metadata.get("authorization_servers").get(0).asString())
          .isEqualTo(discovery.get("issuer").asString())
          .isEqualTo(issuer());
    }
  }

  @Nested
  class Tokens {

    @Test
    void a_keycloak_token_calls_a_tool() {
      String token = clientToken("mcp-client");

      JsonNode caller = result(call(token, "whoami")).get("structuredContent");

      assertThat(caller.get("issuer").asString()).isEqualTo(issuer());
      assertThat(caller.get("subject").asString()).isEqualTo(MCP_CLIENT_SERVICE_ACCOUNT);
      assertThat(caller.get("claims").get("azp").asString()).isEqualTo("mcp-client");
    }

    @Test
    void a_token_without_our_audience_is_rejected() {
      String token = clientToken("other-client");

      HttpResponse<String> response = call(token, "whoami");

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).startsWith("Bearer ").contains("error=\"invalid_token\"");
    }

    @Test
    void no_token_gets_the_challenge() {
      HttpResponse<String> response = call(null, "whoami");

      assertThat(response.statusCode()).isEqualTo(401);
      String metadataUrl = "https://localhost/.well-known/oauth-protected-resource/mcp";
      assertThat(challenge(response)).contains("resource_metadata=\"" + metadataUrl + "\"");
      // The resource's host is not this test's server: resolve the URL's path against it instead.
      HttpResponse<String> metadata = get(URI.create(metadataUrl).getPath());
      assertThat(metadata.statusCode()).as(metadata.body()).isEqualTo(200);
      assertThat(JSON.readTree(metadata.body()).get("resource").asString()).isEqualTo(RESOURCE);
    }
  }

  @Nested
  class Tasks {

    @Test
    void another_user_cannot_see_the_task() {
      String alice = userToken("alice");
      String bob = userToken("bob");
      String taskId = created(call(alice, "remember"));
      JsonNode own = awaitTerminal(alice, taskId);

      HttpResponse<String> stranger = taskGet(bob, taskId);
      HttpResponse<String> unknown = taskGet(bob, UUID.randomUUID().toString());

      assertThat(own.get(STATUS).asString()).isEqualTo("completed");
      // The task ran as its creator: the handler saw alice's identity after the handoff.
      assertThat(own.toString()).contains("Remembered " + ALICE);
      assertThat(stranger.statusCode()).isEqualTo(unknown.statusCode());
      JsonNode strangerError = JSON.readTree(stranger.body()).get(ERROR);
      assertThat(strangerError.get("code").asInt()).isEqualTo(-32602);
      assertThat(strangerError).isEqualTo(JSON.readTree(unknown.body()).get(ERROR));
    }

    @Test
    void a_task_persists_no_token() {
      String token = userToken("alice");
      String taskId = created(call(token, "remember"));
      JsonNode task = awaitTerminal(token, taskId);

      TaskRecord stored = store.get(taskId).orElseThrow();
      String text = stored.toString();

      assertThat(task.get(STATUS).asString()).isEqualTo("completed");
      // The record does hold the caller: its owner key and identity, with the snapshot claims.
      assertThat(stored.request().owner()).contains(ALICE);
      JsonNode identity = stored.request().attributes().get("identity");
      assertThat(identity.get("subject").asString()).isEqualTo(ALICE);
      assertThat(identity.get("claims").get("preferred_username").asString()).isEqualTo("alice");
      for (int start = 0; start + WINDOW <= token.length(); start++) {
        assertThat(text).doesNotContain(token.substring(start, start + WINDOW));
      }
    }
  }
}
