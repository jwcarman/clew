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

package org.jwcarman.clew.engine.tool;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.ParamHeaders;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.apps.AppLink;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ArgumentException;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerFailures.Translation;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.VisibleList;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.engine.internal.SchemaViolation;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewMdc;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayRequest;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.replay.TaskHandoff;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.TaskIdentity;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.task.TaskWork;
import org.jwcarman.clew.engine.task.wire.TaskResults;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.jwcarman.clew.model.tool.ListToolsResult;
import org.jwcarman.clew.model.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The {@code tools/list} and {@code tools/call} method handlers. */
public final class ToolHandlers {

  private static final String GENERIC_FAILURE = ToolResultMapper.GENERIC_FAILURE;
  private static final Logger LOG = LoggerFactory.getLogger(ToolHandlers.class);
  private static final TypeReference<Map<String, Object>> SCHEMA_TYPE = new TypeReference<>() {};

  /** An integer header: a plain decimal, optionally with a zero fraction (SEP-2243: 42.0 is 42). */
  private static final Pattern INTEGER_HEADER = Pattern.compile("-?(0|[1-9]\\d*)(\\.0+)?");

  /** The largest integer SEP-2243 allows in a header: JavaScript's 2^53 - 1. */
  private static final BigInteger MAX_SAFE_INTEGER =
      BigInteger.TWO.pow(53).subtract(BigInteger.ONE);

  /**
   * The most integer digits {@link #MAX_SAFE_INTEGER} has; a body number with more is no match,
   * judged before it is made a {@code BigInteger}, which a huge exponent would make slow.
   */
  private static final int MAX_SAFE_INTEGER_DIGITS = 16;

  /**
   * A tool argument mirrored into a header: its name, its header suffix as declared and lower-cased
   * (the request context's key), and its advertised schema type.
   */
  private record HeaderArgument(String name, String header, String key, String type) {}

  private final ToolRegistry tools;
  private final ToolResultMapper mapper;
  private final ExceptionTranslators translators;
  private final HandlerFailures failures;
  private final ObjectMapper wire;
  private final Replay replay;
  private final Tasks tasks;
  private final boolean validateInput;
  private final AppViews apps;
  private final TaskResults taskResults;
  private final Map<String, List<HeaderArgument>> headerArguments = new ConcurrentHashMap<>();
  private final Map<String, SchemaValidator> inputValidators = new ConcurrentHashMap<>();
  private final Map<String, SchemaValidator> outputValidators = new ConcurrentHashMap<>();

  /** The shape of each tool's declared result. */
  private final Map<String, ResultShape.Kind> resultKinds = new ConcurrentHashMap<>();

  // The task starts in flight on this node, added to the store's counts so this node never passes
  // a cap; nothing is held across a store call.
  private final InFlightStarts inFlight = new InFlightStarts();

  /**
   * What runs task tools as tasks.
   *
   * @param store where tasks live
   * @param runner runs this node's task executions
   * @param settings the task ttl, poll interval, lease duration and node ID
   * @param clock the time a task is created at
   */
  public record Tasks(TaskStore store, TaskRunner runner, TaskSettings settings, Clock clock) {

    /** Requires every component. */
    public Tasks {
      Objects.requireNonNull(store, "store");
      Objects.requireNonNull(runner, "runner");
      Objects.requireNonNull(settings, "settings");
      Objects.requireNonNull(clock, "clock");
    }
  }

  /**
   * How the handlers run.
   *
   * @param tasks what runs task tools as tasks; null when no tool is a task tool
   * @param validateInput whether each call's arguments are checked against the tool's advertised
   *     input schema before they are bound
   * @param apps the views tools link to: the URI each is served under, and whom the listing shows
   *     app-only tools to
   */
  public record Options(Tasks tasks, boolean validateInput, AppViews apps) {

    /** Requires the views; {@link AppViews#none()} is a server with none. */
    public Options {
      Objects.requireNonNull(apps, "apps");
    }
  }

