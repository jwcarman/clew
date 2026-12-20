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
package org.jwcarman.clew.engine.observe;

import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import java.util.Objects;
import java.util.function.Supplier;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;

/**
 * Where the engine reports its observations, and how they are named.
 *
 * <p>With {@link #NOOP}, or a registry with no handler, nothing is observed and no request context
 * is built, so the request path pays next to nothing. A task round still builds its small context,
 * once per round.
 *
 * @param registry the registry the observations are made in
 * @param request names and keys request observations; null for {@link
 *     DefaultClewRequestObservationConvention}
 * @param task names and keys task round and step observations; null for {@link
 *     DefaultClewTaskObservationConvention}
 */
public record ClewObservations(
    ObservationRegistry registry,
    ClewRequestObservationConvention request,
    ClewTaskObservationConvention task) {

  /** Observes nothing. */
  public static final ClewObservations NOOP =
      new ClewObservations(ObservationRegistry.NOOP, null, null);

  /** The most characters of a request ID that an observation or the MDC carries. */
  public static final int MAX_REQUEST_ID_LENGTH = 64;

  private static final DefaultClewRequestObservationConvention DEFAULT_REQUEST =
      new DefaultClewRequestObservationConvention();
  private static final DefaultClewTaskObservationConvention DEFAULT_TASK =
      new DefaultClewTaskObservationConvention();
  private static final NamedTaskConvention DEFAULT_ROUND =
      new NamedTaskConvention(DEFAULT_TASK, DefaultClewTaskObservationConvention.ROUND);
  private static final NamedTaskConvention DEFAULT_STEP =
      new NamedTaskConvention(DEFAULT_TASK, DefaultClewTaskObservationConvention.STEP);

  /** Requires the registry. */
  public ClewObservations {
    Objects.requireNonNull(registry, "registry");
  }

  /** Whether nothing is observed: the registry is a no-op, or has no handler. */
  public boolean isNoop() {
    return registry.isNoop();
  }

  /**
   * Returns a new, unstarted observation of a request.
   *
   * @param context the request
   */
  public Observation request(ClewRequestObservationContext context) {
    return Observation.createNotStarted(request, DEFAULT_REQUEST, () -> context, registry);
  }

  /**
   * Returns a new, unstarted observation of a task round or step, named by its kind. The task
   * convention is used if there is one, else a global convention registered on the registry for
   * task contexts, else the default one. A convention that returns a name renames both kinds.
   *
   * <p>Observation predicates see the name: {@value DefaultClewTaskObservationConvention#ROUND} or
   * {@value DefaultClewTaskObservationConvention#STEP}, or the convention's own. A global
   * convention registered directly on the registry that gives no name is Micrometer's to apply, and
   * predicates see no name for it; give it a name, or supply it as the task convention.
   *
   * @param context the round or step
   */
  public Observation task(ClewTaskObservationContext context) {
    if (registry.isNoop()) {
      return Observation.NOOP;
    }
    // Micrometer's predicates (Boot's management.observations.enable.* among them) test the
    // convention's name, so each convention the engine supplies gives one: the kind's, unless the
    // convention names it. A convention that gives no name leaves the kind's name on the context.
    String name = DefaultClewTaskObservationConvention.nameOf(context.getKind());
    context.setName(name);
    ObservationConvention<ClewTaskObservationContext> custom =
        task == null || task.getName() != null ? task : new NamedTaskConvention(task, name);
    return Observation.createNotStarted(
        custom,
        context.getKind() == Kind.STEP ? DEFAULT_STEP : DEFAULT_ROUND,
        () -> context,
        registry);
  }

  /** A task convention that gives {@code name} as its name and leaves the rest to {@code keys}. */
  private record NamedTaskConvention(
      ObservationConvention<ClewTaskObservationContext> keys, String name)
      implements ObservationConvention<ClewTaskObservationContext> {

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getContextualName(ClewTaskObservationContext context) {
      return keys.getContextualName(context);
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(ClewTaskObservationContext context) {
      return keys.getLowCardinalityKeyValues(context);
    }

    @Override
    public KeyValues getHighCardinalityKeyValues(ClewTaskObservationContext context) {
      return keys.getHighCardinalityKeyValues(context);
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
      return keys.supportsContext(context);
    }
  }

  /**
   * Runs a step's work, observed as {@code clew.step} when anything is observed. The step names the
   * tool, task and owner of the round it runs in, or the tool and caller of the request.
   *
   * @param stepName the step's name
   * @param work the step's work
   * @return what the work returns
   */
  public <T> T observeStep(String stepName, Supplier<T> work) {
    if (registry.isNoop()) {
      return work.get();
    }
    return task(stepContext(stepName)).observe(work);
  }

  private ClewTaskObservationContext stepContext(String stepName) {
    Observation current = registry.getCurrentObservation();
    if (current != null && current.getContextView() instanceof ClewTaskObservationContext round) {
      return new ClewTaskObservationContext(
          Kind.STEP, round.getToolName(), round.getShortTaskId(), round.getOwner(), stepName);
    }
    ClewRequestObservationContext request = requestIn(current);
    if (request == null) {
      return new ClewTaskObservationContext(Kind.STEP, null, null, null, stepName);
    }
    String tool =
        DefaultClewRequestObservationConvention.TOOLS_CALL.equals(request.getMethod())
            ? request.getTarget()
            : null;
    return new ClewTaskObservationContext(Kind.STEP, tool, null, request.getIdentity(), stepName);
  }

  /** The context of the request the current thread is handling; null if none is observed. */
  public ClewRequestObservationContext currentRequest() {
    return registry.isNoop() ? null : requestIn(registry.getCurrentObservation());
  }

  /**
   * Records, on the request the current thread is handling, that it moved a task to {@code state};
   * does nothing if no request is observed.
   *
   * @param shortTaskId the task's short ID, never its whole ID
   * @param toolName the task's tool
   * @param state the state the task is in now
   */
  public void taskChanged(String shortTaskId, String toolName, TaskState state) {
    ClewRequestObservationContext current = currentRequest();
    if (current != null) {
      current.setTaskChange(shortTaskId, toolName, state);
    }
  }

  /**
   * The request ID as an observation and the MDC carry it: its text, stripped of control characters
   * and capped at {@link #MAX_REQUEST_ID_LENGTH} characters.
   *
   * @param id the request's ID node; null for none
   * @return the ID's text, or null for none
   */
  public static String requestId(JsonNode id) {
    if (id == null) {
      return null;
    }
    // A JSON-RPC ID is a string or a number; toString would run a whole serializer for one.
    String text = id.isValueNode() ? id.asString() : id.toString();
    if (text.length() <= MAX_REQUEST_ID_LENGTH && safe(text)) {
      // The usual ID, which LogSafe would copy unchanged: one is made on every request.
      return text;
    }
    // LogSafe appends "..." to a value it cuts.
    return LogSafe.clientString(text, MAX_REQUEST_ID_LENGTH - 3);
  }

  /** Whether LogSafe keeps every character of {@code text}. */
  private static boolean safe(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
        return false;
      }
    }
    return true;
  }

  /** The request context of {@code view} or its nearest ancestor that has one; null if none. */
  private static ClewRequestObservationContext requestIn(ObservationView view) {
    ObservationView at = view;
    while (at != null) {
      if (at.getContextView() instanceof ClewRequestObservationContext found) {
        return found;
      }
      at = at.getContextView().getParentObservation();
    }
    return null;
  }
}
