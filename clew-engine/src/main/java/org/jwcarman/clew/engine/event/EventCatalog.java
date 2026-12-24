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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The events a server offers, in name order, built and checked once at startup. Nothing is computed
 * per request.
 */
public final class EventCatalog {

  private static final String REF = "$ref";
  private static final String TYPE = "type";
  private static final String OBJECT = "object";
  private static final String PROPERTIES = "properties";
  private static final String ADDITIONAL_PROPERTIES = "additionalProperties";

  private static final String PROTOCOL_PREFIX = "mcp.";

  private final Map<String, EventType> byName;
  private final List<EventType> ordered;

  private EventCatalog(Map<String, EventType> byName) {
    this.byName = byName;
    this.ordered = List.copyOf(byName.values());
  }

  /**
   * Checks the declarations, then builds each event's schemas, filter and gate.
   *
   * @param declarations every event found at startup
   * @param schemas describes the payload and input records
   * @param access gives the gate of each event with an access bean
   * @throws IllegalStateException naming the first problem: a payload or input that is not a
   *     record, or that has no object schema; a name that is taken, starts with {@code mcp.} or
   *     cannot travel in the {@code Mcp-Name} header; a retention shorter than two poll intervals,
   *     or set on an event with a source; an input whose creator leaves a component out or whose
   *     schema does, or, with neither a predicate nor a source, one that cannot be compared with
   *     the payload; a predicate beside a source; a bean for another subscription type; an access
   *     bean {@code access} refuses; a security annotation on a predicate or source that nothing
   *     applies; or a bean that is a lambda of another interface
   */
  public static EventCatalog of(
      List<EventDeclaration> declarations, ToolSchemaGenerator schemas, HandlerAccess access) {
    Map<String, EventType> byName = new TreeMap<>();
    for (EventDeclaration declaration : declarations) {
      requireRecord(declaration);
      HeaderSafe.requireName("Event " + declaration.payloadType().getName(), declaration.name());
      requireNotReserved(declaration);
      EventType earlier = byName.get(declaration.name());
      if (earlier != null) {
        throw new IllegalStateException(
            "Event name '%s' is declared by both %s and %s; event names must be unique"
                .formatted(
                    declaration.name(),
                    earlier.declaration().payloadType().getName(),
                    declaration.payloadType().getName()));
      }
      byName.put(declaration.name(), eventType(declaration, schemas, access));
    }
    return new EventCatalog(byName);
  }

  /** The protocol may name events of its own; one of the application's would clash with them. */
  private static void requireNotReserved(EventDeclaration declaration) {
    if (declaration.name().startsWith(PROTOCOL_PREFIX)) {
      throw new IllegalStateException(
          ("Event %s has the name '%s'; names that start with '%s' are kept for the"
                  + " protocol, so choose another")
              .formatted(declaration.payloadType().getName(), declaration.name(), PROTOCOL_PREFIX));
    }
  }

  /** Returns the event of that name, or empty if there is none. */
  public Optional<EventType> find(String name) {
    return Optional.ofNullable(byName.get(name));
  }

  /** Returns every event, in name order. */
  public List<EventType> all() {
    return ordered;
  }

  /** Returns whether there are no events. */
  public boolean isEmpty() {
    return ordered.isEmpty();
  }

  private static EventType eventType(
      EventDeclaration declaration, ToolSchemaGenerator schemas, HandlerAccess access) {
    String subject =
        "Event '%s' (%s)".formatted(declaration.name(), declaration.payloadType().getName());
    requireInput(subject, declaration.inputType());
    requireRetention(subject, declaration);
    requireBeans(declaration);
    requireEnforced(
        subject, "predicate", declaration.predicate(), access, BeanCalls.ACCEPTS_METHOD);
    requireEnforced(
        subject,
        "source",
        declaration.source(),
        access,
        BeanCalls.HEAD_METHOD,
        BeanCalls.READ_METHOD);
    if (declaration.inputType() != Void.class) {
      schemas.requireEveryComponent(
          declaration.inputType(), "Event '%s': input".formatted(declaration.name()));
    }
    requireObject(subject, declaration.payloadType(), schemas);
    ObjectNode inputSchema = inputSchema(subject, declaration, schemas);
    return new EventType(
        declaration,
        inputSchema,
        objectSchema(subject, "payload", declaration.payloadType(), schemas::resultSchema),
        autoFilter(declaration, inputSchema, schemas),
        gate(subject, declaration, access));
  }