  /**
   * Creates handlers over the registry that translate tool exceptions with {@code translators} and
   * send a protocol error through {@code failures}. {@code mapper} writes the user's values with
   * the binding mapper; {@code wire}, clew's own mapper, writes the results around them. {@code
   * replay} gives each request the round its steps and elicits run in; {@code options} says how the
   * handlers run.
   */
  public ToolHandlers(
      ToolRegistry tools,
      ToolResultMapper mapper,
      ExceptionTranslators translators,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay,
      Options options) {
    this.tools = Objects.requireNonNull(tools, "tools");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.translators = Objects.requireNonNull(translators, "translators");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
    this.tasks = options.tasks();
    this.validateInput = options.validateInput();
    this.apps = options.apps();
    this.taskResults = new TaskResults(wire);
  }

  /**
   * Registers {@code tools/list} and {@code tools/call}, or nothing when there is no tool, so a
   * server without tools answers them with method not found.
   *
   * <p>The {@code tools/list} result is built here, once, from the tools registered so far: tools
   * do not change after startup, so no request does reflection or schema conversion. Register every
   * tool before calling this: it freezes the registry, so a later registration throws.
   *
   * <p>Each tool's input schema (and, with output validation on, its output schema) is compiled
   * into a validator here, once.
   *
   * @throws IllegalStateException naming the tool, if the validator rejects one of its schemas
   */
  public void registerWith(MethodRegistry registry) {
    tools.freeze();
    if (tools.all().isEmpty()) {
      return;
    }
    for (RegisteredTool tool : tools.all()) {
      String name = tool.signature().name();
      headerArguments.put(name, headerArguments(tool));
      // A tool that advertises an output schema (generated, or by hand on an Object or a
      // CallToolResult) owes structured content matching it, whatever its method declares.
      resultKinds.put(
          name,
          tool.outputSchema() != null
              ? ResultShape.Kind.STRUCTURED
              : ResultShape.of(tool.signature()).kind());
      if (validateInput) {
        inputValidators.put(name, compile(tool, "input", tool.inputSchema()));
      }
      if (mapper.validatesOutput() && tool.outputSchema() != null) {
        outputValidators.put(name, compile(tool, "output", tool.outputSchema()));
      }
    }
    // One node is handed to every tools/list request. Nothing downstream mutates a result node (the
    // codec only wraps it), so sharing is safe; keep it that way or deep-copy per request.
    JsonNode listResult = wire.valueToTree(listToolsResult());
    List<VisibleList.Entry> entries = tools.all().stream().map(this::listEntry).toList();
    registry.register("tools/list", VisibleList.handler(listResult, "tools", entries));
    registry.register("tools/call", this::call);
  }

