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
package org.jwcarman.clew.autoconfigure.actuate;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Turns the observations the engine already makes into Boot audit events, published as {@link
 * AuditApplicationEvent}s, which Boot's {@code AuditListener} stores in the application's {@code
 * AuditEventRepository}. See {@link ClewAuditEvents} for the types and the data.
 *
 * <p>A {@code tools/call}, {@code prompts/get} or {@code resources/read} that names something
 * registered is one event, as the request ends. One that names nothing registered is a protocol
 * error, not an access, and its name is the client's choice: it is not audited.
 *
 * <p>A refused call is still audited as a call ({@code outcome=error}, {@code code} -32602, the
 * answer clew gives a hidden tool), a record of the call. The denial itself is Spring Security's
 * {@code AuthorizationDeniedEvent}, which Boot stores as {@code AUTHORIZATION_FAILURE}.
 *
 * <p>Audit rides on clew's observations: this handler sees only the observations the registry
 * makes. Disabling {@code mcp.server.operation.duration} through {@code
 * management.observations.enable.*} or an {@code ObservationPredicate} also stops the audit. To
 * drop the metric and keep the audit, deny the meter instead, for example with {@code
 * management.metrics.enable.mcp.server.operation.duration=false}.
 *
 * <p>A failing audit repository is not caught, as Boot's own {@code AuditListener} does not catch
 * it either: it is the application's own code.
 */
public final class AuditingObservationHandler
    implements ObservationHandler<ClewRequestObservationContext> {

  private static final String TOOLS_CALL = "tools/call";
  private static final String PROMPTS_GET = "prompts/get";
  private static final String RESOURCES_READ = "resources/read";

  private final ApplicationEventPublisher publisher;

  /**
   * Creates the handler.
   *
   * @param publisher where the events go; the application context
   */
  public AuditingObservationHandler(ApplicationEventPublisher publisher) {
    this.publisher = publisher;
  }

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof ClewRequestObservationContext;
  }

  @Override
  public void onStop(ClewRequestObservationContext request) {
    String type = callType(request.getMethod());
    if (type == null || request.getTarget() == null) {
      return;
    }
    Map<String, Object> data = new HashMap<>();
    data.put(ClewAuditEvents.NAME, request.getTarget());
    if (request.getErrorCode() != null) {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.ERROR);
      data.put(ClewAuditEvents.CODE, request.getErrorCode());
    } else if (!request.isResponded()) {
      // Cancelled, disconnected, or an Error escaped the engine: the handler may have run, but
      // nobody was told it succeeded.
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.INCOMPLETE);
    } else if (request.isError()) {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.TOOL_ERROR);
    } else {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.SUCCESS);
    }
    publish(request.getIdentity(), type, data);
  }

  private void publish(ClewIdentity identity, String type, Map<String, Object> data) {
    String principal = ClewAuditEvents.ANONYMOUS;
    if (identity != null && !identity.isAnonymous()) {
      principal = identity.subject();
      if (identity.issuer() != null) {
        data.put(ClewAuditEvents.ISSUER, identity.issuer());
      }
    }
    publisher.publishEvent(new AuditApplicationEvent(Instant.now(), principal, type, data));
  }

  private static String callType(String method) {
    if (method == null) {
      return null;
    }
    return switch (method) {
      case TOOLS_CALL -> ClewAuditEvents.TOOL_CALL;
      case PROMPTS_GET -> ClewAuditEvents.PROMPT_GET;
      case RESOURCES_READ -> ClewAuditEvents.RESOURCE_READ;
      default -> null;
    };
  }
}
