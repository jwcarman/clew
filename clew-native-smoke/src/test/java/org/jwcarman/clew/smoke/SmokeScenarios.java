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

package org.jwcarman.clew.smoke;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The smoke checks, run by {@link JvmSmokeIT} against the app on the JVM and by {@link
 * NativeSmokeIT} against a native image. Plain JDK HTTP, so nothing here depends on how the server
 * was started.
 *
 * @param mcp the MCP endpoint, such as {@code http://127.0.0.1:8093/mcp}
 * @param bearerFor signs a token whose {@code scope} is the argument (space-separated)
 * @param store the task store the app runs with: {@code memory}, {@code jdbc} or {@code redis}
 */
record SmokeScenarios(URI mcp, Function<String, String> bearerFor, String store) {

  /** The resource identifier tokens are issued for (application.properties). */
  static final String RESOURCE = "https://smoke.example.com/mcp";

  static final String ISSUER = "https://issuer.example.com";

  /** The subject every token is issued to. */
  static final String SUBJECT = "smoke-tester";

  static final String READ = "smoke:read";
  static final String READ_WRITE = "smoke:read smoke:write";

  /** What clew refuses an answer outside the form's bounds with (copied from JvmSmokeIT). */
  static final String INVALID_ANSWER = "Invalid input response 'answer'";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PROTOCOL_VERSION = "2026-07-28";
  private static final String META_PREFIX = "io.modelcontextprotocol/";
  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");
  private static final String TOOLS_CALL = "tools/call";
  private static final String RESULT_TYPE = "resultType";
  private static final String STATUS = "status";
  private static final String CODE = "code";
  private static final String MESSAGE = "message";
  private static final String NICKNAME = "nickname";

  /**
   * Signs tokens with {@code key}: RS256 with the JDK's own {@link Signature}, for {@link
   * #RESOURCE}, valid for five minutes.
   */
  static Function<String, String> signer(RSAPrivateKey key) {
    Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
    return scope -> {
      long now = Instant.now().getEpochSecond();
      ObjectNode claims = JSON.createObjectNode();
      claims.put("iss", ISSUER);
      claims.put("sub", SUBJECT);
      claims.put("aud", RESOURCE);
      claims.put("iat", now);
      claims.put("exp", now + Duration.ofMinutes(5).toSeconds());
      claims.put("scope", scope);
      String signed =
          base64.encodeToString(bytes("{\"alg\":\"RS256\",\"typ\":\"JWT\"}"))
              + "."
              + base64.encodeToString(bytes(JSON.writeValueAsString(claims)));
      try {
        Signature rsa = Signature.getInstance("SHA256withRSA");
        rsa.initSign(key);
        rsa.update(bytes(signed));
        return signed + "." + base64.encodeToString(rsa.sign());
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException("Cannot sign a test token", e);
      }
    };
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  // ------------------------------------------------------------------------------------------
  // Scenarios
  // ------------------------------------------------------------------------------------------

  void assertUnauthenticatedCallsGet401WithResourceMetadata() {
    HttpResponse<String> response = post(null, "tools/list", null, JSON.createObjectNode());

    assertThat(response.statusCode()).as(response.body()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValueSatisfying(challenge ->
            assertThat(challenge)
                .contains(
                    "resource_metadata=\"https://smoke.example.com/.well-known/oauth-protected-resource/mcp\""));
    HttpResponse<String> metadata = get(mcp.resolve("/.well-known/oauth-protected-resource/mcp"));
    assertThat(metadata.statusCode()).as(metadata.body()).isEqualTo(200);
    JsonNode document = JSON.readTree(metadata.body());
    assertThat(document.path("resource").asString()).isEqualTo(RESOURCE);
    assertThat(document.path("authorization_servers").path(0).asString()).isEqualTo(ISSUER);
  }

  void assertATaskWithStepsCompletes() {
    JsonNode created = result(callTool(READ, "tally", Map.of("count", 3)));
    assertThat(created.path(RESULT_TYPE).asString()).as(created.toString()).isEqualTo("task");

    JsonNode task = awaitTask(READ, created.path("taskId").asString());

    assertThat(task.path(STATUS).asString()).as(task.toString()).isEqualTo("completed");
    assertThat(text(task.path("result"))).isEqualTo("receipt T-3 total 60 from R-1,R-2,R-3");
  }

  void assertAnElicitationRoundTrips() {
    JsonNode asked = result(callTool(READ, "ask", Map.of()));
    assertThat(asked.path(RESULT_TYPE).asString()).as(asked.toString()).isEqualTo("input_required");
    JsonNode form =
        asked.path("inputRequests").path("answer").path("params").path("requestedSchema");
    assertThat(strings(form.path("properties").path("mood").path("enum")))
        .as(form.toString())
        .containsExactly("CALM", "BUSY");
    assertThat(form.path("properties").path("name").path("title").asString())
        .isEqualTo("Your name");
    assertThat(form.path("properties").path(NICKNAME).path("maxLength").asInt()).isEqualTo(8);

    JsonNode answered =
        result(
            answer(
                asked.path("requestState").asString(),
                Map.of("mood", "BUSY", "name", "Ada", NICKNAME, "ada")));

    assertThat(text(answered)).isEqualTo("mood BUSY name Ada nickname ada");
  }

  void assertAnInvalidElicitationAnswerIsRefused() {
    JsonNode asked = result(callTool(READ, "ask", Map.of()));

    JsonNode error =
        error(
            answer(
                asked.path("requestState").asString(),
                Map.of("mood", "CALM", "name", "Ada", NICKNAME, "ninechars")));

    assertThat(error.path(CODE).asInt()).as(error.toString()).isEqualTo(-32602);
    assertThat(error.path(MESSAGE).asString()).isEqualTo(INVALID_ANSWER);
  }

  void assertAnnotationKeywordsValidateAndAppearInTheSchema() {
    JsonNode schema = tool(READ, "check_in").path("inputSchema");
    JsonNode properties = schema.path("properties");
    assertThat(properties.path("code").path("pattern").asString())
        .as(schema.toString())
        .contains("[a-z]+");
    assertThat(properties.path("label").path("maxLength").asInt()).isEqualTo(8);
    assertThat(strings(schema.path("required"))).contains("code", "label").doesNotContain("note");
    assertThat(properties.path("note").toString()).contains("null");

    JsonNode passed = result(callTool(READ, "check_in", Map.of("code", "ABC", "label", "desk")));
    assertThat(text(passed)).isEqualTo("checked in ABC as desk (null)");
    // An argument outside the schema is a tool error (isError), not a JSON-RPC error.
    JsonNode refused = result(callTool(READ, "check_in", Map.of("code", "ab1", "label", "desk")));
    assertThat(refused.path("isError").asBoolean()).as(refused.toString()).isTrue();
    assertThat(refused.path("content").path(0).path("text").asString())
        .startsWith("/code: does not match the regex pattern");
  }

  void assertATranslatedErrorCarriesItsData() {
    JsonNode error = error(callTool(READ, "refuse", Map.of()));

    assertThat(error.path(CODE).asInt()).as(error.toString()).isEqualTo(SmokeErrors.REFUSED);
    assertThat(error.path(MESSAGE).asString()).isEqualTo("Refused");
    assertThat(error.path("data").path("reason").asString()).isEqualTo("smoke");
    assertThat(error.path("data").path("detail").asString()).isEqualTo("not today");
  }

  void assertAnInheritedGenericToolBinds() {
    JsonNode filed =
        result(callTool(READ, "catalog", Map.of("item", Map.of("id", "E-9", "total", 9))));

    JsonNode entry = filed.path("structuredContent");
    assertThat(entry.path("id").asString()).as(filed.toString()).isEqualTo("E-9");
    assertThat(entry.path("total").asInt()).isEqualTo(9);
  }

  void assertATemplatePromptRenders() {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", "greeting");
    params.putObject("arguments").put("name", "Ada");

    JsonNode prompt = result(post(bearerFor.apply(READ), "prompts/get", "greeting", params));

    assertThat(prompt.path("messages").path(0).path("content").path("text").asString())
        .as(prompt.toString())
        .isEqualTo("Hello, Ada! The smoke has cleared.\n");
  }

  void assertToolsListHasGeneratedSchemas() {
    JsonNode properties = tool(READ, "tally").path("inputSchema").path("properties");

    assertThat(properties.isEmpty()).as(properties.toString()).isFalse();
    assertThat(properties.path("count").path("type").asString()).isEqualTo("integer");
  }

  void assertAListShowsOnlyWhatTheTokenPermits() {
    assertThat(toolNames(READ))
        .contains("read_note", "sign", "whoami")
        .doesNotContain("write_note", "audit_log", "seal");
  }

  void assertAJsr250ToolIsRefusedAtCallTime() {
    assertRefused("audit_log", Map.of(), "the audit log");
  }

  void assertAPreAuthorizeToolIsRefusedAtCallTime() {
    assertRefused("write_note", Map.of("text", "hi"), "wrote hi");
  }

  void assertAnInterfaceMethodsGuardRefusesAtCallTime() {
    assertRefused("purge_archive", Map.of(), "archive purged");
  }

  void assertASuperInterfaceMethodsGuardRefusesAtCallTime() {
    assertRefused("close_ledger", Map.of(), "ledger closed");
  }

  void assertASuperclassMethodsGuardRefusesAtCallTime() {
    assertRefused("wipe_cache", Map.of(), "cache wiped");
  }

  void assertAClassLevelGuardRefusesAtCallTime() {
    assertRefused("export_audit", Map.of(), "audit exported");
  }

  void assertASuperclassClassLevelGuardRefusesAtCallTime() {
    assertRefused("export_report", Map.of(), "report exported");
  }

  void assertAMetaAnnotationGuardRefusesAtCallTime() {
    assertRefused("shred_note", Map.of(), "note shredded");
  }

  /**
   * A call that method security refuses without looking at the arguments: clew answers as if the
   * tool did not exist (ToolHandlers' call admission), so the refusal is {@code -32602 Unknown
   * tool}, not {@code -32001}, and the tool's own output never appears.
   */
  private void assertRefused(String name, Map<String, Object> arguments, String output) {
    HttpResponse<String> response = callTool(READ, name, arguments);

    assertThat(response.body()).doesNotContain(output);
    JsonNode refused = error(response);
    assertThat(refused.path(CODE).asInt()).as(refused.toString()).isEqualTo(-32602);
    assertThat(refused.path(MESSAGE).asString()).isEqualTo("Unknown tool: " + name);
  }

  void assertABeanReferenceIsEvaluated() {
    JsonNode wrote = result(callTool(READ_WRITE, "write_note", Map.of("text", "hi")));

    assertThat(text(wrote)).isEqualTo("wrote hi");
  }

  void assertAnArgumentDependentCheckRefusesAnotherSigner() {
    assertThat(text(result(callTool(READ, "sign", Map.of("signer", SUBJECT)))))
        .isEqualTo("signed by " + SUBJECT);

    JsonNode refused = error(callTool(READ, "sign", Map.of("signer", "mallory")));

    assertThat(refused.path(CODE).asInt()).as(refused.toString()).isEqualTo(-32001);
  }

  void assertPostAuthorizeReadsTheReturnedValue() {
    assertThat(text(result(callTool(READ, "whoami", Map.of())))).isEqualTo(SUBJECT);
  }

  void assertATaskRunRebuildsTheJwtCaller() {
    JsonNode created = result(callTool(READ_WRITE, "seal", Map.of()));
    assertThat(created.path(RESULT_TYPE).asString()).as(created.toString()).isEqualTo("task");

    JsonNode task = awaitTask(READ_WRITE, created.path("taskId").asString());

    assertThat(task.path(STATUS).asString()).as(task.toString()).isEqualTo("completed");
    assertThat(text(task.path("result")))
        .startsWith("sealed by " + SUBJECT + " with ")
        .contains("PERM_smoke:read", "PERM_smoke:write")
        .doesNotContain("SCOPE_");
  }

  void assertHealthReportsTheStore() {
    JsonNode health = actuator("/actuator/health");

    JsonNode store = health.path("components").path("clewTaskStore");
    assertThat(store.path(STATUS).asString()).as(health.toString()).isEqualTo("UP");
    assertThat(store.path("details").path("store").asString()).isEqualTo(this.store);
  }

  void assertInfoHasClewCounts() {
    JsonNode info = actuator("/actuator/info");

    JsonNode clew = info.path("clew");
    assertThat(clew.path("protocolVersion").asString())
        .as(info.toString())
        .isEqualTo(PROTOCOL_VERSION);
    assertThat(clew.path("server").path("name").asString()).isEqualTo("clew-native-smoke");
    // Every tool, so more than a read-only token is shown: its list hides the guarded ones.
    assertThat(clew.path("tools").asInt()).isGreaterThan(toolNames(READ).size());
    assertThat(clew.path("prompts").asInt()).isEqualTo(1);
    assertThat(clew.path("taskTools").asInt()).isPositive();
    assertThat(clew.path("transport").asString()).isEqualTo("Streamable HTTP at /mcp");
    assertThat(clew.path("auth").asString()).isEqualTo("oauth2");
    assertThat(clew.path("tasks").path("store").asString()).isEqualTo(store);
    // Counts, never names.
    assertThat(info.toString()).doesNotContain("check_in", "write_note", "greeting");
  }

  void assertACallRecordsAnObservationMetric() {
    result(callTool(READ, "whoami", Map.of()));

    JsonNode metric = actuator("/actuator/metrics/mcp.server.operation.duration");

    assertThat(metric.path("name").asString())
        .as(metric.toString())
        .isEqualTo("mcp.server.operation.duration");
    assertThat(metric.path("baseUnit").asString()).isEqualTo("seconds");
    JsonNode count = MissingNode.getInstance();
    for (JsonNode measurement : metric.path("measurements")) {
      if ("COUNT".equals(measurement.path("statistic").asString())) {
        count = measurement;
      }
    }
    assertThat(count.path("value").asDouble()).as(metric.toString()).isPositive();
  }

  void assertACallIsAudited() {
    JsonNode passed =
        result(callTool(READ, "check_in", Map.of("code", "AUDIT", "label", "hush1234")));
    assertThat(text(passed)).isEqualTo("checked in AUDIT as hush1234 (null)");

    JsonNode audit = actuator("/actuator/auditevents?type=MCP_TOOL_CALL&principal=" + SUBJECT);

    List<JsonNode> checkIns = new ArrayList<>();
    for (JsonNode event : audit.path("events")) {
      if ("check_in".equals(event.path("data").path("name").asString())) {
        checkIns.add(event);
      }
    }
    assertThat(checkIns).as(audit.toString()).isNotEmpty();
    JsonNode event = checkIns.getLast();
    assertThat(event.path("type").asString()).isEqualTo("MCP_TOOL_CALL");
    assertThat(event.path("principal").asString()).isEqualTo(SUBJECT);
    assertThat(event.path("data").path("outcome").asString()).isEqualTo("success");
    assertThat(event.path("data").path("issuer").asString()).isEqualTo(ISSUER);
    // No argument value is ever audited.
    assertThat(audit.toString()).doesNotContain("hush1234", "AUDIT");
  }

  // ------------------------------------------------------------------------------------------
  // Requests
  // ------------------------------------------------------------------------------------------

  private HttpResponse<String> callTool(String scope, String tool, Map<String, Object> arguments) {
    return post(bearerFor.apply(scope), TOOLS_CALL, tool, toolParams(tool, arguments));
  }

  private HttpResponse<String> answer(String requestState, Map<String, Object> content) {
    ObjectNode params = toolParams("ask", Map.of());
    params.put("requestState", requestState);
    ObjectNode response = params.putObject("inputResponses").putObject("answer");
    response.put("action", "accept");
    response.set("content", JSON.valueToTree(content));
    return post(bearerFor.apply(READ), TOOLS_CALL, "ask", params);
  }

  private static ObjectNode toolParams(String tool, Map<String, Object> arguments) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", JSON.valueToTree(arguments));
    return params;
  }

  /** GETs an Actuator endpoint with a token, as every endpoint but the metadata needs one. */
  private JsonNode actuator(String path) {
    HttpRequest request =
        HttpRequest.newBuilder(mcp.resolve(path))
            .header("Authorization", "Bearer " + bearerFor.apply(READ))
            .GET()
            .build();
    HttpResponse<String> response = send(request);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  private JsonNode tool(String scope, String name) {
    for (JsonNode tool : tools(scope)) {
      if (name.equals(tool.path("name").asString())) {
        return tool;
      }
    }
    return MissingNode.getInstance();
  }

  private List<String> toolNames(String scope) {
    List<String> names = new ArrayList<>();
    tools(scope).forEach(tool -> names.add(tool.path("name").asString()));
    return names;
  }

  private JsonNode tools(String scope) {
    return result(post(bearerFor.apply(scope), "tools/list", null, JSON.createObjectNode()))
        .path("tools");
  }

  /** Polls {@code tasks/get} every 100 ms, for at most 10 seconds, until the task is terminal. */
  private JsonNode awaitTask(String scope, String taskId) {
    return await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> getTask(scope, taskId), task -> TERMINAL.contains(task.path(STATUS).asString()));
  }

  private JsonNode getTask(String scope, String taskId) {
    ObjectNode params = JSON.createObjectNode();
    params.put("taskId", taskId);
    return result(post(bearerFor.apply(scope), "tasks/get", taskId, params));
  }

  private HttpResponse<String> post(String bearer, String method, String name, ObjectNode params) {
    ObjectNode sent = params.deepCopy();
    ObjectNode meta = sent.putObject("_meta");
    meta.put(META_PREFIX + "protocolVersion", PROTOCOL_VERSION);
    ObjectNode capabilities = meta.putObject(META_PREFIX + "clientCapabilities");
    capabilities.putObject("elicitation");
    capabilities.putObject("extensions").putObject(META_PREFIX + "tasks");
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", sent);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(mcp)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", PROTOCOL_VERSION)
            .header("Mcp-Method", method)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (name != null) {
      request.header("Mcp-Name", name);
    }
    if (bearer != null) {
      request.header("Authorization", "Bearer " + bearer);
    }
    return send(request.build());
  }

  private static HttpResponse<String> get(URI uri) {
    return send(HttpRequest.newBuilder(uri).GET().build());
  }

  private static HttpResponse<String> send(HttpRequest request) {
    try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      return http.send(request, BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode message(HttpResponse<String> response) {
    String body = response.body();
    String contentType = response.headers().firstValue("Content-Type").orElse("");
    if (contentType.startsWith("text/event-stream")) {
      String data = "";
      for (String line : body.split("\n")) {
        if (line.startsWith("data:")) {
          data = line.substring("data:".length()).strip();
        }
      }
      body = data;
    }
    return JSON.readTree(body);
  }

  private static JsonNode result(HttpResponse<String> response) {
    JsonNode message = message(response);
    assertThat(message.has("error")).as(response.body()).isFalse();
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return message.path("result");
  }

  private static JsonNode error(HttpResponse<String> response) {
    JsonNode message = message(response);
    assertThat(message.has("error")).as(response.body()).isTrue();
    return message.path("error");
  }

  private static String text(JsonNode result) {
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
    return result.path("content").path(0).path("text").asString();
  }

  private static List<String> strings(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asString()));
    return values;
  }
}
