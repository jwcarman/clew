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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls this app's own {@code /mcp} on a schedule, so the dashboard has traffic to show. Turned on
 * by {@code trailhead.traffic.enabled=true}; {@code trailhead.traffic.interval} (default 500ms)
 * sets the pace.
 *
 * <p>The mix is mostly successes, with each failure shape mixed in: an {@code isError} result, the
 * broken gauge's -32050, and an unknown tool's -32602. Every tenth tick starts a survey task. Every
 * other call is made inside a CLIENT span whose context goes in {@code _meta}, so Tempo shows both
 * parents a request span can have: the client's span (with the HTTP span linked), or the HTTP span.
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

  private final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private final SecureRandom random = new SecureRandom();
  private final AtomicInteger port = new AtomicInteger();
  private final AtomicLong ticks = new AtomicLong();
  private final Tracer tracer;
  private final Propagator propagator;
  private final List<Weighted> mix;

  /**
   * One request: its method, the name its {@code Mcp-Name} header mirrors, its params, and the tool
   * or prompt it targets, which names its span as the server's is named.
   */
  private record Call(String method, String name, ObjectNode params, String target) {

    String spanName() {
      return target == null ? method : method + " " + target;
    }
  }

  private record Weighted(int weight, Supplier<Call> call) {}

  public TrafficGenerator(Tracer tracer, Propagator propagator) {
    this.tracer = tracer;
    this.propagator = propagator;
    this.mix =
        List.of(
            new Weighted(28, () -> tool("check_conditions", "trailId", anyTrail())),
            new Weighted(28, () -> tool("read_gauge", "gaugeId", pick(GAUGES))),
            new Weighted(6, () -> tool("check_conditions", "trailId", "lost-canyon")),
            new Weighted(6, () -> tool("read_gauge", "gaugeId", ConditionTools.BROKEN_GAUGE)),
            new Weighted(4, () -> tool("summon_helicopter", "trailId", anyTrail())),
            new Weighted(8, () -> tool("plan_route", "trailId", anyTrail())),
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
    Call call = n % SURVEY_EVERY == 0 ? survey() : choose();
    if (n % 2 == 0) {
      sendInClientSpan(call);
    } else {
      send(call, JSON.createObjectNode());
    }
  }

  private void sendInClientSpan(Call call) {
    Span span =
        tracer
            .spanBuilder()
            .name(call.spanName())
            .kind(Span.Kind.CLIENT)
            .tag("mcp.method.name", call.method())
            .start();
    try {
      ObjectNode traceContext = JSON.createObjectNode();
      propagator.inject(span.context(), traceContext, ObjectNode::put);
      send(call, traceContext);
    } finally {
      span.end();
    }
  }

  /**
   * Sends the headers and {@code _meta} a client must, as the tests' {@code McpTestClient} does.
   */
  private void send(Call call, ObjectNode traceContext) {
    ObjectNode params = call.params();
    ObjectNode meta = params.withObjectProperty("_meta");
    meta.setAll(traceContext);
    meta.put(META_PREFIX + "protocolVersion", ProtocolVersion.CURRENT);
    ObjectNode capabilities = meta.putObject(META_PREFIX + "clientCapabilities");
    capabilities.putObject("elicitation");
    capabilities.putObject("extensions").putObject(META_PREFIX + "tasks");
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", ticks.get());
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
    try {
      HttpResponse<Void> response = http.send(request.build(), BodyHandlers.discarding());
      LOG.debug("{} {}: HTTP {}", call.method(), call.name(), response.statusCode());
    } catch (IOException e) {
      LOG.warn("Traffic request {} failed: {}", call.method(), e.getMessage());
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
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

  private Call survey() {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", "survey_trail");
    params.putObject("arguments").put("trailId", anyTrail()).put("checkpoints", 3);
    return new Call(TOOLS_CALL, "survey_trail", params, "survey_trail");
  }

  private static Call tool(String tool, String argument, String value) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", tool);
    params.putObject("arguments").put(argument, value);
    return new Call(TOOLS_CALL, tool, params, tool);
  }

  private Call briefing() {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", "trip_briefing");
    params.putObject("arguments").put("trailId", anyTrail());
    return new Call("prompts/get", "trip_briefing", params, "trip_briefing");
  }

  private Call completion() {
    ObjectNode params = JSON.createObjectNode();
    params.putObject("ref").put("type", "ref/prompt").put("name", "trip_briefing");
    params.putObject("argument").put("name", "trailId").put("value", anyTrail().substring(0, 1));
    return new Call("completion/complete", null, params, "trip_briefing");
  }

  private static Call read(String uri) {
    ObjectNode params = JSON.createObjectNode();
    params.put("uri", uri);
    return new Call(RESOURCES_READ, uri, params, null);
  }

  private String anyTrail() {
    return pick(Trails.all()).id();
  }

  private <T> T pick(List<T> values) {
    return values.get(random.nextInt(values.size()));
  }
}
