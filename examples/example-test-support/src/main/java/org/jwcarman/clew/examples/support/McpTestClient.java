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

package org.jwcarman.clew.examples.support;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * A minimal MCP client over Streamable HTTP, for the examples' tests: one JSON-RPC request per
 * call, with the headers and {@code _meta} the protocol requires. It declares the elicitation and
 * tasks capabilities, so a server may ask for input and run a tool as a task; {@link #withApps()}
 * gives a client that declares the MCP Apps extension too, as a host that renders views does.
 */
public final class McpTestClient {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TASKS = "io.modelcontextprotocol/tasks";
  private static final String APPS = "io.modelcontextprotocol/ui";
  private static final String APP_MIME_TYPE = "text/html;profile=mcp-app";
  private static final String META_PREFIX = "io.modelcontextprotocol/";
  private static final String DATA = "data:";
  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");
  private static final Duration TASK_DEADLINE = Duration.ofSeconds(30);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

  private final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private final URI endpoint;
  private final String authorization;
  private final boolean declaresApps;
  private final String origin;

  /** Creates a client for the MCP endpoint, such as {@code http://localhost:8093/mcp}. */
  public McpTestClient(URI endpoint) {
    this(endpoint, null, false, null);
  }

  private McpTestClient(URI endpoint, String authorization, boolean declaresApps, String origin) {
    this.endpoint = endpoint;
    this.authorization = authorization;
    this.declaresApps = declaresApps;
    this.origin = origin;
  }

  /** Returns a client for the same endpoint that sends {@code Authorization: Bearer token}. */
  public McpTestClient withBearer(String token) {
    return new McpTestClient(endpoint, "Bearer " + token, declaresApps, origin);
  }

  /** Returns a client for the same endpoint that authenticates with HTTP Basic. */
  public McpTestClient withBasicAuth(String user, String password) {
    String credentials =
        Base64.getEncoder()
            .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    return new McpTestClient(endpoint, "Basic " + credentials, declaresApps, origin);
  }

  /**
   * Returns a client for the same endpoint that sends {@code Origin: origin} on every request, as a
   * browser does for a page served from {@code origin}.
   */
  public McpTestClient withOrigin(String origin) {
    return new McpTestClient(endpoint, authorization, declaresApps, origin);
  }

  /**
   * Returns a client for the same endpoint that also declares the MCP Apps extension, {@code
   * io.modelcontextprotocol/ui} with {@code mimeTypes ["text/html;profile=mcp-app"]}, on every
   * request: a client that renders views.
   */
  public McpTestClient withApps() {
    return new McpTestClient(endpoint, authorization, true, origin);
  }

  /**
   * Sends one request. {@code Mcp-Method} is set from {@code method} and {@code Mcp-Name} from
   * {@code name}, which the protocol mirrors from {@code params} ({@code name}, {@code uri} or
   * {@code taskId}); pass {@code null} for a method that has none, such as {@code server/discover}.
   * The request's {@code _meta} carries the protocol version and the client's capabilities, added
   * to any {@code _meta} already in {@code params}.
   */
  public McpResponse send(String method, String name, ObjectNode params) {
    return read(execute(request(method, name, params), BodyHandlers.ofString()));
  }

  /**
   * Sends one request, as {@link #send} does, and returns the messages of its event stream as they
   * come. Reading waits for the next message; closing the stream closes the response.
   */
  public Stream<JsonNode> stream(String method, String name, ObjectNode params) {
    return execute(request(method, name, params), BodyHandlers.ofLines())
        .body()
        .filter(line -> line.startsWith(DATA))
        .map(line -> parse(line.substring(DATA.length())));
  }

  private HttpRequest request(String method, String name, ObjectNode params) {
    ObjectNode capabilities = JSON.createObjectNode();
    capabilities.putObject("elicitation");
    ObjectNode extensions = capabilities.putObject("extensions");
    extensions.putObject(TASKS);
    if (declaresApps) {
      extensions.putObject(APPS).putArray("mimeTypes").add(APP_MIME_TYPE);
    }
    // A copy, so the caller's params are left as they were.
    ObjectNode sent = params.deepCopy();
    // Merged into any _meta the caller sent, such as a traceparent, rather than replacing it.
    ObjectNode meta = sent.withObjectProperty("_meta");
    meta.put(META_PREFIX + "protocolVersion", ProtocolVersion.CURRENT);
    meta.set(META_PREFIX + "clientCapabilities", capabilities);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", sent);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(endpoint)
            // A server that never answers fails the test, rather than hang it.
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (name != null) {
      request.header("Mcp-Name", name);
    }
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    if (origin != null) {
      request.header("Origin", origin);
    }
    return request.build();
  }

  /** Sends {@code server/discover}. */
  public McpResponse discover() {
    return send("server/discover", null, JSON.createObjectNode());
  }

  /** Sends {@code resources/read} for {@code uri}. */
  public McpResponse readResource(String uri) {
    return send("resources/read", uri, uriParams(uri));
  }

  /** Sends {@code skills/list}. */
  public McpResponse listSkills() {
    return send("skills/list", null, JSON.createObjectNode());
  }

  /**
   * Sends {@code skills/get} for the skill whose {@code SKILL.md} is at {@code uri}, with no {@code
   * Mcp-Name}: the protocol mirrors none for it.
   */
  public McpResponse getSkill(String uri) {
    return send("skills/get", null, uriParams(uri));
  }

  /**
   * Sends {@code resources/directory/read} for the folder at {@code uri}, with no {@code Mcp-Name}:
   * the protocol mirrors none for it.
   */
  public McpResponse readDirectory(String uri) {
    return send("resources/directory/read", null, uriParams(uri));
  }

  private static ObjectNode uriParams(String uri) {
    ObjectNode params = JSON.createObjectNode();
    params.put("uri", uri);
    return params;
  }

  /** Sends {@code prompts/get} for {@code prompt} with {@code arguments}. */
  public McpResponse getPrompt(String prompt, Map<String, Object> arguments) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", prompt);
    params.set("arguments", JSON.valueToTree(arguments));
    return send("prompts/get", prompt, params);
  }

  /** Sends {@code tools/call} for {@code tool} with {@code arguments}. */
  public McpResponse callTool(String tool, Map<String, Object> arguments) {
    return send("tools/call", tool, toolParams(tool, arguments));
  }

  /**
   * Sends {@code tools/call} again, with the {@code requestState} an {@code input_required} reply
   * carried and the user's {@code inputResponses}, keyed by the names of its input requests.
   */
  public McpResponse callTool(
      String tool,
      Map<String, Object> arguments,
      String requestState,
      Map<String, Object> inputResponses) {
    ObjectNode params = toolParams(tool, arguments);
    params.put("requestState", requestState);
    params.set("inputResponses", JSON.valueToTree(inputResponses));
    return send("tools/call", tool, params);
  }

  private static ObjectNode toolParams(String tool, Map<String, Object> arguments) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", JSON.valueToTree(arguments));
    return params;
  }

  /**
   * Polls {@code tasks/get} until the task is completed, failed or cancelled, and returns it: its
   * {@code status}, and for a completed task its {@code result}. Waits at most 30 seconds.
   */
  public JsonNode awaitTask(String taskId) {
    return await()
        .atMost(TASK_DEADLINE)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> getTask(taskId), task -> TERMINAL.contains(task.path("status").asString()));
  }

  private JsonNode getTask(String taskId) {
    ObjectNode params = JSON.createObjectNode();
    params.put("taskId", taskId);
    return send("tasks/get", taskId, params).result();
  }

  private <T> HttpResponse<T> execute(HttpRequest request, BodyHandler<T> handler) {
    try {
      return http.send(request, handler);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static McpResponse read(HttpResponse<String> response) {
    String contentType = response.headers().firstValue("Content-Type").orElse("");
    String text =
        contentType.startsWith("text/event-stream") ? lastEvent(response.body()) : response.body();
    return new McpResponse(response.statusCode(), response.headers(), parse(text));
  }

  /** The data of the last {@code data:} line of an event stream. */
  private static String lastEvent(String stream) {
    String data = "";
    for (String line : stream.split("\n")) {
      if (line.startsWith(DATA)) {
        data = line.substring(DATA.length()).strip();
      }
    }
    return data;
  }

  private static JsonNode parse(String text) {
    if (text.isBlank()) {
      return MissingNode.getInstance();
    }
    try {
      return JSON.readTree(text);
    } catch (JacksonException _) {
      return StringNode.valueOf(text);
    }
  }
}
