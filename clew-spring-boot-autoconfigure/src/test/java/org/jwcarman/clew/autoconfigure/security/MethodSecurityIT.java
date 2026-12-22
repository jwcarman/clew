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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Method security end to end: the starter with clew-oauth2's default chain, locally signed bearer
 * tokens, and tools guarded by {@code scope}-based {@code @PreAuthorize}. {@code identity-claims}
 * lists {@code scope}, so a task's rebuilt caller keeps its {@code SCOPE_} authorities.
 */
@SpringBootTest(
    classes = MethodSecurityIT.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      // application.properties excludes OAuth2 and Boot's security; this test is about them.
      "spring.autoconfigure.exclude=",
      "clew.oauth2.resource=" + MethodSecurityIT.RESOURCE,
      "clew.oauth2.authorization-servers=" + MethodSecurityIT.ISSUER,
      "clew.oauth2.identity-claims=scope",
      "clew.tasks.heartbeat-interval=100ms"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MethodSecurityIT {

  static final String RESOURCE = "https://mcp.example.com/mcp";
  static final String ISSUER = "https://issuer.example.com/realms/clew";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TASKS = "io.modelcontextprotocol/tasks";
  private static final String TOOLS_CALL = "tools/call";
  private static final String STATUS = "status";

  /** Only reached when a test fails: every wait ends as soon as what it waits for happens. */
  private static final Duration DEADLINE = Duration.ofSeconds(30);

  private static final Duration POLL_PAUSE = Duration.ofMillis(10);

  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");

  private static final KeyPair KEY = generate();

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
  static void replayKey(DynamicPropertyRegistry registry) {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    String encoded = Base64.getEncoder().encodeToString(key);
    registry.add("clew.encryption.active-key", () -> encoded);
  }

  @LocalServerPort private int port;

  private final HttpClient http = HttpClient.newHttpClient();

  @AfterEach
  void closeClient() {
    http.close();
  }

  /** The application: the starter, clew-oauth2, a decoder for the test key, and the tools. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EnableMethodSecurity
  static class App {

    @Bean
    JwtDecoder jwtDecoder() {
      return NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEY.getPublic()).build();
    }

    @Bean
    Reports reports() {
      return new Reports();
    }

    @Bean
    Tools tools(Reports reports) {
      return new Tools(reports);
    }
  }

  /** A downstream bean guarded by Spring's own proxy, which sees only the security context. */
  public static class Reports {
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public String forAdmins() {
      return "for admins";
    }
  }

  /** The tools under test. */
  public static class Tools {

    private final Reports reports;

    public Tools(Reports reports) {
      this.reports = reports;
    }

    @ClewTool(description = "For admins only")
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public String admin() {
      return "admin";
    }

    @ClewTool(description = "For everyone")
    public String hello() {
      return "hello";
    }

    @ClewTool(description = "Says, as a task for admins, who it runs as")
    @ClewTask
    @PreAuthorize("hasAuthority('SCOPE_admin')")
    public String audit(ClewToolContext ctx) {
      return ctx.step("audit", String.class, Tools::runningAs);
    }

    @ClewTool(description = "Asks a secured bean for a report, as a task")
    @ClewTask
    public String report(ClewToolContext ctx) {
      return ctx.step("report", String.class, reports::forAdmins);
    }

    @ClewTool(description = "Answers, as a task, only a caller named nobody")
    @ClewTask
    @PostAuthorize("returnObject == authentication.name")
    public String forNobody() {
      return "nobody";
    }

    private static String runningAs() {
      Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
      String token =
          authentication instanceof JwtAuthenticationToken jwt
              ? jwt.getToken().getTokenValue()
              : "no token";
      return authentication.getClass().getSimpleName()
          + " "
          + token
          + " "
          + authentication.getName()
          + " "
          + AuthorityUtils.authorityListToSet(authentication.getAuthorities()).stream()
              .sorted()
              .toList();
    }
  }

  // ------------------------------------------------------------------------------------------
  // Tokens and requests
  // ------------------------------------------------------------------------------------------

  private static String token(String scope) {
    Instant now = Instant.now();
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject("alice")
            .audience(List.of(RESOURCE))
            .issuedAt(now)
            .expiresAt(now.plus(Duration.ofMinutes(5)))
            .claim("scope", scope)
            .build();
    return NimbusJwtEncoder.withKeyPair(
            (RSAPublicKey) KEY.getPublic(), (RSAPrivateKey) KEY.getPrivate())
        .build()
        .encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
        .getTokenValue();
  }

  private HttpResponse<String> send(String token, String method, String name, ObjectNode params) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    ObjectNode capabilities = meta.putObject("io.modelcontextprotocol/clientCapabilities");
    capabilities.putObject("extensions").putObject(TASKS);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (name != null) {
      request.header("Mcp-Name", name);
    }
    try {
      return http.send(request.build(), BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private HttpResponse<String> call(String token, String tool) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    return send(token, TOOLS_CALL, tool, params);
  }

  private List<String> toolNames(String token) {
    List<String> names = new ArrayList<>();
    result(send(token, "tools/list", null, JSON.createObjectNode()))
        .get("tools")
        .forEach(tool -> names.add(tool.get("name").asString()));
    return names;
  }

  private JsonNode get(String token, String taskId) {
    ObjectNode params = JSON.createObjectNode();
    params.put("taskId", taskId);
    return result(send(token, "tasks/get", taskId, params));
  }

  /** Polls {@code tasks/get} until the task is terminal. */
  private JsonNode awaitTerminal(String token, String taskId) {
    return Awaitility.await()
        .atMost(DEADLINE)
        .pollInterval(POLL_PAUSE)
        .until(() -> get(token, taskId), task -> TERMINAL.contains(task.get(STATUS).asString()));
  }

  private static JsonNode message(HttpResponse<String> response) {
    return JSON.readTree(response.body());
  }

  private static JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode message = message(response);
    assertThat(message.has("error")).as(response.body()).isFalse();
    return message.get("result");
  }

  private static String text(JsonNode result) {
    return result.get("content").get(0).get("text").asString();
  }

  /** Runs {@code tool} as a task for {@code token} and returns the finished task. */
  private JsonNode runTask(String token, String tool) {
    JsonNode created = result(call(token, tool));
    assertThat(created.get("resultType").asString()).isEqualTo("task");
    return awaitTerminal(token, created.get("taskId").asString());
  }

  private static KeyPair generate() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Cannot generate a test key", e);
    }
  }

  // ------------------------------------------------------------------------------------------
  // Tests
  // ------------------------------------------------------------------------------------------

  @Nested
  class An_admin_token {

    private final String admin = token("read admin");

    @Test
    void lists_and_calls_the_admin_tool() {
      assertThat(toolNames(admin)).contains("admin", "hello", "audit", "report");
      assertThat(text(result(call(admin, "admin")))).isEqualTo("admin");
    }

    @Test
    void runs_a_task_as_its_rebuilt_jwt_caller() {
      JsonNode task = runTask(admin, "audit");

      assertThat(task.get(STATUS).asString()).as(task.toString()).isEqualTo("completed");
      assertThat(text(task.get("result")))
          .startsWith("JwtAuthenticationToken clew-rebuilt alice ")
          .contains("SCOPE_admin", "SCOPE_read");
    }

    @Test
    void a_task_whose_post_authorize_refuses_fails_forbidden() {
      JsonNode task = runTask(admin, "for_nobody");

      assertThat(task.get(STATUS).asString()).as(task.toString()).isEqualTo("failed");
      assertThat(task.get("error").get("code").asInt()).as(task.toString()).isEqualTo(-32001);
      assertThat(task.get("error").get("message").asString()).isEqualTo("Forbidden");
    }

    @Test
    void a_task_of_an_unannotated_tool_reaches_a_secured_bean_as_its_caller() {
      JsonNode task = runTask(admin, "report");

      assertThat(task.get(STATUS).asString()).as(task.toString()).isEqualTo("completed");
      assertThat(text(task.get("result"))).isEqualTo("for admins");
    }
  }

  @Nested
  class A_plain_token {

    private final String plain = token("read");

    @Test
    void sees_no_admin_tool() {
      assertThat(toolNames(plain)).contains("hello", "report").doesNotContain("admin", "audit");
    }

    @Test
    void gets_unknown_tool_when_calling_it() {
      HttpResponse<String> response = call(plain, "admin");
      HttpResponse<String> unknown = call(plain, "nimda");
      JsonNode error = message(response).get("error");

      // Status and body are those of a name that was never registered.
      assertThat(response.statusCode()).isEqualTo(unknown.statusCode());
      assertThat(response.body()).isEqualTo(unknown.body().replace("nimda", "admin"));
      assertThat(error.get("code").asInt()).isEqualTo(-32602);
      assertThat(error.get("message").asString()).isEqualTo("Unknown tool: admin");
    }

    @Test
    void a_task_refused_by_a_secured_bean_fails_forbidden() {
      JsonNode task = runTask(plain, "report");

      assertThat(task.get(STATUS).asString()).as(task.toString()).isEqualTo("failed");
      assertThat(task.get("error").get("code").asInt()).as(task.toString()).isEqualTo(-32001);
      assertThat(task.get("error").get("message").asString()).isEqualTo("Forbidden");
    }
  }
}
