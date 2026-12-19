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
import org.jwcarman.clew.api.ElicitOptions;
import org.jwcarman.clew.api.ElicitResult;
import org.jwcarman.clew.api.ElicitResult.Accepted;
import org.jwcarman.clew.api.ElicitResult.Cancelled;
import org.jwcarman.clew.api.ElicitResult.Declined;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.internal.NativeImage;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ProtocolError;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import org.jwcarman.clew.model.ElicitRequest;
import org.jwcarman.clew.model.ElicitRequestFormParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.node.ArrayNode;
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
 * <p>A round that suspends, hands off, fails or goes over the journal size cap remembers it: every
 * later call throws the same exception again, so a handler that catches and swallows one still gets
 * the right outcome when the round is settled. Every {@link JsonRpcException} the round throws is
 * its {@link #failure()}.
 *
 * <p>A round that hands off to a task stops at the first step that is not already journaled, before
 * its work runs ({@link #handedOff()}); elicits before it are answered or suspend as usual. A
 * task's own round ({@link #forTask}) never hands off: it runs over the task's journal, has the
 * task's cap, and gives the journal to its {@link Recorder} each time it grows.
 *
 * <p>The size cap is checked whenever the journal grows. A step or a suspending elicit that takes
 * it over the cap stops the round ({@link #overCap()}). An answer that does, even a decline on a
 * nearly full journal, is reported to the client as -32602 {@code Input response '<key>' is too
 * large} against that answer.
 *
 * <p>Each elicit in an execution needs its own name: reaching a name the journal already holds for
 * an earlier elicit throws {@link IllegalArgumentException}, so one answer is never taken for two
 * questions.
 *
 * <p>A round belongs to one request and is not thread-safe.
 */
public final class Round {

  private static final Logger LOG = LoggerFactory.getLogger(Round.class);
  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
  private static final String ACTION = "action";
  private static final String SERVICES_ARG = "services";
  private static final String CONTENT = "content";
  private static final String ACCEPT = "accept";
  private static final String DECLINE = "decline";
  private static final String ELICITATION = "elicitation";
  private static final String FORM = "form";
  private static final String URL = "url";
  private static final String REPLAY_CAP = "clew.replay.max-journal-size";
  private static final String TASK_CAP = "clew.tasks.max-journal-size";

  private final Services services;
  private final ExactJson exact;
  private final String executionId;
  private final JsonNode arguments;
  private final JsonNode sealedArguments;
  private final InputResponses responses;
  private final ObjectNode clientCapabilities;
  private final Mode mode;
  private Journal journal;
  private int position;
  private boolean inStep;
  private FailedStep failedStep;
  private boolean warnedCaughtFailure;
  private boolean suspended;
  private boolean handedOff;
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
   * @param observations where executed steps and task rounds are observed
   */
  public record Services(
      ElicitationShapes shapes,
      ObjectMapper binding,
      ObjectMapper wire,
      ReplaySettings settings,
      ClewObservations observations) {

    /** Checks that every service is present. */
    public Services {
      Objects.requireNonNull(shapes, "shapes");
      Objects.requireNonNull(binding, "binding");
      Objects.requireNonNull(wire, "wire");
      Objects.requireNonNull(settings, "settings");
      Objects.requireNonNull(observations, "observations");
    }

    /** Services that observe nothing. */
    public Services(
        ElicitationShapes shapes,
        ObjectMapper binding,
        ObjectMapper wire,
        ReplaySettings settings) {
      this(shapes, binding, wire, settings, ClewObservations.NOOP);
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
   * Receives a task round's journal each time it grows.
   *
   * <p>It is called before the handler continues: after a fresh step is recorded and after an
   * answer is recorded, once the size cap has been checked. A journal over the cap and the pending
   * elicit of a suspension are not given to it; the round's owner reads those from the round.
   */
  @FunctionalInterface
  public interface Recorder {

    /**
     * Records the journal.
     *
     * @param journal the whole journal: a new array that the recorder may keep, but its entry
     *     objects and their value nodes are shared with the round and the arrays recorded before,
     *     and must never be changed
     */
    void recordJournal(ArrayNode journal);
  }

  /**
   * What a task's round begins from.
   *
   * @param executionId the task's execution ID, carried in every {@link StepKey}
   * @param journal the task's journal, as {@link #journalJson()} gave it; it is read, never changed
   * @param inputResponses the task's {@code inputResponses} object; null for none
   * @param clientCapabilities the client capabilities of the request that created the task; null
   *     counts as none
   * @param arguments the arguments the handler binds, as the handing-off round's {@link
   *     #arguments()} gave them
   */
  public record TaskInputs(
      String executionId,
      ArrayNode journal,
      JsonNode inputResponses,
      ObjectNode clientCapabilities,
      JsonNode arguments) {

    /**
     * Checks that the execution ID, journal and arguments are present.
     *
     * @throws IllegalArgumentException if the input responses are present but not an object
     */
    public TaskInputs {
      Objects.requireNonNull(executionId, "executionId");
      Objects.requireNonNull(journal, "journal");
      Objects.requireNonNull(arguments, "arguments");
      if (inputResponses != null && !inputResponses.isObject()) {
        throw new IllegalArgumentException("inputResponses must be an object");
      }
    }
  }

  /**
   * What a round runs over.
   *
   * @param executionId the execution's ID, carried in every {@link StepKey}
   * @param journal the journal of earlier rounds; empty for a fresh execution
   * @param responses the client's answers in this request
   * @param clientCapabilities this request's client capabilities; null counts as none
   * @param arguments the request's arguments as the wire mapper parsed them, which the handler
   *     binds
   * @param sealedArguments the request's arguments in exact canonical form, which the next token
   *     seals
   */
  record Execution(
      String executionId,
      Journal journal,
      InputResponses responses,
      ObjectNode clientCapabilities,
      JsonNode arguments,
      JsonNode sealedArguments) {

    /** Checks that every value but the capabilities is present. */
    Execution {
      Objects.requireNonNull(executionId, "executionId");
      Objects.requireNonNull(arguments, "arguments");
      Objects.requireNonNull(sealedArguments, "sealedArguments");
      Objects.requireNonNull(journal, "journal");
      Objects.requireNonNull(responses, "responses");
    }
  }

  /**
   * How a round treats its calls.
   *
   * @param ephemeralMethod the method of a round with no carrier; null for a journaled round
   * @param handOff whether the first step that is not journaled hands off to a task
   * @param maxJournalBytes the journal size cap
   * @param capProperty the property that sets the cap, named when the journal goes over it
   * @param recorder receives the journal as it grows; null for none
   */
  private record Mode(
      String ephemeralMethod,
      boolean handOff,
      int maxJournalBytes,
      String capProperty,
      Recorder recorder) {}

  /**
   * A round over {@code recorded}.
   *
   * @param services the round's services
   * @param executionId the execution's ID, carried in every {@link StepKey}
   * @param recorded the journal of earlier rounds; empty for a fresh execution
   * @param responses the client's answers in this request
   * @param clientCapabilities this request's client capabilities; null counts as none
   * @param arguments the request's arguments, which the handler binds and the next token seals
   */
  Round(
      Services services,
      String executionId,
      Journal recorded,
      InputResponses responses,
      ObjectNode clientCapabilities,
      JsonNode arguments) {
    this(services, executionId, recorded, responses, clientCapabilities, arguments, arguments);
  }

  /**
   * A round over {@code recorded} whose bound and sealed arguments differ.
   *
   * @param services the round's services
   * @param executionId the execution's ID, carried in every {@link StepKey}
   * @param recorded the journal of earlier rounds; empty for a fresh execution
   * @param responses the client's answers in this request
   * @param clientCapabilities this request's client capabilities; null counts as none
   * @param arguments the request's arguments as the wire mapper parsed them, which the handler
   *     binds
   * @param sealedArguments the request's arguments in exact canonical form, which the next token
   *     seals
   */
  Round(
      Services services,
      String executionId,
      Journal recorded,
      InputResponses responses,
      ObjectNode clientCapabilities,
      JsonNode arguments,
      JsonNode sealedArguments) {
    this(
        services,
        new Execution(
            executionId, recorded, responses, clientCapabilities, arguments, sealedArguments),
        false);
  }

  /**
   * A round of a request, which may hand off to a task.
   *
   * @param services the round's services
   * @param execution what the round runs over
   * @param handOff whether the first step that is not journaled hands off to a task
   */
  Round(Services services, Execution execution, boolean handOff) {
    this(
        services,
        execution,
        new Mode(
            null,
            handOff,
            Objects.requireNonNull(services, SERVICES_ARG).settings().maxJournalBytes(),
            REPLAY_CAP,
            null));
  }

  private Round(Services services, Execution execution, Mode mode) {
    this.services = Objects.requireNonNull(services, SERVICES_ARG);
    this.exact = new ExactJson(services.wire());
    this.executionId = execution.executionId();
    this.arguments = execution.arguments();
    this.sealedArguments = execution.sealedArguments();
    this.journal = execution.journal();
    this.responses = execution.responses();
    this.clientCapabilities = execution.clientCapabilities();
    this.mode = mode;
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
    ObjectNode none = services.wire().createObjectNode();
    return new Round(
        services,
        new Execution(
            ExecutionIds.newId(), Journal.empty(), InputResponses.none(), null, none, none),
        new Mode(method, false, services.settings().maxJournalBytes(), REPLAY_CAP, null));
  }

  /**
   * A round of a task: over the task's journal, with the task's answers, capped at {@code
   * maxJournalBytes}, giving the journal to {@code recorder} each time it grows. It never hands
   * off.
   *
   * @param services the round's services; their journal cap is not used
   * @param inputs the task's execution ID, journal, answers, client capabilities and arguments
   * @param maxJournalBytes the task journal's size cap
   * @param recorder receives the journal as it grows
   * @throws IllegalArgumentException if the cap is not positive or the journal is malformed
   */
  public static Round forTask(
      Services services, TaskInputs inputs, int maxJournalBytes, Recorder recorder) {
    Objects.requireNonNull(services, SERVICES_ARG);
    Objects.requireNonNull(inputs, "inputs");
    Objects.requireNonNull(recorder, "recorder");
    if (maxJournalBytes <= 0) {
      throw new IllegalArgumentException(TASK_CAP + ": must be positive");
    }
    return new Round(
        services,
        new Execution(
            inputs.executionId(),
            Journal.fromJson(inputs.journal()),
            InputResponses.of(inputs.inputResponses()),
            inputs.clientCapabilities(),
            inputs.arguments(),
            inputs.arguments()),
        new Mode(null, false, maxJournalBytes, TASK_CAP, recorder));
  }

  /** The execution's ID. */
  public String executionId() {
    return executionId;
  }

  /**
   * The arguments the handler binds: this request's arguments as clew's wire mapper parses them,
   * written and read back once, so the application's mapper decides every untyped number's Java
   * type ({@code 1.5} in a {@code Map<String, Object>} is a {@code Double}). A retry's arguments
   * have been compared with the token's exactly, so every round of an execution binds the same
   * values. A number too large for a {@code double}, for one, is the string {@code "Infinity"} here
   * in every round, the first included. An ephemeral round has an empty object. The tree is shared:
   * read it, do not change it.
   */
  public JsonNode arguments() {
    return arguments;
  }

  /**
   * The arguments the next token seals: the request's arguments in their exact canonical form, as a
   * token opens them, so a retry is compared with them exactly.
   */
  JsonNode sealedArguments() {
    return sealedArguments;
  }

  /**
   * Runs or replays a step.
   *
   * <p>A recorded step returns its recorded value read back into {@code type}. A fresh step runs
   * {@code work}, has the binding mapper write the result, passes that through the wire as a token
   * carries it, records what reads back and returns a copy read from that record, so every round,
   * the first included, sees the same value: a {@code BigDecimal} of {@code 12.50} is {@code 12.50}
   * in each. If {@code work} throws, nothing is recorded. Catching a step's failure and then making
   * another journaled call (step or elicit) always diverges on the next round (retrying the same
   * step is fine). To fall back, do it inside the step's work, or let the failure propagate; a
   * round that catches and continues logs one WARN. In a round that hands off to a task, a step
   * with no recorded entry runs nothing: it stops the round with the handoff.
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
    if (mode.ephemeralMethod() == null) {
      String fingerprint = Fingerprint.step(name, javaType.toCanonical());
      Optional<JournalEntry> recorded = journal.at(at);
      if (recorded.isPresent()) {
        JournalEntry entry = recorded.get();
        expect(entry, Kind.STEP, name, fingerprint);
        position++;
        return read(name, entry.value(), javaType, type);
      }
      if (mode.handOff()) {
        handedOff = true;
        stop = new TaskHandoffSignal();
        throw stop;
      }
      JsonNode tree;
      T copy;
      boolean completed = false;
      try {
        // A result that does not round-trip fails the step as its work throwing does.
        tree = write(name, run(new StepKey(executionId, name, at), work), type);
        copy = read(name, tree, javaType, type);
        completed = true;
      } finally {
        if (!completed) {
          failedStep = new FailedStep(name, fingerprint, at);
        }
      }
      append(new JournalEntry(at, Kind.STEP, name, fingerprint, tree));
      position++;
      checkCap();
      recordJournal();
      return copy;
    }
    T result = run(new StepKey(executionId, name, at), work);
    position++;
    return read(name, write(name, result, type), javaType, type);
  }

  /**
   * Replays an elicit, takes the client's answer to it, or suspends the round to ask for one.
   *
   * @param name the input request's key, matching {@code [A-Za-z0-9_.-]{1,64}}; null means {@code
   *     elicit-<position>}
   * @param message the message shown to the user
   * @param type the record the user fills in
   * @return the user's answer
   * @throws IllegalArgumentException if the name is invalid, an earlier elicit in this execution
   *     used it, or the type cannot be elicited
   * @throws IllegalStateException if the round is ephemeral, if called inside a step's work, if the
   *     answer does not round-trip through the binding mapper, or if the journal goes over the size
   *     cap
   * @throws InvalidParams if the round diverges, or the answer is invalid or too large
   * @throws ProtocolError -32021 if the client cannot be asked
   */
  public <T> ElicitResult<T> elicit(String name, String message, Class<T> type) {
    return elicit(name, message, type, ElicitOptions.create());
  }

  /**
   * Replays an elicit as {@link #elicit(String, String, Class)} does, with {@code options} merged
   * into the form for this round. The options are not part of the elicit's identity: a journal
   * recorded under other options still replays, and the answer is checked against the options of
   * the round that takes it.
   *
   * @param options the defaults and choices
   * @throws IllegalArgumentException as {@link #elicit(String, String, Class)}, and if the options
   *     name a component the type does not have, put choices on a component that cannot have them,
   *     or give a default that does not fit
   */
  public <T> ElicitResult<T> elicit(
      String name, String message, Class<T> type, ElicitOptions options) {
    rethrowIfStopped();
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(options, "options");
    if (mode.ephemeralMethod() != null) {
      throw new IllegalStateException("Elicitation is not available in " + mode.ephemeralMethod());
    }
    int at = position;
    String key = name == null ? "elicit-" + at : validate(name);
    requireOutsideStep();
    requireUnused(key, at);
    ElicitationShape shape = services.shapes().shape(type);
    ObjectNode schema = shape.requestedSchema(options);
    // Identity is the type's own form: choices and defaults may change from round to round.
    String fingerprint = Fingerprint.elicit(key, message, shape.identitySchema());
    Optional<JournalEntry> recorded = journal.at(at);
    if (recorded.isPresent()) {
      JournalEntry entry = recorded.get();
      expect(entry, Kind.ELICIT, key, fingerprint);
      if (!entry.pending()) {
        position++;
        return result(key, entry.value(), type);
      }
    }
    Optional<JsonNode> response = responses.get(key);
    if (response.isEmpty()) {
      throw suspend(key, message, schema, fingerprint, recorded.isEmpty());
    }
    JsonNode tree = answer(key, response.get(), shape, options);
    if (recorded.isPresent()) {
      journal = journal.answer(tree);
    } else {
      append(new JournalEntry(at, Kind.ELICIT, key, fingerprint, tree));
    }
    position++;
    if (journal.encodedSize(services.wire()) > mode.maxJournalBytes()) {
      throw fail(
          new InvalidParams("Input response '" + LogSafe.clientString(key) + "' is too large"));
    }
    recordJournal();
    return result(key, tree, type);
  }

  /**
   * Whether the round is still replaying its journal: a recorded entry lies ahead of the handler's
   * next step or elicit. Call it on the handler's thread.
   */
  public boolean replaying() {
    return journal.at(position).isPresent();
  }

  /** Whether an unanswered elicit suspended this round. */
  public boolean suspended() {
    return suspended;
  }

  /** The JSON-RPC error this round failed with, if it did. */
  public Optional<JsonRpcException> failure() {
    return Optional.ofNullable(failure);
  }

  /**
   * Whether the round reached a step that is not journaled and handed off to a task. The step's
   * work did not run.
   */
  public boolean handedOff() {
    return handedOff;
  }

  /**
   * Whether the round has stopped: it suspended, failed, went over the size cap, handed off, or its
   * recorder failed. Every later step or elicit rethrows what stopped it.
   */
  public boolean stopped() {
    return stop != null;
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
   * The journal as this round has left it, as clew's wire JSON: a new tree on each call. The values
   * in it are shared with the round: keep it, but do not change it.
   */
  public ArrayNode journalJson() {
    return journal.toJson(services.wire());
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

  /**
   * Appends a fresh entry. If a step failed at this position earlier in the round and its failure
   * was caught, a different call journaled in its place makes the next round diverge: that is
   * warned about, once per round.
   */
  private void append(JournalEntry entry) {
    journal = journal.append(entry);
    if (failedStep != null
        && !warnedCaughtFailure
        && failedStep.position() == entry.position()
        && !failedStep.fingerprint().equals(entry.fingerprint())) {
      warnedCaughtFailure = true;
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "Step '{}' failed and was caught, then '{}' was journaled at the same position; the"
                + " next round will diverge. Fall back inside the step's work or let the failure"
                + " propagate.",
            LogSafe.clientString(failedStep.name()),
            LogSafe.clientString(entry.name()));
      }
    }
  }

  /** The latest fresh step whose work threw in this round. */
  private record FailedStep(String name, String fingerprint, int position) {}

  /** Runs a step's work, observed as an executed step. */
  private <T> T run(StepKey key, Function<StepKey, T> work) {
    inStep = true;
    try {
      return services.observations().observeStep(key.name(), () -> work.apply(key));
    } finally {
      inStep = false;
    }
  }

  /**
   * The value as the journal records it: written by the binding mapper, then passed through the
   * wire as a token carries it, so it is the tree every later round reads.
   */
  private JsonNode write(String name, Object value, Type type) {
    try {
      // A null value is written as JSON null.
      return exact.canonical(services.binding().valueToTree(value));
    } catch (JacksonException e) {
      throw notRoundTripped(name, type, e);
    }
  }

  private <T> T read(String name, JsonNode tree, JavaType javaType, Type type) {
    // A tree type is returned as the tree itself, so the handler gets a copy of the journal's.
    JsonNode source = javaType.isTypeOrSubTypeOf(JsonNode.class) ? tree.deepCopy() : tree;
    try {
      return services.binding().treeToValue(source, javaType);
    } catch (JacksonException e) {
      throw notRoundTripped(name, type, e);
    }
  }

  /**
   * The step's result does not round-trip. In a native image, a type Jackson cannot describe is
   * most likely one the handler names only in its body, so the error names it and the fix.
   */
  private static IllegalStateException notRoundTripped(
      String name, Type type, JacksonException cause) {
    if (NativeImage.inImage() && cause instanceof InvalidDefinitionException) {
      return NativeImage.missingBinding(type, cause);
    }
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
      String reached = kind.wireName() + " '" + name + "'";
      if (entry.kind() == kind && entry.name().equals(name)) {
        reached += kind == Kind.STEP ? " (result type differs)" : " (message or schema differs)";
      }
      throw fail(diverged(entry, reached));
    }
  }

  /** Checks that no earlier elicit in this execution used {@code key}. */
  private void requireUnused(String key, int at) {
    for (int i = 0; i < at; i++) {
      JournalEntry earlier = journal.at(i).orElseThrow();
      if (earlier.kind() == Kind.ELICIT && earlier.name().equals(key)) {
        throw new IllegalArgumentException(
            "Elicit name '"
                + LogSafe.clientString(key)
                + "' is already used in this execution; give each elicit a distinct name");
      }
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

  /**
   * The recorded answer: the action, and for an accept the bound record written back by the binding
   * mapper. It is passed through the wire as a token carries it, so the first round reads the tree
   * every later round reads.
   */
  private JsonNode answer(
      String key, JsonNode response, ElicitationShape shape, ElicitOptions options) {
    InputResponses.Answer answer;
    Object value = null;
    try {
      answer = InputResponses.answer(key, response);
      if (ACCEPT.equals(answer.action())) {
        value = shape.read(answer.content(), options);
      }
    } catch (InvalidParams e) {
      throw fail(e);
    } catch (IllegalArgumentException e) {
      // The shape's messages name properties and types, never the client's values.
      LOG.debug("Input response '{}' rejected: {}", LogSafe.clientString(key), e.getMessage());
      throw fail(InputResponses.invalid(key));
    }
    ObjectNode tree = services.binding().createObjectNode();
    tree.put(ACTION, answer.action());
    if (value != null) {
      try {
        tree.set(CONTENT, services.binding().valueToTree(value));
        return exact.canonical(tree);
      } catch (JacksonException e) {
        throw answerNotRoundTripped(key, e);
      }
    }
    return tree;
  }

  /**
   * The recorded answer as the user's result. The content was written by the binding mapper from a
   * record it built, so a failure to read it back is the application's fault (an asymmetric mapper,
   * or a record whose checks changed), not the client's: a handler failure, as for a step.
   */
  private <T> ElicitResult<T> result(String key, JsonNode recorded, Class<T> type) {
    return switch (recorded.get(ACTION).stringValue()) {
      case ACCEPT -> {
        try {
          yield new Accepted<>(services.binding().treeToValue(recorded.get(CONTENT), type));
        } catch (JacksonException e) {
          throw answerNotRoundTripped(key, e);
        }
      }
      case DECLINE -> new Declined<>();
      default -> new Cancelled<>();
    };
  }

  private static IllegalStateException answerNotRoundTripped(String key, JacksonException cause) {
    return new IllegalStateException(
        "The answer to elicit '"
            + key
            + "' does not round-trip through the application's JsonMapper",
        cause);
  }

  private RuntimeException suspend(
      String key, String message, ObjectNode schema, String fingerprint, boolean fresh) {
    requireElicitation();
    if (fresh) {
      append(new JournalEntry(position, Kind.ELICIT, key, fingerprint, null));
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
    if (size > mode.maxJournalBytes()) {
      overCap = OptionalInt.of(size);
      stop = new IllegalStateException("The journal is over " + mode.capProperty());
      throw stop;
    }
  }

  /** Gives the journal to the recorder, if the round has one. */
  private void recordJournal() {
    if (mode.recorder() != null) {
      try {
        mode.recorder().recordJournal(journalJson());
      } catch (RuntimeException e) {
        // Latched like any other stop, so a handler that swallows it cannot carry on.
        stop = e;
        throw e;
      }
    }
  }

  private JsonRpcException fail(JsonRpcException e) {
    failure = e;
    stop = e;
    return e;
  }
}
