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
package org.jwcarman.clew.api.event;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.ClewBeta;

/**
 * Declares an MCP event, on the record that is its payload. Clients find it with {@code
 * events/list}. They poll it with {@code events/poll}, or keep an {@code events/stream} request
 * open and get each occurrence as it comes.
 *
 * <pre>{@code
 * @ClewEvent(
 *     name = "incident_opened",
 *     description = "An incident was opened",
 *     input = IncidentSubscription.class)
 * public record IncidentOpened(String incidentId, String team, Severity severity) {}
 *
 * public record IncidentSubscription(
 *     @Schema(description = "Only this team's incidents") String team,
 *     Optional<Severity> severity) {}
 * }</pre>
 *
 * <p>The payload record is not a bean. Clew finds it by scanning the application's
 * auto-configuration packages, which by default is the package of the
 * {@code @SpringBootApplication} class and those beneath it.
 *
 * <p><strong>Publishing.</strong> Publish the payload with Spring's {@code
 * ApplicationEventPublisher}; clew stores it and serves it to its subscribers, once {@code
 * clew.events.enabled} is true. While it is false, the default, clew drops what is published and
 * logs a warning:
 *
 * <pre>{@code
 * publisher.publishEvent(new IncidentOpened("INC-42", "payments", Severity.HIGH));
 * }</pre>
 *
 * <p>Clew gives the occurrence an id and a time; to supply them, publish a {@link
 * ClewEventOccurrence} around the payload. Inside a transaction, a rollback publishes nothing. The
 * JDBC store saves the occurrence in that transaction; the others save it after the commit, when a
 * failure to save can only be logged, and the occurrence is lost.
 *
 * <p><strong>Changing the payload.</strong> Occurrences already stored are read into the record as
 * it is now: one that does not read is skipped, and an object component the old JSON lacks reads as
 * null, or as an empty {@code Optional}. So make compatible changes only (add optional components,
 * do not rename or retype any), or give the event a new name. Publishing fails for a payload that
 * the application's {@code JsonMapper} cannot write, read back and write again.
 *
 * <p>An event whose occurrences the application already keeps is served by a {@link
 * ClewEventSource} bean instead, and is not published. Clients can only poll it.
 *
 * <p><strong>Schemas.</strong> The payload's schema is generated from the record as a tool's output
 * schema is, and the arguments' schema from {@link #input()} as the schema of a tool's record
 * argument is, except that no component has to have a description. Swagger's {@code @Schema} on a
 * component describes it, and the Java type decides whether it is required: an {@code Optional} or
 * {@code @Nullable} component is optional, any other is required, unless it is a payload component
 * that the application's {@code JsonMapper} may leave out, as under {@code @JsonInclude(NON_NULL)}.
 *
 * <p><strong>Beans.</strong> Three optional beans, each found by its generic types and at most one
 * of each per payload type, change how the event is served:
 *
 * <ul>
 *   <li>{@link ClewEventAccess} decides who may subscribe. Without it, every caller who reaches the
 *       endpoint may.
 *   <li>{@link ClewEventPredicate} decides which occurrences a subscriber gets. Without it, clew
 *       filters by equality, as {@link #input()} says.
 *   <li>{@link ClewEventSource} supplies the occurrences. Without it, they come from clew's store.
 * </ul>
 *
 * <p><strong>Startup.</strong> Startup fails, naming the type, if the annotated type is not a
 * record, if two events share a name, if the name breaks the rule for tool names (printable ASCII,
 * with no space at either end), if {@link #input()} is not a record or cannot be used as described
 * there, if clew cannot generate a schema for either record or the schema is not an object's, or if
 * {@link #retention()} or {@link #pollInterval()} cannot be resolved or is not positive.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 */
@ClewBeta
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ClewEvent {

  /** The event's name, unique in the server and under the same character rule as a tool's name. */
  String name();

  /** A human-readable title; empty means none. {@code ${...}} placeholders are resolved. */
  String title() default "";

  /**
   * What the event reports, for the model and the user, who read it to decide whether to subscribe.
   * {@code ${...}} placeholders are resolved.
   */
  String description();

  /**
   * The record a subscriber's arguments are read into; {@code Void.class}, the default, means the
   * event takes no arguments. Several events may share one input record.
   *
   * <p>With no {@link ClewEventPredicate} and no {@link ClewEventSource}, clew filters by it: each
   * component is compared, by equality, with the payload component of the same name and type. On
   * either side an {@code Optional<T>} counts as a {@code T}, and a primitive as its wrapper. A
   * required component always filters; an {@code Optional} or {@code @Nullable} one filters only
   * when the client sends a value for it. An occurrence whose own value is null or empty does not
   * match a value the client sends. A component the application's {@code JsonMapper} ignores, as
   * under {@code @JsonIgnore}, is not an argument and does not filter.
   *
   * <p>The types clew compares are {@code String}, {@code boolean}, {@code byte}, {@code short},
   * {@code int}, {@code long}, {@code BigInteger}, enums and {@code UUID}. Startup fails if a
   * component has another type, or has no payload component of its name and type, or if the
   * application's {@code JsonMapper} does not write that payload component and read it back, since
   * clew compares the payload as stored. A {@link ClewEventPredicate} lifts all three limits.
   *
   * <p>Under an inclusion that leaves empty values out, such as {@code NON_EMPTY}, an occurrence's
   * empty string is stored as no value, so a client that sends {@code ""} never matches it.
   *
   * <p>Clew refuses an argument the schema does not name, a misspelled one included, since ignoring
   * it would send the client more than it asked for. That also refuses a {@code @JsonAlias}, which
   * the schema does not show. Only a record with a {@code @JsonAnySetter} component, which collects
   * the other names, takes them; put {@code @Schema(hidden = true)} on that component, or the
   * schema lists it as an argument too.
   *
   * <p>Startup also fails, whatever filters the event, if the record has a {@code @JsonCreator}
   * that leaves a component out, since what the client sent for it would be lost, or if any other
   * component has no property of its own at the root of the schema: one under {@code @Schema(hidden
   * = true)} or {@code @JsonUnwrapped}, or those of a {@code @JsonTypeInfo} record that contains
   * itself.
   */
  Class<?> input() default Void.class;

  /**
   * At most how long clew keeps an occurrence, as a Spring Boot duration such as {@code "24h"}, or
   * a {@code ${...}} placeholder for one; empty means {@code clew.events.retention}. The store may
   * keep less: the in-memory one holds a limited number of occurrences per event and loses them all
   * on a restart. With the Kafka store, the topic's own {@code retention.ms} decides instead.
   *
   * <p>Startup fails if it is less than twice the event's poll interval, since a client polling on
   * time would miss occurrences, or if it is set on an event with a {@link ClewEventSource}, whose
   * occurrences clew does not store.
   */
  String retention() default "";

  /**
   * How long clew asks a client to wait before it polls again, as a Spring Boot duration such as
   * {@code "30s"}, or a {@code ${...}} placeholder for one; empty means {@code
   * clew.events.poll-interval}.
   */
  String pollInterval() default "";
}