  private static void requireRecord(EventDeclaration declaration) {
    if (!declaration.payloadType().isRecord()) {
      throw new IllegalStateException(
          "@ClewEvent type %s is not a record; an event's payload must be a record"
              .formatted(declaration.payloadType().getName()));
    }
  }

  private static void requireObject(
      String subject, Class<?> payloadType, ToolSchemaGenerator schemas) {
    if (schemas.writtenAsArray(payloadType)) {
      throw new IllegalStateException(
          ("%s: payload %s is written as a JSON array, but an event's data is an object; remove"
                  + " @JsonFormat(shape = ARRAY) or the mapper setting that does the same")
              .formatted(subject, payloadType.getName()));
    }
  }

  private static void requireInput(String subject, Class<?> inputType) {
    if (inputType != Void.class && !inputType.isRecord()) {
      throw new IllegalStateException(
          ("%s: input %s is not a record; use a record, or leave input out for an event with no"
                  + " arguments")
              .formatted(subject, inputType.getName()));
    }
  }

  private static void requireRetention(String subject, EventDeclaration declaration) {
    Duration retention = declaration.retention();
    if (declaration.source() != null) {
      if (retention != null) {
        throw new IllegalStateException(
            ("%s: retention is set, but the event is served by source %s, so clew stores nothing"
                    + " for it; remove retention")
                .formatted(subject, declaration.source().beanClass().getName()));
      }
      return;
    }
    Duration pollInterval = declaration.pollInterval();
    if (retention.compareTo(pollInterval.multipliedBy(2)) < 0) {
      throw new IllegalStateException(
          ("%s: retention %s is shorter than twice its poll interval %s; raise the retention or"
                  + " shorten the poll interval")
              .formatted(subject, retention, pollInterval));
    }
  }

  /**
   * Refuses a predicate beside a source, and a bean whose subscription type is not the event's
   * input: it would fail with a {@code ClassCastException} on the first poll.
   */
  private static void requireBeans(EventDeclaration declaration) {
    EventBean<?> source = declaration.source();
    EventBean<?> predicate = declaration.predicate();
    if (source != null && predicate != null) {
      throw new IllegalStateException(
          ("Event '%s' has both a ClewEventSource (%s) and a ClewEventPredicate (%s); a source"
                  + " filters in its own query, so remove the predicate")
              .formatted(
                  declaration.name(),
                  source.beanClass().getName(),
                  predicate.beanClass().getName()));
    }
    requireSubscription(declaration, ClewEventAccess.class, declaration.access());
    requireSubscription(declaration, ClewEventPredicate.class, predicate);
    requireSubscription(declaration, ClewEventSource.class, source);
  }

  private static void requireSubscription(
      EventDeclaration declaration, Class<?> kind, EventBean<?> bean) {
    if (bean != null && bean.subscriptionType() != declaration.inputType()) {
      throw new IllegalStateException(
          "%s %s is for subscription type %s, but event '%s' takes input %s"
              .formatted(
                  kind.getSimpleName(),
                  bean.beanClass().getName(),
                  bean.subscriptionType().getName(),
                  declaration.name(),
                  declaration.inputType().getName()));
    }
  }

  /** The equality filter, or null when a predicate or source decides, or there is no input. */
  private static AutoFilter autoFilter(
      EventDeclaration declaration, ObjectNode inputSchema, ToolSchemaGenerator schemas) {
    if (declaration.predicate() != null || declaration.source() != null) {
      return null;
    }
    return AutoFilter.of(
            declaration.payloadType(),
            declaration.inputType(),
            inputSchema,
            schemas,
            "Event '%s'".formatted(declaration.name()))
        .orElse(null);
  }

  /**
   * The schema of a subscriber's arguments. Unlike a tool's it is closed: the mapper would drop a
   * misspelled name, and without that filter the subscriber would get events it did not ask for. It
   * stays open only when a component of the input collects the other names; no client sends that
   * component by its own name, so the schema may hide it.
   */
  private static ObjectNode inputSchema(
      String subject, EventDeclaration declaration, ToolSchemaGenerator schemas) {
    Class<?> inputType = declaration.inputType();
    if (inputType == Void.class) {
      ObjectNode empty = JsonNodeFactory.instance.objectNode().put(TYPE, OBJECT);
      empty.putObject(PROPERTIES);
      return empty.put(ADDITIONAL_PROPERTIES, false);
    }
    ObjectNode schema = objectSchema(subject, "input", inputType, schemas::argumentSchema);
    Optional<String> collector = schemas.collectorOfOtherNames(inputType);
    Map<String, String> names = schemas.argumentNames(inputType);
    collector.ifPresent(names::remove);
    requireProperties(declaration, schema, names);
    return collector.isPresent() ? schema : schema.put(ADDITIONAL_PROPERTIES, false);
  }

