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
package org.jwcarman.clew.api;

import java.util.function.Function;
import java.util.function.Supplier;
import org.jwcarman.specular.TypeRef;

/**
 * The running request, as a handler sees it: declare a parameter of this type on any handler method
 * and clew passes it in. It is never an argument and never appears in a schema. Declare it plainly:
 * a {@code ClewContext} parameter with {@code @ClewParam}, or one wrapped in another type (such as
 * {@code Optional<ClewContext>}), fails startup.
 *
 * <pre>{@code
 * @ClewTool
 * public String importAll(ClewContext ctx) {
 *   ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
 *   ...
 * }
 * }</pre>
 *
 * <h2>Steps and elicitation</h2>
 *
 * <p>A handler that asks the user for input runs from the top on every round of its request: once
 * when it first asks, and again each time the client answers. Each {@code step} and {@code elicit}
 * it reaches, in order, is a journaled call. A call already recorded returns its recorded value and
 * runs nothing. A step not yet recorded runs its work and is recorded. An elicit with no answer yet
 * stops the round, and the client is asked.
 *
 * <pre>{@code
 * @ClewTool
 * public String book(String city, ClewContext ctx) {
 *   Quote quote = ctx.step("quote", Quote.class, () -> pricing.quote(city));
 *   ctx.elicitOrThrow("confirm", "Book at " + quote.price() + "?", Confirm.class);
 *   return ctx.step("book", String.class, key -> bookings.book(quote, key.value()));
 * }
 * }</pre>
 *
 * <p>The rules:
 *
 * <ol>
 *   <li>Code must be deterministic between journaled calls. Wrap anything nondeterministic (clock
 *       reads, random IDs, external lookups) in a step.
 *   <li>A step can run more than once if a crash lands mid-step, before its result is recorded. Use
 *       its {@link StepKey} for side effects: pass it downstream as an idempotency key.
 *   <li>A step's result must be a JSON-serializable value. The application's {@code JsonMapper}
 *       writes it into the journal and reads it back, and every round, the first included, gets the
 *       copy read back. Its numbers come back exact: a {@code BigDecimal} keeps its digits and its
 *       scale.
 *   <li>If a step's work throws, nothing is recorded and the exception propagates. The next round
 *       runs that step again.
 *   <li>Catching a step's failure and then making another journaled call (step or elicit) always
 *       diverges on the next round (retrying the same step is fine). To fall back, do it inside the
 *       step's work, or let the failure propagate; a round that catches and continues logs one
 *       WARN.
 *   <li>Each elicit in an execution needs a distinct name. Unnamed elicits are keyed by position
 *       ({@code elicit-<position>}), so they are fine in loops.
 * </ol>
 *
 * <p>A round that reaches a different call from the one recorded at its position, or that returns
 * before reaching every recorded call, has diverged: the request fails with invalid params
 * (-32602). Let the exceptions that stop a round propagate. Catching one does not help: every later
 * step or elicit in the round throws it again, and the request still gets the round's outcome.
 *
 * <p>Elicitation is available in {@code tools/call}, {@code prompts/get} and {@code
 * resources/read}. In any other method, such as {@code completion/complete}, an elicit throws
 * {@link IllegalStateException}. A step works everywhere; outside those three methods it just runs
 * and is never journaled.
 *
 * <p>A client that has not declared the elicitation capability in the request's client capabilities
 * gets the JSON-RPC error -32021 when an elicit must reach it. That is HTTP 400 unless the response
 * has already switched to SSE (for example after progress), in which case the error arrives as an
 * SSE event. An elicit whose answer is already recorded needs no capability.
 *
 * <p>The client carries the journal in an opaque {@code requestState} token. Tokens are reusable
 * within their TTL ({@code clew.replay.token-ttl}) and are not single-use: a client that sends a
 * token again replays the execution again, and a step not yet recorded in it runs again. The
 * protection is the stable {@link StepKey}, which is the same on every run of a step. Exactly-once
 * side effects without downstream idempotency keys need a task.
 *
 * <p>A name, of a step or an elicit, must match {@code [A-Za-z0-9_.-]{1,64}}, or the call throws
 * {@link IllegalArgumentException}; that also catches a name and a message passed the wrong way
 * round. Every argument is required. The {@code step} overloads are told apart by the lambda's
 * arity ({@code () -> ...} or {@code key -> ...}); cast a method reference that is ambiguous, as in
 * {@code (Supplier<Quote>) this::quote}.
 *
 * <p>Clew implements this interface; do not implement it yourself, since later versions add methods
 * to it. Use it only on the thread that called the handler: every method but {@link #isCancelled}
 * and {@link #identity} throws {@link IllegalStateException} on any other thread.
 */
