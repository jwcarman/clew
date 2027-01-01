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

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls this app's own {@code /mcp} on a schedule, so the dashboard has traffic to show. Turned on
 * by {@code trailhead.traffic.enabled=true}; {@code trailhead.traffic.interval} (default 500ms)
 * sets the pace.
 *
 * <p>It starts with one call of each kind, so the dashboard soon shows them all, and then picks at
 * random. The mix is mostly successes, with each failure shape mixed in: an {@code isError} result,
 * the broken gauge's 1001, and an unknown tool's -32602. Every tenth tick starts a survey task, and
 * every third survey is of an unknown trail, whose task fails. In all, about one call in ten fails
 * on purpose.
 *
 * <p>Each of those first calls, and every other one after them, is made inside an MCP CLIENT span,
 * named and keyed as the conventions' client span is, whose context goes in {@code _meta}. So Tempo
 * shows both parents a request span can have: the client's span (with the HTTP span linked), or the
 * HTTP span. The client span records a failure by the same rules as the server's span.
 */
@Component
@ConditionalOnProperty("trailhead.traffic.enabled")
public class TrafficGenerator {

  private static final Logger LOG = LoggerFactory.getLogger(TrafficGenerator.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String META_PREFIX = "io.modelcontextprotocol/";
  private static final String TOOLS_CALL = "tools/call";
  private static final String RESOURCES_READ = "resources/read";
  private static final int SURVEY_EVERY = 10;
  private static final List<String> GAUGES = List.of("north-fork", "south-fork", "cedar-creek");
  private static final String UNKNOWN_TRAIL = "lost-canyon";
  private static final String TOOL_NAME = "gen_ai.tool.name";
  private static final String TRAIL_ID = "trailId";
  private static final String SURVEY_TRAIL = "survey_trail";
  private static final String ARGUMENTS = "arguments";
  private static final String TRIP_BRIEFING = "trip_briefing";
  private static final String PROMPT_NAME = "gen_ai.prompt.name";
  private static final String ERROR_TYPE = "error.type";
  private static final String STATUS_CODE = "rpc.status_code";

  /** The codes of a caller's own mistakes, which the conventions do not count as errors. */
  private static final Set<Integer> CALLER_ERRORS = Set.of(-32700, -32600, -32601, -32602, -32002);

  private final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private final SecureRandom random = new SecureRandom();
  private final AtomicInteger port = new AtomicInteger();
  private final AtomicLong ticks = new AtomicLong();
  private final Tracer tracer;
  private final Propagator propagator;
  private final List<Weighted> mix;

  /**
   * One request: its method, the name its {@code Mcp-Name} header mirrors, its params, and the
   * attributes its client span carries for its target.
   */
  private record Call(
      String method, String name, ObjectNode params, Map<String, String> attributes) {

    /** As the server names its span: the method and the tool or prompt, else the method. */
    String spanName() {
      String target = attributes.getOrDefault(TOOL_NAME, attributes.get(PROMPT_NAME));
      return target == null ? method : method + " " + target;
    }
  }

  /** The HTTP status and the JSON-RPC message of a reply. */
  private record Reply(int status, JsonNode message) {}

  private record Weighted(int weight, Supplier<Call> call) {}

  /**
   * Marks a client span ERROR. Never thrown, so it has no stack trace; a null message leaves the
   * status without a description.
   */
  private static final class CallFailed extends RuntimeException {

    private static final long serialVersionUID = 1L;

    CallFailed(String message) {
      super(message, null, false, false);
    }
  }

  public TrafficGenerator(Tracer tracer, Propagator propagator) {
    this.tracer = tracer;
    this.propagator = propagator;
    this.mix =
        List.of(
            new Weighted(28, () -> tool("check_conditions", TRAIL_ID, anyTrail())),
            new Weighted(28, () -> tool("read_gauge", "gaugeId", pick(GAUGES))),
            new Weighted(6, () -> tool("check_conditions", TRAIL_ID, UNKNOWN_TRAIL)),
            new Weighted(6, () -> tool("read_gauge", "gaugeId", ConditionTools.BROKEN_GAUGE)),
            new Weighted(4, () -> tool("summon_helicopter", TRAIL_ID, anyTrail())),
            new Weighted(8, () -> tool("plan_route", TRAIL_ID, anyTrail())),
            new Weighted(6, this::briefing),
            new Weighted(5, this::completion),
            new Weighted(5, () -> read("trailhead://notices")),
            new Weighted(4, () -> read("trailhead://trails/" + anyTrail())));
  }

  /** The server's port is known only once it has started, so ticks wait for it. */
  @EventListener
  void onStarted(WebServerInitializedEvent event) {
    port.set(event.getWebServer().getPort());
  }

  @Scheduled(fixedRateString = "${trailhead.traffic.interval:500ms}")
  void tick() {
    if (port.get() == 0) {
      return;
    }
    long n = ticks.incrementAndGet();
    boolean opening = n <= mix.size();
    Call call = opening ? mix.get((int) n - 1).call().get() : next(n);
    try {
      if (opening || n % 2 == 0) {
        sendInClientSpan(call, n);
      } else {
        send(call, n, JSON.createObjectNode());
      }
    } catch (IOException e) {
      LOG.warn("Traffic request {} failed: {}", call.method(), e.getMessage());
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Sends a request inside an MCP client span, named and keyed as the conventions' client span is,
   * and puts the span's context in {@code _meta}: the server's span becomes its child.
   */
  private void sendInClientSpan(Call call, long requestId)
      throws IOException, InterruptedException {
    Span span =
        tracer
            .spanBuilder()
            .name(call.spanName())
            .kind(Span.Kind.CLIENT)
            .tag("mcp.method.name", call.method())
            .tag("jsonrpc.request.id", Long.toString(requestId))
            .tag("mcp.protocol.version", ProtocolVersion.CURRENT)
            .tag("network.transport", "tcp")
            .tag("network.protocol.name", "http")
            .tag("network.protocol.version", "1.1")
            .tag("server.address", "localhost")
            .tag("server.port", port.get())
            .start();
    call.attributes().forEach(span::tag);
    try {
      ObjectNode traceContext = JSON.createObjectNode();
      propagator.inject(span.context(), traceContext, ObjectNode::put);
      recordOutcome(span, send(call, requestId, traceContext));
    } catch (IOException e) {
      span.tag(ERROR_TYPE, e.getClass().getCanonicalName());
      span.error(e);
      throw e;
    } finally {
      span.end();
    }
  }

  /**
   * Records how the call ended by the server's rules: a JSON-RPC error code is always {@code
   * rpc.status_code}, and an error (the caller's own mistakes are not) with the code as {@code
   * error.type}; an {@code isError} result is {@code _OTHER}; an HTTP failure with no JSON-RPC
   * error is its status. A success records nothing.
   */
  private static void recordOutcome(Span span, Reply reply) {
    JsonNode error = reply.message().path("error");
    if (error.isObject()) {
      String code = Integer.toString(error.path("code").asInt());
      span.tag(STATUS_CODE, code);
      if (!CALLER_ERRORS.contains(error.path("code").asInt())) {
        span.tag(ERROR_TYPE, code);
        span.error(new CallFailed(error.path("message").asString()));
      }
    } else if (reply.message().path("result").path("isError").asBoolean()) {
      span.tag(ERROR_TYPE, "_OTHER");
      span.error(new CallFailed(null));
    } else if (reply.status() >= 400) {
      span.tag(ERROR_TYPE, Integer.toString(reply.status()));
      span.error(new CallFailed(null));
    }
  }

  /**
   * Sends the headers and {@code _meta} a client must, as the tests' {@code McpTestClient} does.
   */
  private Reply send(Call call, long requestId, ObjectNode traceContext)
      throws IOException, InterruptedException {
    ObjectNode params = call.params();
    ObjectNode meta = params.withObjectProperty("_meta");
    meta.setAll(traceContext);
    meta.put(META_PREFIX + "protocolVersion", ProtocolVersion.CURRENT);
    ObjectNode capabilities = meta.putObject(META_PREFIX + "clientCapabilities");
    capabilities.putObject("elicitation");
    capabilities.putObject("extensions").putObject(META_PREFIX + "tasks");
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", requestId);
    body.put("method", call.method());
    body.set("params", params);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port.get() + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", call.method())
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (call.name() != null) {
      request.header("Mcp-Name", call.name());
    }
    HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
    LOG.debug("{} {}: HTTP {}", call.method(), call.name(), response.statusCode());
    return new Reply(response.statusCode(), message(response));
  }

  /** The JSON-RPC message: the body, or the last {@code data:} event of a stream. */
  private static JsonNode message(HttpResponse<String> response) {
    String text = response.body();
    if (response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream")) {
      text =
          text.lines()
              .filter(line -> line.startsWith("data:"))
              .reduce((first, second) -> second)
              .map(line -> line.substring("data:".length()))
              .orElse("");
    }
    try {
      return JSON.readTree(text);
    } catch (JacksonException _) {
      return MissingNode.getInstance();
    }
  }

  private Call next(long tick) {
    return tick % SURVEY_EVERY == 0 ? survey(tick) : choose();
  }

  private Call choose() {
    int roll = random.nextInt(mix.stream().mapToInt(Weighted::weight).sum());
    for (Weighted weighted : mix) {
      roll -= weighted.weight();
      if (roll < 0) {
        return weighted.call().get();
      }
    }
    throw new IllegalStateException("The weights cover every roll");
  }

  /** Every third survey is of a trail that does not exist, so its task fails. */
  private Call survey(long tick) {
    String trailId = tick % (SURVEY_EVERY * 3) == 0 ? UNKNOWN_TRAIL : anyTrail();
    ObjectNode params = JSON.createObjectNode();
    params.put("name", SURVEY_TRAIL);
    params.putObject(ARGUMENTS).put(TRAIL_ID, trailId).put("checkpoints", 3);
    return new Call(TOOLS_CALL, SURVEY_TRAIL, params, toolAttributes(SURVEY_TRAIL));
  }

  private static Map<String, String> toolAttributes(String tool) {
    return Map.of(TOOL_NAME, tool, "gen_ai.operation.name", "execute_tool");
  }

  private static Call tool(String tool, String argument, String value) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    params.putObject(ARGUMENTS).put(argument, value);
    return new Call(TOOLS_CALL, tool, params, toolAttributes(tool));
  }

  private Call briefing() {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", TRIP_BRIEFING);
    params.putObject(ARGUMENTS).put(TRAIL_ID, anyTrail());
    return new Call("prompts/get", TRIP_BRIEFING, params, Map.of(PROMPT_NAME, TRIP_BRIEFING));
  }

  private Call completion() {
    ObjectNode params = JSON.createObjectNode();
    params.putObject("ref").put("type", "ref/prompt").put("name", TRIP_BRIEFING);
    params.putObject("argument").put("name", TRAIL_ID).put("value", anyTrail().substring(0, 1));
    return new Call("completion/complete", null, params, Map.of(PROMPT_NAME, TRIP_BRIEFING));
  }

  private static Call read(String uri) {
    ObjectNode params = JSON.createObjectNode();
    params.put("uri", uri);
    return new Call(RESOURCES_READ, uri, params, Map.of("mcp.resource.uri", uri));
  }

  private String anyTrail() {
    return pick(Trails.all()).id();
  }

  private <T> T pick(List<T> values) {
    return values.get(random.nextInt(values.size()));
  }
}