  /**
   * Refuses an input component that the mapper reads but the root of the schema has no property
   * for: a client would not know to send it, or a closed root would refuse it.
   */
  private static void requireProperties(
      EventDeclaration declaration, ObjectNode schema, Map<String, String> names) {
    names.forEach((component, name) -> {
      if (!schema.path(PROPERTIES).has(name)) {
        throw new IllegalStateException(
            ("Event '%s': input component '%s' of %s has no property of its own at the root of"
                    + " the input schema; remove what keeps it out, such as @Schema(hidden ="
                    + " true) or @JsonUnwrapped on the component or @JsonTypeInfo on the record,"
                    + " or add @JsonIgnore to the component if it is not an argument")
                .formatted(declaration.name(), component, declaration.inputType().getName()));
      }
    });
  }

  /**
   * The schema of {@code type}, stating {@code "type": "object"} at its root, as the extension
   * requires of an input schema.
   */
  private static ObjectNode objectSchema(
      String subject, String role, Class<?> type, Function<Class<?>, ObjectNode> generate) {
    ObjectNode schema;
    try {
      schema = withoutRootReference(generate.apply(type));
    } catch (IllegalArgumentException e) {
      // The generator's message starts with the type.
      throw new IllegalStateException(
          "%s: no schema for %s %s".formatted(subject, role, e.getMessage()), e);
    }
    if (!OBJECT.equals(schema.path(TYPE).asString(""))) {
      throw new IllegalStateException(
          ("%s: no schema for %s %s: it is not described as an object; use a record that is written"
                  + " as a JSON object, with no annotation that changes that, such as @Schema(anyOf)"
                  + " or @JsonTypeInfo(include = WRAPPER_ARRAY), or @JsonSubTypes naming the record"
                  + " itself, directly or through another record")
              .formatted(subject, role, type.getName()));
    }
    return schema;
  }

  /**
   * Returns {@code schema} with no {@code $ref} at its root. A record that refers to itself is only
   * a reference into the schema's own {@code $defs}: its definition is copied to the root, and
   * stays under {@code $defs} for the references inside. A reference beside other keywords, as a
   * polymorphic record ({@code @JsonTypeInfo}) gets, moves into {@code allOf}, which means the
   * same. A definition that only refers back to itself describes nothing, and gives an empty
   * schema.
   */
  private static ObjectNode withoutRootReference(ObjectNode schema) {
    Set<JsonNode> followed = new HashSet<>();
    JsonNode reference = schema.remove(REF);
    while (reference != null && followed.add(reference)) {
      if (schema.has(TYPE)) {
        schema.withArrayProperty("allOf").addObject().set(REF, reference);
        return schema;
      }
      if (schema.at(reference.asString().substring(1)) instanceof ObjectNode definition) {
        schema.setAll(definition.deepCopy());
      }
      reference = schema.remove(REF);
    }
    return reference == null ? schema : schema.removeAll();
  }

  /**
   * The gate of the access bean's {@code allows}. An event with no access bean gets the gate of
   * unannotated code. So does a lambda or method reference, whose class is synthetic, when it
   * implements {@link ClewEventAccess} itself, which carries no security annotation; its {@code
   * allows} still runs for each poll and stream.
   */
  private static HandlerGate gate(
      String subject, EventDeclaration declaration, HandlerAccess access) {
    if (declaration.access() == null) {
      return access.unannotatedGate();
    }
    Class<?> accessClass = declaration.access().beanClass();
    if (accessClass.isSynthetic()) {
      requirePlainLambda(subject, "access", accessClass, ClewEventAccess.class);
      return access.unannotatedGate();
    }
    Method allows =
        allows(accessClass, declaration.inputType())
            .orElseThrow(() ->
                new IllegalStateException(
                    ("%s: access class %s has no allows method for %s; its subscription type must"
                            + " be the event's input")
                        .formatted(
                            subject, accessClass.getName(), declaration.inputType().getName())));
    return access.gate(
        HandlerMethod.of(allows, accessClass, "Event access method", HandlerKind.EVENT),
        declaration.access().bean());
  }