public interface ClewContext {

  /**
   * Returns who is calling. An unauthenticated request gives {@link ClewIdentity#ANONYMOUS}. The
   * identity never holds the caller's credentials. It can be read on any thread.
   *
   * @return the caller's identity; never null
   */
  ClewIdentity identity();

  /**
   * Reports progress to the client, if the request asked for it with a {@code progressToken};
   * otherwise does nothing. A value not greater than the last one reported is dropped with a
   * warning, since progress must increase, and a report after the request was cancelled is dropped.
   *
   * @throws IllegalStateException if called from any thread other than the handler's own, or, with
   *     a {@code progressToken}, after the request has ended
   */
  void progress(Progress progress);

  /**
   * Returns whether this request was cancelled: its client disconnected, its exchange failed or it
   * timed out, or the handler's thread is interrupted. A cancel stays visible even if the handler
   * caught the {@code InterruptedException} without restoring the interrupt. A long-running handler
   * should stop.
   */
  boolean isCancelled();

  /**
   * Runs or replays a step: on a round that recorded it, returns the recorded result and runs
   * nothing; otherwise runs {@code work} and records its result.
   *
   * @param name the step's name, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param type the result type
   * @param work the step's work
   * @param <T> the result type
   * @return the result, read back from the journal
   * @throws IllegalArgumentException if the name is invalid
   * @throws IllegalStateException if called from another thread or inside a step's work, or if the
   *     result does not round-trip through the application's {@code JsonMapper}
   */
  <T> T step(String name, Class<T> type, Supplier<T> work);

  /**
   * Runs or replays a step whose work receives its stable {@link StepKey}, to pass downstream as an
   * idempotency key.
   *
   * @param name the step's name, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param type the result type
   * @param work the step's work, given the step's key
   * @param <T> the result type
   * @return the result, read back from the journal
   * @throws IllegalArgumentException if the name is invalid
   * @throws IllegalStateException if called from another thread or inside a step's work, or if the
   *     result does not round-trip through the application's {@code JsonMapper}
   */
  <T> T step(String name, Class<T> type, Function<StepKey, T> work);

  /**
   * Runs or replays a step with a generic result, given as a Specular {@link TypeRef}: {@code new
   * TypeRef<List<Order>>() {}}, or one built with its factories, such as {@code
   * TypeRef.listOf(TypeRef.of(Order.class))}.
   *
   * @param name the step's name, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param type the result type
   * @param work the step's work
   * @param <T> the result type
   * @return the result, read back from the journal
   * @throws IllegalArgumentException if the name is invalid
   * @throws IllegalStateException if called from another thread or inside a step's work, or if the
   *     result does not round-trip through the application's {@code JsonMapper}
   */
  <T> T step(String name, TypeRef<T> type, Supplier<T> work);

  /**
   * Runs or replays a step with a generic result, given as a Specular {@link TypeRef}, whose work
   * receives its stable {@link StepKey}, to pass downstream as an idempotency key.
   *
   * @param name the step's name, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param type the result type
   * @param work the step's work, given the step's key
   * @param <T> the result type
   * @return the result, read back from the journal
   * @throws IllegalArgumentException if the name is invalid
   * @throws IllegalStateException if called from another thread or inside a step's work, or if the
   *     result does not round-trip through the application's {@code JsonMapper}
   */
  <T> T step(String name, TypeRef<T> type, Function<StepKey, T> work);

