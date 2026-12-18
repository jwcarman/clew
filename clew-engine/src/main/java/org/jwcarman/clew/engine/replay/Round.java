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
package org.jwcarman.clew.engine.replay;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ElicitResult;
import org.jwcarman.clew.api.ElicitResult.Accepted;
import org.jwcarman.clew.api.ElicitResult.Cancelled;
import org.jwcarman.clew.api.ElicitResult.Declined;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ProtocolError;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import org.jwcarman.clew.model.ElicitRequest;
import org.jwcarman.clew.model.ElicitRequestFormParams;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One round of a handler over its journal: the replay semantics of {@code ctx.step} and {@code
 * ctx.elicit}.
 *
 * <p>Each call the handler reaches, in order, is compared with the recorded entry at its position.
 * A matching entry returns its recorded value and runs nothing. With no entry, a step runs and is
 * recorded, and an elicit takes the client's answer from {@code inputResponses} or suspends the
 * round. An entry that does not match makes the round diverge with -32602.
 *
 * <p>A round that suspends, fails or goes over the journal size cap remembers it: every later call
 * throws the same exception again, so a handler that catches and swallows one still gets the right
 * outcome when the round is settled. Every {@link JsonRpcException} the round throws is its {@link
 * #failure()}.
 *
 * <p>A round belongs to one request and is not thread-safe.
 */
public final class Round {

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
  private static final String ACTION = "action";
  private static final String CONTENT = "content";
  private static final String ACCEPT = "accept";
  private static final String DECLINE = "decline";
  private static final String ELICITATION = "elicitation";
  private static final String FORM = "form";
  private static final String URL = "url";

  private final Services services;
  private final String executionId;
  private final InputResponses responses;
  private final ObjectNode clientCapabilities;
  private final String ephemeralMethod;
  private Journal journal;
  private int position;
  private boolean inStep;
  private boolean suspended;
  private RuntimeException stop;
  private JsonRpcException failure;
  private PendingInput pendingInput;
  private OptionalInt overCap = OptionalInt.empty();

  /**
   * What every round needs.
   *
   * @param shapes the elicitation shapes, built on the binding mapper
   * @param binding the application's mapper: it writes and reads step results and elicited answers
   * @param wire clew's own mapper, for the protocol wire and the journal's encoding
   * @param settings the replay limits
   */
  public record Services(
      ElicitationShapes shapes, ObjectMapper binding, ObjectMapper wire, ReplaySettings settings) {

    /** Checks that every service is present. */
    public Services {
      Objects.requireNonNull(shapes, "shapes");
      Objects.requireNonNull(binding, "binding");
      Objects.requireNonNull(wire, "wire");
      Objects.requireNonNull(settings, "settings");
    }
  }

  /**
   * The input a suspended round asks the client for.
   *
   * @param key the input request's key, which the client answers under in {@code inputResponses}
   * @param request the elicitation request
   */
  public record PendingInput(String key, ElicitRequest request) {

    /** Checks that both values are present. */
    public PendingInput {
      Objects.requireNonNull(key, "key");
      Objects.requireNonNull(request, "request");
    }
  }

  /**
   * A round over {@code recorded}.
   *
   * @param services the round's services
   * @param executionId the execution's ID, carried in every {@link StepKey}
   * @param recorded the journal of earlier rounds; empty for a fresh execution
   * @param responses the client's answers in this request
   * @param clientCapabilities this request's client capabilities; null counts as none
   */
  Round(
      Services services,
      String executionId,
      Journal recorded,
      InputResponses responses,
      ObjectNode clientCapabilities) {
    this(services, executionId, recorded, responses, clientCapabilities, null);
  }

  private Round(
      Services services,
      String executionId,
      Journal recorded,
      InputResponses responses,
      ObjectNode clientCapabilities,
      String ephemeralMethod) {
    this.services = Objects.requireNonNull(services, "services");
    this.executionId = Objects.requireNonNull(executionId, "executionId");
    this.journal = Objects.requireNonNull(recorded, "recorded");
    this.responses = Objects.requireNonNull(responses, "responses");
    this.clientCapabilities = clientCapabilities;
    this.ephemeralMethod = ephemeralMethod;
  }

  /**
   * A round for a method with no carrier: its steps run and are never journaled, and its elicits
   * throw {@link IllegalStateException}.
   *
   * @param services the round's services
   * @param method the JSON-RPC method, named in the elicit failure
   */
  public static Round ephemeral(Services services, String method) {
    Objects.requireNonNull(method, "method");
    return new Round(
        services, ExecutionIds.newId(), Journal.empty(), InputResponses.none(), null, method);
  }

  /** The execution's ID. */
  public String executionId() {
    return executionId;
  }

  /**
   * Runs or replays a step.
   *
   * <p>A recorded step returns its recorded value read back into {@code type}. A fresh step runs
   * {@code work}, records the result written by the binding mapper, and returns a copy read back
   * from that record, so every round sees the same value. If {@code work} throws, nothing is
   * recorded.
   *
   * @param name the step's name, matching {@code [A-Za-z0-9_.-]{1,64}}
   * @param type the result type
   * @param work the step's work, given the step's stable key
   * @return the step's result
   * @throws IllegalArgumentException if the name is invalid
   * @throws IllegalStateException if called inside a step's work, if the result does not round-trip
   *     through the binding mapper, or if the journal goes over the size cap
   * @throws InvalidParams if the round diverges from its journal
   */
  public <T> T step(String name, Type type, Function<StepKey, T> work) {
    rethrowIfStopped();
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(work, "work");
    validate(name);
    requireOutsideStep();
    JavaType javaType = services.binding().getTypeFactory().constructType(type);
    int at = position;
    if (ephemeralMethod == null) {
      String fingerprint = Fingerprint.step(name, javaType.toCanonical());
      Optional<JournalEntry> recorded = journal.at(at);
      if (recorded.isPresent()) {
        JournalEntry entry = recorded.get();
        expect(entry, Kind.STEP, name, fingerprint);
        position++;
        return read(name, entry.value(), javaType);
      }
      T result = run(new StepKey(executionId, name, at), work);
      JsonNode tree = write(name, result);
      T copy = read(name, tree, javaType);
      journal = journal.append(new JournalEntry(at, Kind.STEP, name, fingerprint, tree));
      position++;
      checkCap();
      return copy;
    }
    T result = run(new StepKey(executionId, name, at), work);
    position++;
    return read(name, write(name, result), javaType);
  }

  /**
   * Replays an elicit, takes the client's answer to it, or suspends the round to ask for one.
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}; null means {@code
   *     elicit-<position>}
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @return the user's answer
   * @throws IllegalArgumentException if the name is invalid or the type cannot be elicited
   * @throws IllegalStateException if the round is ephemeral, if called inside a step's work, or if
   *     the journal goes over the size cap
   * @throws InvalidParams if the round diverges, or the answer is invalid or too large
   * @throws ProtocolError -32021 if the client cannot be asked
   */
  public <T> ElicitResult<T> elicit(String name, String message, Class<T> type) {
    rethrowIfStopped();
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(type, "type");
    if (ephemeralMethod != null) {
      throw new IllegalStateException("Elicitation is not available in " + ephemeralMethod);
    }
    int at = position;
    String key = name == null ? "elicit-" + at : validate(name);
    requireOutsideStep();
    ElicitationShape shape = services.shapes().shape(type);
    ObjectNode schema = shape.requestedSchema();
    String fingerprint = Fingerprint.elicit(key, message, schema);
    Optional<JournalEntry> recorded = journal.at(at);
    if (recorded.isPresent()) {
      JournalEntry entry = recorded.get();
      expect(entry, Kind.ELICIT, key, fingerprint);
      if (!entry.pending()) {
        position++;
        return result(entry.value(), type);
      }
    }
    Optional<JsonNode> response = responses.get(key);
    if (response.isEmpty()) {
      throw suspend(key, message, schema, fingerprint, recorded.isEmpty());
    }
    JsonNode tree = answer(key, response.get(), shape);
    if (recorded.isPresent()) {
      journal = journal.answer(tree);
    } else {
      journal = journal.append(new JournalEntry(at, Kind.ELICIT, key, fingerprint, tree));
    }
    position++;
    if (journal.encodedSize(services.wire()) > services.settings().maxJournalBytes()) {
      throw fail(
          new InvalidParams("Input response '" + LogSafe.clientString(key) + "' is too large"));
    }
    return result(tree, type);
  }

  /** Whether an unanswered elicit suspended this round. */
  public boolean suspended() {
    return suspended;
  }

  /** The JSON-RPC error this round failed with, if it did. */
  public Optional<JsonRpcException> failure() {
    return Optional.ofNullable(failure);
  }

  /** The input the round asks for, if it suspended. */
  public Optional<PendingInput> pendingInput() {
    return Optional.ofNullable(pendingInput);
  }

  /** The journal's size in bytes, if a call took it over the size cap. */
  public OptionalInt overCap() {
    return overCap;
  }

  /** The journal as this round has left it. */
  Journal journal() {
    return journal;
  }

  /**
   * Checks, once the handler has returned, that it reached every recorded entry.
   *
   * @throws InvalidParams if a recorded entry was not reached, or the round's failure
   */
  public void requireFullyReplayed() {
    rethrowIfStopped();
    Optional<JournalEntry> unreached = journal.at(position);
    if (unreached.isPresent()) {
      throw fail(diverged(unreached.get(), "the end of the handler"));
    }
  }

  private void rethrowIfStopped() {
    if (stop != null) {
      throw stop;
    }
  }

  private static String validate(String name) {
    if (!NAME.matcher(name).matches()) {
      throw new IllegalArgumentException(
          "A name must match [A-Za-z0-9_.-]{1,64}, but was '" + LogSafe.clientString(name) + "'");
    }
    return name;
  }

  private void requireOutsideStep() {
    if (inStep) {
      throw new IllegalStateException("steps cannot nest");
    }
  }

  private <T> T run(StepKey key, Function<StepKey, T> work) {
    inStep = true;
    try {
      return work.apply(key);
    } finally {
      inStep = false;
    }
  }

  private JsonNode write(String name, Object value) {
    try {
      // A null value is written as JSON null.
      return services.binding().valueToTree(value);
    } catch (JacksonException e) {
      throw notRoundTripped(name, e);
    }
  }

  private <T> T read(String name, JsonNode tree, JavaType type) {
    try {
      return services.binding().treeToValue(tree, type);
    } catch (JacksonException e) {
      throw notRoundTripped(name, e);
    }
  }

  private static IllegalStateException notRoundTripped(String name, JacksonException cause) {
    return new IllegalStateException(
        "The result of step '"
            + name
            + "' does not round-trip through the application's JsonMapper",
        cause);
  }

  /**
   * Checks that the recorded entry is what was reached. The fingerprint covers the kind and the
   * name, so comparing it compares all three.
   */
  private void expect(JournalEntry entry, Kind kind, String name, String fingerprint) {
    if (!entry.fingerprint().equals(fingerprint)) {
      throw fail(diverged(entry, kind.wireName() + " '" + name + "'"));
    }
  }

  private static InvalidParams diverged(JournalEntry entry, String reached) {
    return new InvalidParams(
        "Replay diverged at journal entry "
            + entry.position()
            + ": expected "
            + entry.kind().wireName()
            + " '"
            + entry.name()
            + "', reached "
            + reached);
  }

  /** The recorded answer: the action, and for an accept the bound record written back. */
  private JsonNode answer(String key, JsonNode response, ElicitationShape shape) {
    InputResponses.Answer answer;
    Object value = null;
    try {
      answer = InputResponses.answer(key, response);
      if (ACCEPT.equals(answer.action())) {
        value = shape.read(answer.content());
      }
    } catch (InvalidParams e) {
      throw fail(e);
    } catch (IllegalArgumentException e) {
      throw fail(InputResponses.invalid(key));
    }
    ObjectNode tree = services.binding().createObjectNode();
    tree.put(ACTION, answer.action());
    if (value != null) {
      tree.set(CONTENT, services.binding().valueToTree(value));
    }
    return tree;
  }

  private <T> ElicitResult<T> result(JsonNode recorded, Class<T> type) {
    return switch (recorded.get(ACTION).stringValue()) {
      case ACCEPT -> new Accepted<>(services.binding().treeToValue(recorded.get(CONTENT), type));
      case DECLINE -> new Declined<>();
      default -> new Cancelled<>();
    };
  }

  private RuntimeException suspend(
      String key, String message, ObjectNode schema, String fingerprint, boolean fresh) {
    requireElicitation();
    if (fresh) {
      journal = journal.append(new JournalEntry(position, Kind.ELICIT, key, fingerprint, null));
    }
    checkCap();
    Map<String, Object> requestedSchema =
        services
            .wire()
            .convertValue(
                schema,
                services
                    .wire()
                    .getTypeFactory()
                    .constructMapType(Map.class, String.class, Object.class));
    pendingInput =
        new PendingInput(
            key, ElicitRequest.of(ElicitRequestFormParams.of(message, requestedSchema)));
    suspended = true;
    stop = new InputRequiredSignal();
    return stop;
  }

  /**
   * Checks that this request's client can answer a form elicitation. An {@code elicitation} object
   * with neither mode counts as form support.
   */
  private void requireElicitation() {
    JsonNode elicitation = clientCapabilities == null ? null : clientCapabilities.get(ELICITATION);
    if (elicitation == null || !elicitation.isObject()) {
      throw fail(missingCapability(false));
    }
    if (elicitation.has(URL) && !elicitation.has(FORM)) {
      throw fail(missingCapability(true));
    }
  }

  private ProtocolError missingCapability(boolean form) {
    ObjectNode data = services.wire().createObjectNode();
    ObjectNode elicitation = data.putObject("requiredCapabilities").putObject(ELICITATION);
    if (form) {
      elicitation.putObject(FORM);
    }
    return new ProtocolError(
        ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, "Missing required client capability", data);
  }

  private void checkCap() {
    int size = journal.encodedSize(services.wire());
    if (size > services.settings().maxJournalBytes()) {
      overCap = OptionalInt.of(size);
      stop = new IllegalStateException("The journal is over clew.replay.max-journal-size");
      throw stop;
    }
  }

  private JsonRpcException fail(JsonRpcException e) {
    failure = e;
    stop = e;
    return e;
  }
}