  /**
   * Fails startup if the bean carries a security annotation that nothing would apply. Every method
   * that could be the one clew calls is checked, whatever its other parameter types: a generic
   * class may leave them to where the bean is declared.
   *
   * @param kind what the bean is, in a startup error
   * @param called the methods of clew's interface that clew calls, all of that one interface
   */
  private static void requireEnforced(
      String subject, String kind, EventBean<?> bean, HandlerAccess access, Method... called) {
    if (bean == null) {
      return;
    }
    Class<?> beanClass = bean.beanClass();
    if (beanClass.isSynthetic()) {
      requirePlainLambda(subject, kind, beanClass, called[0].getDeclaringClass());
      return;
    }
    for (Method call : called) {
      List<Method> implementations =
          methods(beanClass).filter(method -> implementsCall(method, call)).distinct().toList();
      if (implementations.isEmpty()) {
        throw new IllegalStateException(
            ("%s: the %s method of %s class %s is not found, so its security annotations cannot be"
                    + " checked; in a native image, declare the bean's own class as the return type"
                    + " of its @Bean method")
                .formatted(subject, call.getName(), kind, beanClass.getName()));
      }
      implementations.forEach(method -> access.requireEnforced(method, beanClass, bean.bean()));
    }
  }

  /**
   * Whether {@code method} could be the one a call of {@code call} runs. An abstract one never is.
   * It is all that a native image shows of a class it has no hints for, and it does not carry the
   * annotations of the method that does run.
   */
  private static boolean implementsCall(Method method, Method call) {
    Class<?>[] parameters = method.getParameterTypes();
    return method.getName().equals(call.getName())
        && !method.isBridge()
        && !Modifier.isAbstract(method.getModifiers())
        && parameters.length == call.getParameterCount()
        && parameters[parameters.length - 1] == call.getParameterTypes()[parameters.length - 1];
  }

  /**
   * Refuses a lambda of any interface but clew's own, {@code expected}. Its interface may carry a
   * security annotation, on the type or on its method, that clew does not read. An access bean's
   * event would then be listed to callers it should be hidden from; and with no method-security
   * proxy nothing would enforce the annotation on any kind of bean.
   */
  private static void requirePlainLambda(
      String subject, String kind, Class<?> beanClass, Class<?> expected) {
    List<Class<?>> interfaces = List.of(beanClass.getInterfaces());
    if (!interfaces.equals(List.of(expected))) {
      throw new IllegalStateException(
          ("%s: its %s bean is a lambda or method reference that implements %s, and clew does"
                  + " not read security annotations from a lambda's interface; write the %s"
                  + " bean as a class")
              .formatted(
                  subject,
                  kind,
                  interfaces.stream().map(Class::getName).collect(Collectors.joining(", ")),
                  kind));
    }
  }

  /**
   * The method of {@code accessClass} that implements {@code ClewEventAccess.allows} for {@code
   * inputType}. Superclasses are searched one by one, since {@code getMethods} hides a method of a
   * less visible superclass behind a bridge; it is still what finds an interface's default method.
   */
  private static Optional<Method> allows(Class<?> accessClass, Class<?> inputType) {
    return methods(accessClass)
        .filter(method -> implementsAllows(method, accessClass, inputType))
        .findFirst();
  }

  /** The methods of {@code beanClass}, its superclasses and its interfaces; some come twice. */
  private static Stream<Method> methods(Class<?> beanClass) {
    Stream<Method> declared =
        Stream.<Class<?>>iterate(beanClass, Objects::nonNull, Class::getSuperclass)
            .flatMap(type -> Arrays.stream(type.getDeclaredMethods()));
    return Stream.concat(declared, Arrays.stream(beanClass.getMethods()));
  }

  private static boolean implementsAllows(Method method, Class<?> accessClass, Class<?> inputType) {
    return method.getName().equals("allows")
        && !method.isBridge()
        && method.getParameterCount() == 2
        && method.getParameterTypes()[1] == ClewEventContext.class
        && TypeRef.parameterType(method.getParameters()[0], accessClass).erasure() == inputType;
  }
}