  /**
   * Asks the user to fill in a {@code type}, keyed by its position ({@code elicit-<position>}). On
   * a round that recorded the answer, returns it; with no answer yet, stops the round and the
   * client is asked.
   *
   * <p>{@code type} must be a record whose components are strings, booleans, integers, numbers,
   * enums, lists or sets of an enum, or an {@code Optional} of one of these. Every non-{@code
   * Optional} component is required. A component the application's {@code JsonMapper} ignores when
   * it reads (with {@code @JsonIgnore} or read-only access, for one) is never asked for, so it must
   * be an {@code Optional}. The mapper must build the record through its canonical constructor. A
   * client without the elicitation capability gets -32021.
   *
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @param <T> the record type
   * @return the user's answer: accepted with a value, declined or cancelled
   * @throws IllegalArgumentException if the type cannot be elicited
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> ElicitResult<T> elicit(String message, Class<T> type);

  /**
   * Asks the user to fill in a {@code type}, keyed by {@code name}, which the client answers under.
   * Each elicit in an execution needs its own name.
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param message the message shown to the user
   * @param type the record the user fills in, as for {@link #elicit(String, Class)}
   * @param <T> the record type
   * @return the user's answer: accepted with a value, declined or cancelled
   * @throws IllegalArgumentException if the name is invalid or an earlier elicit in this execution
   *     used it, or if the type cannot be elicited
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> ElicitResult<T> elicit(String name, String message, Class<T> type);

  /**
   * Asks as {@link #elicit(String, Class)} does, and returns the accepted value.
   *
   * <p>A decline or cancel throws {@link ClewElicitationDeclinedException}. In a tool that is a
   * tool error the model sees; in a prompt or resource the client gets an internal error, and the
   * server logs it at DEBUG, since a user's decline is not a server fault.
   *
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @param <T> the record type
   * @return the accepted value
   * @throws ClewElicitationDeclinedException if the user declined or cancelled
   * @throws IllegalArgumentException if the type cannot be elicited
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> T elicitOrThrow(String message, Class<T> type);

  /**
   * Asks as {@link #elicit(String, String, Class)} does, and returns the accepted value.
   *
   * <p>A decline or cancel throws {@link ClewElicitationDeclinedException}, as for {@link
   * #elicitOrThrow(String, Class)}.
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @param <T> the record type
   * @return the accepted value
   * @throws ClewElicitationDeclinedException if the user declined or cancelled
   * @throws IllegalArgumentException if the name is invalid or an earlier elicit in this execution
   *     used it, or if the type cannot be elicited
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> T elicitOrThrow(String name, String message, Class<T> type);

  /**
   * Asks as {@link #elicit(String, String, Class)} does, with defaults and choices known only at
   * run time merged into the form.
   *
   * <pre>{@code
   * ElicitResult<Trip> result =
   *     ctx.elicit(
   *         "trip",
   *         "Plan your trip",
   *         Trip.class,
   *         ElicitOptions.create()
   *             .defaultValue("count", 3)
   *             .choices("city", List.of(Choice.of("cle", "Cleveland"))));
   * }</pre>
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param message the message shown to the user
   * @param type the record the user fills in, as for {@link #elicit(String, Class)}
   * @param options the defaults and choices; they may differ between rounds of one request
   * @param <T> the record type
   * @return the user's answer: accepted with a value, declined or cancelled
   * @throws IllegalArgumentException if the name is invalid or an earlier elicit in this execution
   *     used it, if the type cannot be elicited, or if the options name a component the record does
   *     not have, put choices on a component that is not a {@code String}, {@code List<String>} or
   *     {@code Set<String>}, or give a default that does not fit; the message names the record and
   *     the component
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> ElicitResult<T> elicit(String name, String message, Class<T> type, ElicitOptions options);

  /**
   * Asks as {@link #elicit(String, String, Class, ElicitOptions)} does, and returns the accepted
   * value.
   *
   * <p>A decline or cancel throws {@link ClewElicitationDeclinedException}, as for {@link
   * #elicitOrThrow(String, Class)}.
   *
   * <pre>{@code
   * Trip trip =
   *     ctx.elicitOrThrow(
   *         "trip", "Plan your trip", Trip.class, ElicitOptions.create().defaultValue("count", 3));
   * }</pre>
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @param options the defaults and choices
   * @param <T> the record type
   * @return the accepted value
   * @throws ClewElicitationDeclinedException if the user declined or cancelled
   * @throws IllegalArgumentException as for {@link #elicit(String, String, Class, ElicitOptions)}
   * @throws IllegalStateException if called from another thread or inside a step's work, or where
   *     elicitation is not available
   */
  <T> T elicitOrThrow(String name, String message, Class<T> type, ElicitOptions options);
}
