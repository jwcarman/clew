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
package org.jwcarman.clew.autoconfigure.observation;

import io.micrometer.observation.Observation;
import io.micrometer.observation.transport.Propagator.Getter;
import io.micrometer.tracing.Link;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.propagation.Propagator;
import java.util.List;
import org.jwcarman.clew.engine.NetworkPeer;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import tools.jackson.databind.JsonNode;

/**
 * Traces clew's MCP requests as the OpenTelemetry MCP semantic conventions ask ("Context
 * propagation"): the trace context in the request's {@code params._meta} is the span's parent, and
 * the ambient span (over HTTP, the server span of the HTTP request) is linked. Without a trace
 * context in {@code _meta}, the ambient span stays the parent, as Boot's own receiver handler would
 * make it, and nothing is linked.
 *
 * <p>It handles {@link ClewRequestObservationContext} only. Every other receiver context, the HTTP
 * request's included, is left to Boot's own receiver handler.
 */
final class ClewReceiverTracingObservationHandler
    extends PropagatingReceiverTracingObservationHandler<ClewRequestObservationContext> {

  /**
   * W3C baggage: it carries no parent, so a {@code _meta} with only baggage keeps the ambient one.
   */
  private static final String BAGGAGE = "baggage";

  private static final String CLIENT_ADDRESS = "client.address";
  private static final String CLIENT_PORT = "client.port";

  /** The propagator's fields other than baggage: the ones a parent comes from. */
  private final List<String> traceContextFields;

  ClewReceiverTracingObservationHandler(Tracer tracer, Propagator propagator) {
    super(tracer, propagator);
    this.traceContextFields =
        propagator.fields().stream().filter(field -> !BAGGAGE.equals(field)).toList();
  }

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof ClewRequestObservationContext;
  }

  /**
   * Links the ambient span when {@code _meta} carries the parent. The propagator has already made
   * the parent: the {@code _meta} context if it has one, else the ambient span.
   */
  @Override
  public Span.Builder customizeExtractedSpan(
      ClewRequestObservationContext context, Span.Builder builder) {
    Span ambient = getTracer().currentSpan();
    if (ambient != null && carriesTraceContext(context)) {
      return builder.addLink(new Link(ambient));
    }
    return builder;
  }

  /**
   * Adds {@code client.address} and {@code client.port} when the engine recorded the client. They
   * go on the span only, never through a key value, so no meter can take them as tags, and the port
   * is an integer. A port the container does not know (-1, as behind a {@code Forwarded} header
   * that names none) is left out.
   */
  @Override
  public void tagSpan(ClewRequestObservationContext context, Span span) {
    super.tagSpan(context, span);
    NetworkPeer peer = context.getPeer();
    if (peer != null && peer.clientAddress() != null) {
      span.tag(CLIENT_ADDRESS, peer.clientAddress());
      if (peer.clientPort() > 0) {
        span.tag(CLIENT_PORT, peer.clientPort());
      }
    }
  }

  /** Whether the request's {@code _meta} has any of the propagator's trace-context fields. */
  private boolean carriesTraceContext(ClewRequestObservationContext context) {
    Getter<JsonNode> getter = context.getGetter();
    JsonNode meta = context.getCarrier();
    return traceContextFields.stream().anyMatch(field -> getter.get(meta, field) != null);
  }
}
