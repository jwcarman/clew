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

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import tools.jackson.databind.JsonNode;

/**
 * Where the engine reports its observations.
 *
 * <p>With {@link #NOOP}, or a registry with no handler, nothing is observed and no request context
 * is built, so the request path pays next to nothing. A task round still builds its small context,
 * once per round.
 *
 * <p>Each observation is named and keyed by a global convention registered on the registry for its
 * context, if there is one, else by {@link DefaultClewRequestObservationConvention}, {@link
 * DefaultClewTaskObservationConvention} or {@link DefaultClewEventObservationConvention}.
 *
 * @param registry the registry the observations are made in
 * @param recordClientAddress whether a request's observation carries the client's address and port
 *     (an IP address is personal data, so this is off unless the application asks for it)
 */
public record ClewObservations(ObservationRegistry registry, boolean recordClientAddress) {

  /** Observes nothing. */
  public static final ClewObservations NOOP = new ClewObservations(ObservationRegistry.NOOP);

  /** The most characters of a request ID that an observation or the MDC carries. */
  public static final int MAX_REQUEST_ID_LENGTH = 64;

  /** The {@code error.type} of an {@link Error}, which is not caught to be named. */
  private static final String OTHER = DefaultClewRequestObservationConvention.OTHER;

  private static final DefaultClewRequestObservationConvention DEFAULT_REQUEST =
      new DefaultClewRequestObservationConvention();

  /** Requires the registry. */
  public ClewObservations {
    Objects.requireNonNull(registry, "registry");
  }

  /**
   * Observations that do not record the client's address.
   *
   * @param registry the registry the observations are made in
   */
  public ClewObservations(ObservationRegistry registry) {
    this(registry, false);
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
    return Observation.createNotStarted(null, DEFAULT_REQUEST, () -> context, registry);
  }

  /**
   * Returns a new, unstarted observation of a task round or step.
   *
   * @param context the round or step
   */
  public Observation task(ClewTaskObservationContext context) {
    return Observation.createNotStarted(
        null,
        context.getKind() == Kind.STEP
            ? DefaultClewTaskObservationConvention.STEP
            : DefaultClewTaskObservationConvention.ROUND,
        () -> context,
        registry);
  }

  /**
   * Runs a step's work, observed as {@code clew.step.duration}, with a span named {@code clew.step
   * {stepName}}, when anything is observed. The step names the tool, task and owner of the round it
   * runs in, or the tool and caller of the request.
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

  /**
   * Writes events to the store, observed as {@code clew.event.append.duration} once for each event
   * name in the write, when anything is observed. What the store does is under the first.
   *
   * @param counts how many occurrences of each event the write has
   * @param write the write
   */
  public void observeEventAppend(Map<String, Integer> counts, Runnable write) {
    observeEvents(
        () ->
            counts.entrySet().stream()
                .map(event ->
                    new ClewEventObservationContext(
                        ClewEventObservationContext.Kind.APPEND, event.getKey(), event.getValue()))
                .toList(),
        DefaultClewEventObservationConvention.APPEND,
        write);
  }

  /**
   * Trims an event's old occurrences, observed as {@code clew.event.trim.duration}, when anything
   * is observed.
   *
   * @param eventName the registered event
   * @param trim the trim
   */
  public void observeEventTrim(String eventName, Runnable trim) {
    observeEvents(
        () ->
            List.of(
                new ClewEventObservationContext(
                    ClewEventObservationContext.Kind.TRIM, eventName, 0)),
        DefaultClewEventObservationConvention.TRIM,
        trim);
  }

  private void observeEvents(
      Supplier<List<ClewEventObservationContext>> contexts,
      DefaultClewEventObservationConvention convention,
      Runnable work) {
    if (registry.isNoop()) {
      work.run();
      return;
    }
    List<ClewEventObservationContext> events = contexts.get();
    // All start before a scope opens, so that none is the parent of another.
    List<Observation> observed =
        events.stream()
            .map(event -> Observation.createNotStarted(null, convention, () -> event, registry))
            .map(Observation::start)
            .toList();
    String failure = OTHER;
    try (Observation.Scope _ = observed.getFirst().openScope()) {
      work.run();
      failure = null;
    } catch (RuntimeException e) {
      failure = DefaultClewRequestObservationConvention.errorTypeOf(e);
      throw e;
    } finally {
      for (int i = 0; i < observed.size(); i++) {
        if (failure != null) {
          events.get(i).setErrorType(failure);
          // Not what the store threw: its message may quote a payload.
          observed.get(i).error(new OperationFailed(failure));
        }
        observed.get(i).stop();
      }
    }
  }

  /**
   * Work for another thread, to be observed as part of what this thread is doing now.
   *
   * @param work the work
   * @return the work, under this thread's current observation if it has one
   */
  public Runnable underCurrent(Runnable work) {
    Observation current = registry.getCurrentObservation();
    if (current == null) {
      return work;
    }
    return () -> {
      try (Observation.Scope _ = current.openScope()) {
        work.run();
      }
    };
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
  private ClewRequestObservationContext currentRequest() {
    return registry.isNoop() ? null : requestIn(registry.getCurrentObservation());
  }

  /**
   * Records, on the request the current thread is handling, the registered target it names: a tool,
   * prompt or event name, or a resource's URI or URI template. Does nothing if no request is
   * observed.
   *
   * <p>Pass only a registered name, never what the client sent, so an observation's tags stay
   * bounded.
   *
   * @param target the registered target
   */
  public void targetNamed(String target) {
    ClewRequestObservationContext current = currentRequest();
    if (current != null) {
      current.setTarget(target);
    }
  }

  /**
   * Records, on the request the current thread is handling, that it changed a task; does nothing if
   * no request is observed.
   *
   * @param shortTaskId the task's short ID, never its whole ID
   */
  public void taskChanged(String shortTaskId) {
    ClewRequestObservationContext current = currentRequest();
    if (current != null) {
      current.setShortTaskId(shortTaskId);
    }
  }

  /**
   * Records, on the request the current thread is handling, what a poll of an event gave; does
   * nothing if no request is observed.
   *
   * @param served how many events the client gets
   * @param skipped how many stored events were passed over because they no longer read
   */
  public void eventsPolled(int served, int skipped) {
    ClewRequestObservationContext current = currentRequest();
    if (current != null) {
      current.setEventsPolled(served, skipped);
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
    // LogSafe appends "..." to a value it cuts, and keeps a clean one that fits as it is.
    return LogSafe.clientString(
        text,
        text.length() <= MAX_REQUEST_ID_LENGTH ? MAX_REQUEST_ID_LENGTH : MAX_REQUEST_ID_LENGTH - 3);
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
