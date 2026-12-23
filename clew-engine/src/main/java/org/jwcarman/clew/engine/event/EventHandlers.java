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
import java.util.function.Supplier;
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
import org.jwcarman.clew.model.event.StreamEventsParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Events extension's methods: {@code events/list}, {@code events/poll} and, if the server
 * pushes events, {@code events/stream}, and an error for those of the delivery modes it does not
 * offer.
 */
public final class EventHandlers {

  private static final String PUSH = "push";
  private static final String WEBHOOK = "webhook";

  private static final Logger LOG = LoggerFactory.getLogger(EventHandlers.class);

  private final EventCatalog events;
  private final HostedPoll hosted;
  private final SourcedPoll sourced;
  private final ObjectMapper wire;
  private final ObjectMapper binding;
  private final HandlerFailures failures;
  private final ClewObservations observations;
  private final Map<String, SchemaValidator> validators;

  /** Serves the streams; null if the server does not push events. */
  private final EventStreams streams;

  /** The request as the application's beans see it. */
  private record SubscriptionContext(ClewIdentity identity) implements ClewEventContext {}

  /** Who asks for an event that is visible to them, with arguments that are valid. */
  private record Applicant(EventType event, Object input, ClewEventContext context) {}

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
    this.streams = null;
  }

  private EventHandlers(EventHandlers handlers, EventStreams streams) {
    this.events = handlers.events;
    this.hosted = handlers.hosted;
    this.sourced = handlers.sourced;
    this.wire = handlers.wire;
    this.binding = handlers.binding;
    this.failures = handlers.failures;
    this.observations = handlers.observations;
    this.validators = handlers.validators;
    this.streams = streams;
  }

  /**
   * Returns these handlers with push delivery for the events clew stores. One that a source
   * supplies is polled only.
   *
   * @param streams serves the streams
   */
  public EventHandlers withStreams(EventStreams streams) {
    return new EventHandlers(this, Objects.requireNonNull(streams, "streams"));
  }

  /**
   * Registers the methods, or nothing when there is no event, so a server without events answers
   * them with method not found. Those of webhook delivery, and of push without {@linkplain
   * #withStreams streams}, say that it is unsupported, whatever their params: {@code
   * events/unsubscribe} is for webhooks only.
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
    registry.register("events/stream", streams == null ? refusing(PUSH) : this::stream);
    registry.register("events/subscribe", refusing(WEBHOOK));
    registry.register("events/unsubscribe", refusing(WEBHOOK));
  }

  private static MethodHandler refusing(String deliveryMode) {
    return (_, _, _) -> {
      throw unsupported(deliveryMode);
    };
  }

  private static JsonRpcException unsupported(String deliveryMode) {
    return new JsonRpcException.ProtocolError(
        ErrorCodes.EVENT_UNSUPPORTED,
        ErrorCodes.EVENT_UNSUPPORTED_MESSAGE,
        JsonNodeFactory.instance
            .objectNode()
            .put("feature", "deliveryMode")
            .put("value", deliveryMode));
  }

  private ListEventsResult listEventsResult() {
    List<EventDescriptor> descriptors = events.all().stream().map(this::descriptor).toList();
    return new ListEventsResult(null, ResultType.COMPLETE, descriptors, null);
  }

  private EventDescriptor descriptor(EventType event) {
    EventDeclaration declaration = event.declaration();
    return new EventDescriptor(
        declaration.name(),
        declaration.title(),
        declaration.description(),
        pushes(event) ? List.of("poll", PUSH) : List.of("poll"),
        event.inputSchema(),
        event.payloadSchema(),
        null);
  }

  private boolean pushes(EventType event) {
    return streams != null && event.hosted();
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
    EventType event = visible(request.name(), ctx);
    Applicant applicant = applicant(event, request.arguments(), ctx);
    return asCaller(applicant, () -> servePoll(applicant, request));
  }

  private PollEventsResult servePoll(Applicant applicant, PollEventsParams request) {
    EventType event = applicant.event();
    return event.hosted()
        ? hosted.poll(event, request, applicant.input(), applicant.context())
        : sourced.poll(event, request, applicant.input(), applicant.context());
  }

  private JsonNode stream(JsonNode params, RequestContext ctx, ResponseSink sink) {
    StreamEventsParams request = StreamParams.read(params);
    EventType event = visible(request.name(), ctx);
    if (!event.hosted()) {
      throw unsupported(PUSH);
    }
    Applicant applicant = applicant(event, request.arguments(), ctx);
    StreamChannel channel = new StreamChannel(sink, wire, ctx.requestId());
    return asCaller(
        applicant,
        () ->
            streams.serve(
                event,
                request,
                applicant.input(),
                applicant.context(),
                () -> requireAccessStill(applicant),
                ctx.credentialExpiry(),
                channel));
  }

  /**
   * Returns the event with this name. One hidden from the caller is as absent as an unknown one,
   * and answers before any check of the arguments could tell them apart.
   */
  private EventType visible(String name, RequestContext ctx) {
    // The request is observed by the event it names, whether or not its caller may see it.
    Optional<EventType> named = events.find(name);
    named.ifPresent(found -> observations.targetNamed(found.declaration().name()));
    return named
        .filter(found -> found.gate().admits(ctx.identity()))
        .orElseThrow(EventHandlers::notFound);
  }

  private Applicant applicant(EventType event, ObjectNode arguments, RequestContext ctx) {
    return new Applicant(
        event, input(event.declaration(), arguments), new SubscriptionContext(ctx.identity()));
  }

  /** Checks access and serves the request; the gate runs both as the caller, as it does a tool. */
  private JsonNode asCaller(Applicant applicant, Supplier<Object> serve) {
    return wire.valueToTree(
        applicant
            .event()
            .gate()
            .invoke(
                applicant.context().identity(),
                false,
                () -> {
                  requireAccess(applicant);
                  return serve.get();
                }));
  }

  /** Checks again, while a stream is open, everything that may have changed for its caller. */
  private void requireAccessStill(Applicant applicant) {
    boolean admitted;
    try {
      admitted = applicant.event().gate().admits(applicant.context().identity());
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure(label(applicant.event()), e);
    }
    if (!admitted) {
      throw forbidden();
    }
    requireAccess(applicant);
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
   * value, and the applicant would get every occurrence.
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
  private void requireAccess(Applicant applicant) {
    EventDeclaration declaration = applicant.event().declaration();
    if (declaration.access() == null) {
      return;
    }
    boolean allowed;
    try {
      allowed =
          BeanCalls.allows(declaration.access().bean(), applicant.input(), applicant.context());
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure(label(applicant.event()), e);
    }
    if (!allowed) {
      throw forbidden();
    }
  }

  private static JsonRpcException forbidden() {
    return new JsonRpcException.ProtocolError(
        ErrorCodes.EVENT_FORBIDDEN, ErrorCodes.EVENT_FORBIDDEN_MESSAGE);
  }

  private static String label(EventType event) {
    return "event '" + event.declaration().name() + "'";
  }
}