  /**
   * Compiles one of the tool's schemas into the validator of its arguments or its result.
   *
   * @param which {@code input} or {@code output}, for the message
   * @throws IllegalStateException naming the tool, if the validator rejects the schema
   */
  private static SchemaValidator compile(RegisteredTool tool, String which, JsonNode schema) {
    try {
      return SchemaValidator.compile(schema);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "Tool '%s' (%s): its %s schema cannot be used for validation: %s"
              .formatted(
                  tool.signature().name(), tool.signature().subject(), which, e.getMessage()),
          e);
    }
  }

  /**
   * The tool's header arguments with the type its final input schema (generated or supplied)
   * advertises for each, which is what a client encodes and what the header is checked against.
   */
  private static List<HeaderArgument> headerArguments(RegisteredTool tool) {
    List<HeaderArgument> mirrored = new ArrayList<>();
    for (HandlerParameter parameter : tool.signature().parameters()) {
      if (parameter.header() != null) {
        JsonNode type = tool.inputSchema().path("properties").path(parameter.name()).get("type");
        mirrored.add(
            new HeaderArgument(
                parameter.name(),
                parameter.header(),
                parameter.header().toLowerCase(Locale.ROOT),
                type != null && type.isString() ? type.asString() : ""));
      }
    }
    return List.copyOf(mirrored);
  }

  private ListToolsResult listToolsResult() {
    List<Tool> descriptors = tools.all().stream().map(this::descriptor).toList();
    // Spec CacheScope: "private" is reusable only within one authorization context, the least
    // sharing; "public" lets any client or intermediary serve it across contexts. Since clew does
    // not yet know whether the tools differ per caller, it picks "private".
    return new ListToolsResult(
        null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, descriptors, null);
  }

  /**
   * The tool's place in the listing: held to its gate, and, when the listing is filtered, shown
   * only to a client that renders views if the model never sees it.
   */
  private VisibleList.Entry listEntry(RegisteredTool tool) {
    AppLink link = tool.signature().app();
    return new VisibleList.Entry(
        tool.invoker(), link != null && link.appOnly() && apps.listing() == AppListing.FILTERED);
  }

  /**
   * The tool's {@code _meta}: {@code ui.resourceUri} of the view it links to, as that view is
   * served, and {@code ui.visibility} when it is not the default. Null when the tool links to no
   * view.
   */
  private Map<String, Object> meta(AppLink link) {
    return link == null ? null : Map.of("ui", ui(link));
  }

  /** The tool's {@code _meta.ui} for the view {@code link} names. */
  private Map<String, Object> ui(AppLink link) {
    Map<String, Object> ui = new LinkedHashMap<>();
    ui.put("resourceUri", apps.servedUri(link.uri()));
    if (!link.defaultVisibility()) {
      ui.put(
          "visibility",
          Arrays.stream(AppVisibility.values())
              .filter(link.visibility()::contains)
              .map(AppVisibility::wireName)
              .toList());
    }
    return ui;
  }

  private Tool descriptor(RegisteredTool tool) {
    ToolSignature sig = tool.signature();
    return new Tool(
        sig.name(),
        sig.title(),
        sig.description(),
        schema(tool.inputSchema()),
        schema(tool.outputSchema()),
        sig.annotations(),
        sig.icons().isEmpty() ? null : sig.icons(),
        meta(sig.app()));
  }

  private Map<String, Object> schema(ObjectNode node) {
    return node == null ? null : wire.convertValue(node, SCHEMA_TYPE);
  }

  private JsonNode call(JsonNode params, RequestContext ctx, ResponseSink sink) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams("tools/call params must be an object");
    }
    JsonNode name = params.get("name");
    if (name == null || !name.isString() || name.asString().isEmpty()) {
      throw new JsonRpcException.InvalidParams("tools/call requires a tool name");
    }
    // The request is observed by the tool it names, whether or not its caller may call it.
    Optional<RegisteredTool> named = tools.find(name.asString());
    named.ifPresent(found -> replay.observations().targetNamed(found.signature().name()));
    // The gate comes first: a tool the caller may not use is as absent as an unknown one, and so
    // answers before any header or schema check could tell them apart.
    RegisteredTool tool =
        named
            .filter(found -> found.invoker().admits(ctx.identity()))
            .orElseThrow(() ->
                new JsonRpcException.InvalidParams(
                    "Unknown tool: " + LogSafe.clientString(name.asString())));
    // The engine's MDC scope around the request puts back what was there before.
    MDC.put(ClewMdc.TOOL, tool.signature().name());
    JsonNode arguments = params.get("arguments");
    if (arguments == null) {
      arguments = wire.createObjectNode();
    } else if (!arguments.isObject()) {
      throw new JsonRpcException.InvalidParams("tools/call arguments must be an object");
    }
    if (ctx.carriesHeaders()) {
      requireHeaders(
          headerArguments.getOrDefault(tool.signature().name(), List.of()),
          arguments,
          ctx.paramHeaders());
    }
    Optional<String> invalid = invalidArguments(tool, arguments);
    if (invalid.isPresent()) {
      return render(tool, () -> ToolResultMapper.error(invalid.get()));
    }
    ReplayRequest request =
        ReplayRequest.of("tools/call", tool.signature().name(), arguments, params);
    Optional<ClewTask> task = tool.taskOptions();
    if (task.isPresent()) {
      // Decided per request, from this request's capabilities; a legacy task param plays no part.
      if (TasksExtension.declared(clientCapabilities(ctx))) {
        return callAsTask(tool, task.get(), request, ctx, sink);
      }
      if (task.get().required()) {
        throw TasksExtension.missing();
      }
    }
    Round round = replay.begin(request, ctx, false);
    String label = label(tool.signature().name());
    return execute(
        tool,
        round.arguments(),
        context(tool, round, ctx, sink),
        thrown -> replay.settle(round, request, ctx, label, thrown == null, null));
  }

  /**
   * Calls a task tool for a client that declared the tasks extension. The call runs synchronously,
   * its elicits answered in ordinary rounds, until its first step that is not already journaled;
   * that step hands off to a task, and the call answers with the task. A tool that returns first
   * gives its result, and one that cannot step hands off before it runs.
   */
  private JsonNode callAsTask(
      RegisteredTool tool,
      ClewTask options,
      ReplayRequest request,
      RequestContext ctx,
      ResponseSink sink) {
    Round round = replay.begin(request, ctx, true);
    TaskHandoff handoff = (handedOff, req, context) -> startTask(tool, options, handedOff, context);
    if (tool.signature().parameters().stream().noneMatch(HandlerParameter::isContext)) {
      return handoff.start(round, request, ctx);
    }
    String label = label(tool.signature().name());
    return execute(
        tool,
        round.arguments(),
        context(tool, round, ctx, sink),
        thrown -> replay.settle(round, request, ctx, label, thrown == null, handoff));
  }

  /**
   * Creates the task a round handed off to and starts it on this node. The record is stored before
   * the result is built, so a {@code tasks/get} for it resolves as soon as the client has the ID.
   * The task keeps the round's execution ID, bound arguments and journal, and takes everything else
   * it needs (the caller's identity key as its owner, the caller's whole identity in its
   * attributes, the client's capabilities) from the request now, since a node that takes it over
   * has no request.
   *
   * <p>The active-task caps are checked first, so a refused call stores nothing. Each start is
   * reserved on this node before the count and released once the create returns or throws, and the
   * check adds the starts in flight ahead of it to the count, so concurrent calls on this node
   * cannot pass a cap together; only calls racing on other nodes at the same instant can, by about
   * one each. Nothing is locked: no call waits on another's store round trip.
   */
  private JsonNode startTask(
      RegisteredTool tool, ClewTask options, Round round, RequestContext ctx) {
    TaskSettings settings = tasks.settings();
    Instant now = tasks.clock().instant();
    TaskRequest request =
        new TaskRequest(
            tool.signature().name(),
            round.arguments(),
            clientCapabilities(ctx),
            ctx.principal(),
            TaskIdentity.attributes(ctx.identity(), wire),
            options.onTakeover(),
            now,
            settings.ttl());
    TaskRecord initial =
        TaskRecord.of(TaskIds.newId(), round.executionId(), request, round.journalJson());
    TaskRecord created;
    try (InFlightStarts.Reservation start = inFlight.reserve(ctx.principal())) {
      requireRoomForTask(ctx.principal(), now, start);
      // The runner stores the task and runs it, or leaves it to a takeover when this node is full.
      created = tasks.runner().handOff(initial, taskWork(tool));
    }
    return taskResults.created(created, settings);
  }

  /**
   * Refuses a new task when its owner, or the cluster, already has as many active tasks as the caps
   * allow, counting the starts this node had in flight ahead of {@code start} as active: this node
   * never passes a cap, and calls racing on other nodes at the same instant can, by about one per
   * node. A start counted both by the store and in flight only makes the check conservative.
   *
   * @throws JsonRpcException.ProtocolError -32000 "Too many active tasks" over either cap
   */
  private void requireRoomForTask(String owner, Instant now, InFlightStarts.Reservation start) {
    TaskSettings settings = tasks.settings();
    ActiveCounts active = tasks.store().countActive(owner, now);
    long ownerActive = active.owner() + start.ownerAhead();
    long totalActive = active.total() + start.totalAhead();
    if (ownerActive >= settings.maxActivePerOwner() || totalActive >= settings.maxActive()) {
      LOG.debug(
          "Refused a task: {} active or starting for its owner (cap {}), {} in all (cap {})",
          ownerActive,
          settings.maxActivePerOwner(),
          totalActive,
          settings.maxActive());
      throw new JsonRpcException.ProtocolError(
          ErrorCodes.TOO_MANY_ACTIVE_TASKS, ErrorCodes.TOO_MANY_ACTIVE_TASKS_MESSAGE);
    }
  }

  /**
   * The work of the task tool named {@code toolName}, for resuming or taking over one of its tasks;
   * null if no task tool has that name.
   */
  public TaskWork workFor(String toolName) {
    return tools
        .find(toolName)
        .filter(tool -> tool.taskOptions().isPresent())
        .map(this::taskWork)
        .orElse(null);
  }

  /**
   * A task tool's work: it invokes the tool with the task's own arguments, in the task's context,
   * and maps the value or the exception as a plain call does. Everything comes from the record and
   * the context, never from a request, so it runs as well on a node that took the task over. The
   * round's own stops are left to the runner, which reads them from the round.
   */
  private TaskWork taskWork(RegisteredTool tool) {
    return (task, context) -> {
      // The runner always gives a handler context, which carries the task's round.
      Round round = ((HandlerContext) context).round();
      return execute(
          tool,
          task.request().arguments(),
          context,
          thrown -> {
            if (thrown == null) {
              round.requireFullyReplayed();
            } else if (round.stopped()) {
              throw thrown;
            }
            return Optional.empty();
          });
    };
  }

  private static ObjectNode clientCapabilities(RequestContext ctx) {
    return ctx.meta() == null ? null : ctx.meta().clientCapabilities();
  }

  private HandlerContext context(
      RegisteredTool tool, Round round, RequestContext ctx, ResponseSink sink) {
    return new HandlerContext(
        ctx.identity(),
        ctx.meta() == null ? null : ctx.meta().progressToken(),
        sink,
        "Tool '" + tool.signature().name() + "'",
        wire,
        round);
  }

  /**
   * Decision 2: the arguments as sent must match the advertised input schema before anything binds
   * them, so the tool never sees a call its schema forbids. A violation answers the model, not the
   * client, so it is an {@code isError} result listing every violation.
   */
  private Optional<String> invalidArguments(RegisteredTool tool, JsonNode arguments) {
    SchemaValidator validator = inputValidators.get(tool.signature().name());
    if (validator == null) {
      return Optional.empty();
    }
    List<SchemaViolation> violations = validator.validate(arguments);
    if (violations.isEmpty()) {
      return Optional.empty();
    }
    // One line per violation (see SchemaValidator#describe).
    String text = SchemaValidator.describe(violations);
    LOG.debug(
        "Tool '{}': the arguments do not match its input schema; the model was told:\n{}",
        tool.signature().name(),
        text);
    return Optional.of(text);
  }

  /**
   * SEP-2243: every argument mirrored into an {@code Mcp-Param-*} header must agree with it, before
   * the tool runs. An argument with a value needs a header carrying the same value; an absent or
   * null argument needs no header. Messages name the header and argument but never echo a value.
   *
   * @throws JsonRpcException.ProtocolError -32020 if a header is missing, unexpected, malformed or
   *     different
   */
  private static void requireHeaders(
      List<HeaderArgument> mirrored, JsonNode arguments, Map<String, String> headers) {
    for (HeaderArgument mirror : mirrored) {
      String header = ParamHeaders.PREFIX + mirror.header();
      String argument = "arguments." + mirror.name();
      JsonNode value = arguments.get(mirror.name());
      String raw = headers.get(mirror.key());
      boolean hasValue = value != null && !value.isNull();
      if (raw == null) {
        if (hasValue) {
          throw headerMismatch(header + " header is missing, but " + argument + " has a value");
        }
        continue;
      }
      if (!hasValue) {
        throw headerMismatch(header + " header is present, but " + argument + " has no value");
      }
      Optional<String> decoded = ParamHeaders.decode(raw);
      if (decoded.isEmpty()) {
        throw headerMismatch(header + " header value is malformed");
      }
      if (!matches(mirror.type(), value, decoded.get())) {
        throw headerMismatch(header + " header does not match " + argument);
      }
    }
  }

  /**
   * Whether a header carries {@code value}, judged by the argument's advertised schema type, so the
   * header and the bound value cannot differ: a string (or enum) must be a JSON string equal to the
   * header; a boolean must be a JSON boolean written {@code true} or {@code false}; an integer must
   * be a JSON number with an integral value within the JavaScript safe range, and the header a
   * plain decimal ({@code 42} or {@code 42.0}, no exponent, sign {@code +} or leading zero) of the
   * same value.
   */
  private static boolean matches(String type, JsonNode value, String header) {
    return switch (type) {
      case "string" -> value.isString() && value.asString().equals(header);
      case "boolean" -> value.isBoolean() && String.valueOf(value.asBoolean()).equals(header);
      case "integer" -> integerMatches(value, header);
      default -> false;
    };
  }

  private static boolean integerMatches(JsonNode value, String header) {
    // Only a double or float node can be non-finite; a big decimal beyond the double range
    // cannot be read as a double, so it is judged by its digits below.
    if (!value.isNumber()
        || ((value.isDouble() || value.isFloat()) && !Double.isFinite(value.doubleValue()))
        || !INTEGER_HEADER.matcher(header).matches()) {
      return false;
    }
    BigDecimal body = value.decimalValue();
    // A zero has no integer digits, whatever its exponent (0E+100: precision 1, scale -100).
    if ((body.signum() != 0 && body.precision() - body.scale() > MAX_SAFE_INTEGER_DIGITS)
        || body.stripTrailingZeros().scale() > 0) {
      return false;
    }
    BigInteger number = body.toBigInteger();
    return number.abs().compareTo(MAX_SAFE_INTEGER) <= 0
        && new BigDecimal(header).toBigInteger().equals(number);
  }

  private static JsonRpcException.ProtocolError headerMismatch(String message) {
    return new JsonRpcException.ProtocolError(ErrorCodes.HEADER_MISMATCH, message);
  }

  /**
   * Settles a round once its tool has returned or thrown, before the value or the exception is
   * mapped.
   */
  @FunctionalInterface
  private interface Settler {

    /**
     * Settles the round.
     *
     * @param thrown what the tool threw, or null if it returned
     * @return the result that answers instead of the tool's own, if any
     */
    Optional<JsonNode> settle(RuntimeException thrown);
  }

  /**
   * Runs the tool and settles its round before it maps the value or the exception, so a tool that
   * caught and swallowed the round's signal or failure still gets the right outcome. The tool binds
   * {@code arguments}, its round's canonical arguments.
   */
  private JsonNode execute(
      RegisteredTool tool, JsonNode arguments, ClewToolContext context, Settler settler) {
    Object value;
    String problem;
    try {
      // Reading the returned content is still the tool's code: a list or a stream that throws is
      // its failure. A stream is drained here, so it is read (and closed) once, inside this try.
      value = ToolResultMapper.drained(tool.invoker().invoke(arguments, context));
      problem = contentProblem(value, declared(tool));
    } catch (RuntimeException e) {
      Optional<JsonNode> settled = settler.settle(e);
      if (settled.isPresent()) {
        return settled.get();
      }
      ToolError failed = failure(tool, e);
      return render(tool, () -> mapper.error(failed));
    }
    Optional<JsonNode> settled = settler.settle(null);
    if (settled.isPresent()) {
      return settled.get();
    }
    if (problem != null) {
      // The content is required (spec CallToolResult), so a client would reject the result. This
      // counts as the tool's own failure, as a null with an output schema does.
      LOG.warn(
          "Tool '{}' {}; the client was told only \"{}\". Return content, or throw"
              + " ClewToolException.",
          tool.signature().name(),
          problem,
          GENERIC_FAILURE);
      return render(tool, () -> ToolResultMapper.error(GENERIC_FAILURE));
    }
    if (value == null && tool.outputSchema() != null) {
      // The tool advertises an output schema, so a client expects structuredContent matching it,
      // and an empty result would be rejected. This counts as the tool's own failure.
      LOG.warn(
          "Tool '{}' returned null despite declaring a structured result (it has an output"
              + " schema); the client was told only \"{}\". Return a value, or throw"
              + " ClewToolException.",
          tool.signature().name(),
          GENERIC_FAILURE);
      return render(tool, () -> ToolResultMapper.error(GENERIC_FAILURE));
    }
    String name = tool.signature().name();
    ResultShape.Kind declared = declared(tool);
    return render(tool, () -> mapper.map(value, declared, name, outputValidators.get(name)));
  }

  /** The shape of the tool's declared result. */
  private ResultShape.Kind declared(RegisteredTool tool) {
    return resultKinds.get(tool.signature().name());
  }

  /**
   * What is wrong with the content a tool returned, or null: a {@code CallToolResult}'s content, or
   * the collection or array of a tool that declares one of content blocks.
   */
  private static String contentProblem(Object value, ResultShape.Kind declared) {
    return switch (value) {
      case CallToolResult result when result.content() == null ->
          "returned a CallToolResult with null content";
      case CallToolResult result when result.content().stream().anyMatch(Objects::isNull) ->
          "returned a CallToolResult holding a null content block";
      case null -> null;
      default -> {
        List<Object> elements =
            declared == ResultShape.Kind.CONTENT ? ToolResultMapper.elements(value) : null;
        yield elements != null && elements.stream().anyMatch(Objects::isNull)
            ? "returned a null content block"
            : null;
      }
    };
  }

  /** Builds and serializes the result; see {@link HandlerFailures#write}. */
  private JsonNode render(RegisteredTool tool, Supplier<CallToolResult> result) {
    return HandlerFailures.write(
        label(tool.signature().name()), () -> wire.valueToTree(result.get()));
  }

  /** Names the tool in the log, as the other primitives' labels name theirs. */
  private static String label(String toolName) {
    return "tool '" + toolName + "'";
  }

  private ToolError failure(RegisteredTool tool, RuntimeException e) {
    Throwable thrown = HandlerFailures.unwrap(e);
    String name = tool.signature().name();
    if (e instanceof ArgumentException argument) {
      // The cause's message would quote the client's value, so only its class is logged.
      LOG.debug(
          "Tool '{}': argument '{}' could not be bound ({}); the model was told \"{}\"",
          name,
          argument.parameterName(),
          argument.getCause() == null ? "missing" : argument.getCause().getClass().getName(),
          argument.getMessage());
      return ToolError.of(argument.getMessage());
    }
    return switch (HandlerFailures.translate(translators, label(name), thrown)) {
      case Translation.TranslatorFailed _ -> ToolError.of(GENERIC_FAILURE);
      case Translation.Translated(ToolError error) -> error;
      case Translation.Translated(ProtocolError error) ->
          throw failures.fromProtocolError(label(name), error);
      case Translation.None _ -> untranslated(name, thrown);
    };
  }

  /** The tool's own error for a failure no translator matches. */
  private ToolError untranslated(String name, Throwable thrown) {
    if (thrown instanceof ClewToolException visible) {
      LOG.debug("Tool '{}' failed with a message for the model", name, visible);
      return visible.toolError();
    }
    if (thrown instanceof ClewProtocolException protocol) {
      LOG.debug("Tool '{}' failed with a protocol error for the client", name, protocol);
      throw failures.fromProtocolError(label(name), protocol.protocolError());
    }
    LOG.warn(
        "Tool '{}' failed; the client was told only \"{}\". Throw ClewToolException, or register a"
            + " ClewExceptionTranslator, to send a message the model can see.",
        name,
        GENERIC_FAILURE,
        thrown);
    return ToolError.of(GENERIC_FAILURE);
  }
}
