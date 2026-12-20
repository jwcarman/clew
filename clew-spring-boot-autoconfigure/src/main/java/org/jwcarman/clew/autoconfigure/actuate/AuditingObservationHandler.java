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
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.task.TaskState;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Turns the observations the engine already makes into Boot audit events, published as {@link
 * AuditApplicationEvent}s, which Boot's {@code AuditListener} stores in the application's {@code
 * AuditEventRepository}. See {@link ClewAuditEvents} for the types and the data.
 *
 * <ul>
 *   <li>A {@code tools/call}, {@code prompts/get} or {@code resources/read} that names something
 *       registered is one event, as the request ends. One that names nothing registered is a
 *       protocol error, not an access, and its name is the client's choice: it is not audited.
 *   <li>A task's state change is one {@link ClewAuditEvents#TASK_STATE} event, reported by the node
 *       whose store write made it: {@code working} by the request that created or resumed the task,
 *       {@code cancelled} by the {@code tasks/cancel} that took effect, and {@code input_required},
 *       {@code completed} and {@code failed} by the execution round that settled it. A round that
 *       stopped because of a cancel is not reported again: the {@code tasks/cancel} request is the
 *       one source that sees every cancel, including that of a task running on another node or
 *       waiting for input, which no round here ends.
 * </ul>
 *
 * <p>Each event is stamped with when its change happened, not when it was published. A request's
 * {@code working} is published as the request ends, which can be after the task's first round has
 * ended and published its own state; its timestamp is still the earlier one. So a repository may
 * list a task's states out of order, and a consumer orders them by timestamp.
 *
 * <p>A refused call is still audited as a call ({@code outcome=error}, {@code code} -32602, the
 * answer clew gives a hidden tool), a record of the call. The denial itself is Spring Security's
 * {@code AuthorizationDeniedEvent}, which Boot stores as {@code AUTHORIZATION_FAILURE}.
 *
 * <p>Audit rides on clew's observations: this handler sees only the observations the registry
 * makes. Disabling {@code mcp.server.operation.duration} (or {@code clew.task.round}) through
 * {@code management.observations.enable.*} or an {@code ObservationPredicate} also stops the call
 * (or task-state) audit. To drop the metric and keep the audit, deny the meter instead, for example
 * with {@code management.metrics.enable.mcp.server.operation.duration=false}.
 *
 * <p>A failing audit repository is not caught, as Boot's own {@code AuditListener} does not catch
 * it either: it is the application's own code.
 */
public final class AuditingObservationHandler implements ObservationHandler<Observation.Context> {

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
    return context instanceof ClewRequestObservationContext
        || context instanceof ClewTaskObservationContext;
  }

  @Override
  public void onStop(Observation.Context context) {
    switch (context) {
      case ClewRequestObservationContext request -> {
        auditCall(request);
        auditTaskChange(request);
      }
      case ClewTaskObservationContext task -> auditRound(task);
      default -> {
        // supportsContext admits no other context
      }
    }
  }

  private void auditCall(ClewRequestObservationContext request) {
    String type = callType(request.getMethod());
    if (type == null || request.getTarget() == null) {
      return;
    }
    Map<String, Object> data = new HashMap<>();
    data.put(ClewAuditEvents.NAME, request.getTarget());
    if (request.getErrorCode() != null) {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.ERROR);
      data.put(ClewAuditEvents.CODE, request.getErrorCode());
    } else if (request.getError() != null) {
      // An Error escaped the engine, and no response was sent.
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.ERROR);
    } else if (!request.isResponded()) {
      // Cancelled or disconnected: the handler may have run, but nobody was told it succeeded.
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.INCOMPLETE);
    } else if (request.isError()) {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.TOOL_ERROR);
    } else {
      data.put(ClewAuditEvents.OUTCOME, ClewAuditEvents.SUCCESS);
    }
    publish(Instant.now(), request.getIdentity(), type, data);
  }

  private void auditTaskChange(ClewRequestObservationContext request) {
    if (request.getTaskState() != null) {
      publishTaskState(
          request.getTaskChangedAt(),
          request.getIdentity(),
          request.getShortTaskId(),
          request.getTaskToolName(),
          request.getTaskState());
    }
  }

  private void auditRound(ClewTaskObservationContext task) {
    if (task.getKind() != Kind.ROUND || task.getOutcome() == null) {
      return;
    }
    TaskState state =
        switch (task.getOutcome()) {
          case COMPLETED -> TaskState.COMPLETED;
          case FAILED -> TaskState.FAILED;
          case INPUT_REQUIRED -> TaskState.INPUT_REQUIRED;
          // CANCELLED is the tasks/cancel request's; the others are no change of state.
          case CANCELLED, LEASE_LOST, HANDED_OFF -> null;
        };
    if (state != null) {
      publishTaskState(
          Instant.now(), task.getOwner(), task.getShortTaskId(), task.getToolName(), state);
    }
  }

  private void publishTaskState(
      Instant at, ClewIdentity identity, String shortTaskId, String tool, TaskState state) {
    Map<String, Object> data = new HashMap<>();
    data.put(ClewAuditEvents.TASK, shortTaskId);
    if (tool != null) {
      data.put(ClewAuditEvents.TOOL, tool);
    }
    data.put(ClewAuditEvents.STATE, state.wireName());
    publish(at, identity, ClewAuditEvents.TASK_STATE, data);
  }

  private void publish(Instant at, ClewIdentity identity, String type, Map<String, Object> data) {
    String principal = ClewAuditEvents.ANONYMOUS;
    if (identity != null && !identity.isAnonymous()) {
      principal = identity.subject();
      if (identity.issuer() != null) {
        data.put(ClewAuditEvents.ISSUER, identity.issuer());
      }
    }
    publisher.publishEvent(new AuditApplicationEvent(at, principal, type, data));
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
