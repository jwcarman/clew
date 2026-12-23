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
package org.jwcarman.clew.engine.event;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.VisibleList;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.engine.internal.SchemaViolation;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventDescriptor;
import org.jwcarman.clew.model.event.ListEventsResult;
import org.jwcarman.clew.model.event.PollEventsParams;
import org.jwcarman.clew.model.event.PollEventsResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Events extension's methods: {@code events/list} and {@code events/poll}, and an error for
 * those of the delivery modes clew does not offer.
 */
public final class EventHandlers {

  /** The delivery modes of every event: clew serves polls only. */
  private static final List<String> DELIVERY = List.of("poll");

  private static final Logger LOG = LoggerFactory.getLogger(EventHandlers.class);

  private final EventCatalog events;
  private final HostedPoll hosted;
  private final SourcedPoll sourced;
  private final ObjectMapper wire;
  private final ObjectMapper binding;
  private final HandlerFailures failures;
  private final ClewObservations observations;
  private final Map<String, SchemaValidator> validators;

  /** The poll as the application's beans see it. */
  private record PollContext(ClewIdentity identity) implements ClewEventContext {}

  /**
   * Creates the handlers, and compiles each event's input schema into the validator of its
   * arguments.
   *
   * @param events the events the server offers
   * @param hosted serves the polls of the events clew stores
   * @param sourced serves the polls of the events a source supplies
   * @param wire clew's own mapper, which writes the results
   * @param binding the application's mapper, which reads the arguments into an event's input
   * @param failures answers for an access bean that throws
   * @param observations gets the name of the event each poll is for
   * @throws IllegalStateException naming the event, if the validator rejects its input schema
   */
  public EventHandlers(
      EventCatalog events,
      HostedPoll hosted,
      SourcedPoll sourced,
      ObjectMapper wire,
      ObjectMapper binding,
      HandlerFailures failures,
      ClewObservations observations) {
    this.events = Objects.requireNonNull(events, "events");
    this.hosted = Objects.requireNonNull(hosted, "hosted");
    this.sourced = Objects.requireNonNull(sourced, "sourced");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.binding = Objects.requireNonNull(binding, "binding");
    this.failures =
        Objects.requireNonNull(failures, "failures").forEvents().withoutExceptionMessages();
    this.observations = Objects.requireNonNull(observations, "observations");
    this.validators =
        events.all().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    event -> event.declaration().name(), EventHandlers::compile));
  }

  /**
   * Registers the methods, or nothing when there is no event, so a server without events answers
   * them with method not found. Those of push and webhook delivery say that it is unsupported,
   * whatever their params: {@code events/unsubscribe} is for webhooks only.
   *
   * <p>The list result is built here, once: events do not change after startup. An event is left
   * out for a caller its gate does not permit.
   */
  public void registerWith(MethodRegistry registry) {
    if (events.isEmpty()) {
      return;
    }
    // One node is handed to every events/list request. Nothing downstream mutates a result node
    // (the codec only wraps it), so sharing is safe; keep it that way or deep-copy per request.
    JsonNode listResult = wire.valueToTree(listEventsResult());
    List<VisibleList.Entry> entries =
        events.all().stream().map(event -> VisibleList.Entry.of(event.gate())).toList();
    registry.register("events/list", VisibleList.handler(listResult, "events", entries));
    registry.register("events/poll", this::poll);
    registry.register("events/stream", unsupported("push"));
    registry.register("events/subscribe", unsupported("webhook"));
    registry.register("events/unsubscribe", unsupported("webhook"));
  }

  private static MethodHandler unsupported(String deliveryMode) {
    return (_, _, _) -> {
      throw new JsonRpcException.ProtocolError(
          ErrorCodes.EVENT_UNSUPPORTED,
          ErrorCodes.EVENT_UNSUPPORTED_MESSAGE,
          JsonNodeFactory.instance
              .objectNode()
              .put("feature", "deliveryMode")
              .put("value", deliveryMode));
    };
  }

  private ListEventsResult listEventsResult() {
    List<EventDescriptor> descriptors =
        events.all().stream().map(EventHandlers::descriptor).toList();
    return new ListEventsResult(null, ResultType.COMPLETE, descriptors, null);
  }

  private static EventDescriptor descriptor(EventType event) {
    EventDeclaration declaration = event.declaration();
    return new EventDescriptor(
        declaration.name(),
        declaration.title(),
        declaration.description(),
        DELIVERY,
        event.inputSchema(),
        event.payloadSchema(),
        null);
  }

  private static SchemaValidator compile(EventType event) {
    try {
      return SchemaValidator.compile(event.inputSchema());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "Event '%s' (%s): its input schema cannot be used for validation: %s"
              .formatted(
                  event.declaration().name(),
                  event.declaration().payloadType().getName(),
                  e.getMessage()),
          e);
    }
  }

  private JsonNode poll(JsonNode params, RequestContext ctx, ResponseSink sink) {
    PollEventsParams request = PollParams.read(params);
    // The request is observed by the event it names, whether or not its caller may poll it.
    Optional<EventType> named = events.find(request.name());
    named.ifPresent(found -> observations.targetNamed(found.declaration().name()));
    // An event hidden from the caller is as absent as an unknown one, and answers before any check
    // of the arguments could tell them apart.
    EventType event =
        named
            .filter(found -> found.gate().admits(ctx.identity()))
            .orElseThrow(EventHandlers::notFound);
    EventDeclaration declaration = event.declaration();
    Object input = input(declaration, request.arguments());
    ClewEventContext context = new PollContext(ctx.identity());
    // The gate runs the event's beans as the caller, as it does a tool.
    return wire.valueToTree(
        event.gate().invoke(ctx.identity(), false, () -> serve(event, request, input, context)));
  }

  private PollEventsResult serve(
      EventType event, PollEventsParams request, Object input, ClewEventContext context) {
    requireAccess(event.declaration(), input, context);
    return event.hosted()
        ? hosted.poll(event, request, input, context)
        : sourced.poll(event, request, input, context);
  }

  private static JsonRpcException notFound() {
    return new JsonRpcException.ProtocolError(
        ErrorCodes.EVENT_NOT_FOUND,
        ErrorCodes.EVENT_NOT_FOUND_MESSAGE,
        JsonNodeFactory.instance.objectNode().put("kind", "event"));
  }

  /**
   * Reads the arguments into the event's input record; null if it takes none. They are checked
   * against the input schema first: the mapper alone would read {@code ""} for a {@code UUID} as no
   * value, and the subscriber would get every occurrence.
   *
   * @throws JsonRpcException.InvalidParams listing how the arguments break the schema, or saying
   *     only that they are invalid if the record itself refuses them
   */
  private Object input(EventDeclaration declaration, ObjectNode sent) {
    String name = declaration.name();
    ObjectNode arguments = sent == null ? JsonNodeFactory.instance.objectNode() : sent;
    String invalid = "Invalid arguments for event '" + name + "'";
    List<SchemaViolation> violations = validators.get(name).validate(arguments);
    if (!violations.isEmpty()) {
      String text = SchemaValidator.describe(violations);
      LOG.debug("Event '{}': the arguments do not match its input schema:\n{}", name, text);
      throw new JsonRpcException.InvalidParams(invalid + ":\n" + text);
    }
    if (declaration.inputType() == Void.class) {
      return null;
    }
    try {
      return binding.readerFor(declaration.inputType()).readValue(arguments);
    } catch (RuntimeException e) {
      // The message may quote the client's value, so only the class is logged. Not only Jackson's:
      // a mapper may be set not to wrap what the record's constructor throws.
      LOG.debug(
          "Event '{}': the arguments could not be read as {} ({})",
          name,
          declaration.inputType().getName(),
          e.getClass().getName());
      throw new JsonRpcException.InvalidParams(invalid);
    }
  }

  /** Asks the event's access bean, through its proxy if it has one. */
  private void requireAccess(EventDeclaration declaration, Object input, ClewEventContext context) {
    if (declaration.access() == null) {
      return;
    }
    boolean allowed;
    try {
      allowed = BeanCalls.allows(declaration.access().bean(), input, context);
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure("event '" + declaration.name() + "'", e);
    }
    if (!allowed) {
      throw new JsonRpcException.ProtocolError(
          ErrorCodes.EVENT_FORBIDDEN, ErrorCodes.EVENT_FORBIDDEN_MESSAGE);
    }
  }
}
