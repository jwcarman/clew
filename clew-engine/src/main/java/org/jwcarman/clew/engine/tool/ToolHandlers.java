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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.api.TranslatedError;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.ParamHeaders;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ArgumentException;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.Pagination;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.internal.Cancellation;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayRequest;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ListToolsResult;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.Tool;
import org.jwcarman.methodical.MethodInvocationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The {@code tools/list} and {@code tools/call} method handlers. */
public final class ToolHandlers {

  private static final String GENERIC_FAILURE = "Tool execution failed";
  private static final Logger LOG = LoggerFactory.getLogger(ToolHandlers.class);
  private static final TypeReference<Map<String, Object>> SCHEMA_TYPE = new TypeReference<>() {};

  /** An integer header: a plain decimal, optionally with a zero fraction (SEP-2243: 42.0 is 42). */
  private static final Pattern INTEGER_HEADER = Pattern.compile("-?(0|[1-9]\\d*)(\\.0+)?");

  /** The largest integer SEP-2243 allows in a header: JavaScript's 2^53 - 1. */
  private static final BigInteger MAX_SAFE_INTEGER =
      BigInteger.TWO.pow(53).subtract(BigInteger.ONE);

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
  private final Map<String, List<HeaderArgument>> headerArguments = new ConcurrentHashMap<>();

  /**
   * Creates handlers over the registry that translate tool exceptions with {@code translators} and
   * send a protocol error through {@code failures}. {@code mapper} writes the user's values with
   * the binding mapper; {@code wire}, clew's own mapper, writes the results around them. {@code
   * replay} gives each request the round its steps and elicits run in.
   */
  public ToolHandlers(
      ToolRegistry tools,
      ToolResultMapper mapper,
      ExceptionTranslators translators,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay) {
    this.tools = Objects.requireNonNull(tools, "tools");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.translators = Objects.requireNonNull(translators, "translators");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
  }

  /**
   * Registers {@code tools/list} and {@code tools/call}, or nothing when there is no tool, so a
   * server without tools answers them with method not found.
   *
   * <p>The {@code tools/list} result is built here, once, from the tools registered so far: tools
   * do not change after startup, so no request does reflection or schema conversion. Register every
   * tool before calling this: it freezes the registry, so a later registration throws.
   */
  public void registerWith(MethodRegistry registry) {
    tools.freeze();
    if (tools.all().isEmpty()) {
      return;
    }
    for (RegisteredTool tool : tools.all()) {
      headerArguments.put(tool.signature().name(), headerArguments(tool));
    }
    // One node is handed to every tools/list request. Nothing downstream mutates a result node (the
    // codec only wraps it), so sharing is safe; keep it that way or deep-copy per request.
    JsonNode listResult = wire.valueToTree(listToolsResult());
    registry.register(
        "tools/list",
        (params, ctx, sink) -> {
          Pagination.requireNoCursor(params);
          return listResult;
        });
    registry.register("tools/call", this::call);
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

  private Tool descriptor(RegisteredTool tool) {
    ToolSignature sig = tool.signature();
    return new Tool(
        sig.name(),
        sig.title(),
        sig.description(),
        schema(tool.inputSchema()),
        schema(tool.outputSchema()),
        null,
        null,
        null);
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
    RegisteredTool tool =
        tools
            .find(name.asString())
            .orElseThrow(() ->
                new JsonRpcException.InvalidParams(
                    "Unknown tool: " + LogSafe.clientString(name.asString())));
    JsonNode arguments = params.get("arguments");
    if (arguments == null) {
      arguments = wire.createObjectNode();
    } else if (!arguments.isObject()) {
      throw new JsonRpcException.InvalidParams("tools/call arguments must be an object");
    }
    requireHeaders(
        headerArguments.getOrDefault(tool.signature().name(), List.of()),
        arguments,
        ctx.paramHeaders());
    ReplayRequest request =
        ReplayRequest.of("tools/call", tool.signature().name(), arguments, params);
    Round round = replay.begin(request, ctx);
    HandlerContext context =
        new HandlerContext(
            ctx.meta() == null ? null : ctx.meta().progressToken(),
            sink,
            "Tool '" + tool.signature().name() + "'",
            wire,
            round);
    return execute(tool, round, request, ctx, context);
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
    if (!value.isNumber()
        || (value.isFloatingPointNumber() && !Double.isFinite(value.doubleValue()))
        || !INTEGER_HEADER.matcher(header).matches()) {
      return false;
    }
    BigDecimal body = value.decimalValue();
    if (body.stripTrailingZeros().scale() > 0) {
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
   * Runs the tool and settles its round before it maps the value or the exception, so a tool that
   * caught and swallowed the round's signal or failure still gets the right outcome. The tool binds
   * the round's canonical arguments.
   */
  private JsonNode execute(
      RegisteredTool tool,
      Round round,
      ReplayRequest request,
      RequestContext ctx,
      ClewContext context) {
    String settleLabel = "tool '" + LogSafe.clientString(tool.signature().name()) + "'";
    Object value;
    String problem;
    try {
      value = tool.invoker().invoke(round.arguments(), context);
      // Reading the returned content is still the tool's code: a list that throws is its failure.
      problem = contentProblem(value);
    } catch (RuntimeException e) {
      Optional<JsonNode> settled = replay.settle(round, request, ctx, settleLabel, false);
      if (settled.isPresent()) {
        return settled.get();
      }
      ToolError failed = failure(tool, e);
      return render(tool, () -> mapper.error(failed));
    }
    Optional<JsonNode> settled = replay.settle(round, request, ctx, settleLabel, true);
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
    return render(tool, () -> mapper.map(value));
  }

  /** What is wrong with the content of a {@code CallToolResult} a tool returned, or null. */
  private static String contentProblem(Object value) {
    return switch (value) {
      case CallToolResult result when result.content() == null ->
          "returned a CallToolResult with null content";
      case CallToolResult result when result.content().stream().anyMatch(Objects::isNull) ->
          "returned a CallToolResult holding a null content block";
      case null, default -> null;
    };
  }

  /**
   * Builds and serializes the result. A failure here (a value the application mapper cannot write,
   * such as a {@code _meta} value, or a clew bug) is not a tool error, so it is an internal error
   * and its text never reaches the client.
   */
  private JsonNode render(RegisteredTool tool, Supplier<CallToolResult> result) {
    try {
      return wire.valueToTree(result.get());
    } catch (RuntimeException e) {
      LOG.warn(
          "The result of {} could not be written; the client was told only \"{}\"",
          label(tool.signature().name()),
          ErrorCodes.INTERNAL_ERROR_MESSAGE,
          e);
      throw new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
  }

  /** Names the tool in the log, as the other primitives' labels name theirs. */
  private static String label(String toolName) {
    return "tool '" + toolName + "'";
  }

  private ToolError failure(RegisteredTool tool, RuntimeException e) {
    if (Cancellation.isCancellation(e) || e instanceof JsonRpcException) {
      throw e;
    }
    if (e instanceof ArgumentException argument) {
      // The cause's message would quote the client's value, so only its class is logged.
      LOG.debug(
          "Tool '{}': argument '{}' could not be bound ({}); the model was told \"{}\"",
          tool.signature().name(),
          argument.parameterName(),
          argument.getCause() == null ? "missing" : argument.getCause().getClass().getName(),
          argument.getMessage());
      return ToolError.of(argument.getMessage());
    }
    // Only clew's own invoker wrapper is unwrapped: a checked exception from the tool body arrives
    // as a MethodInvocationException whose cause is the original. No general cause-chain search.
    Throwable thrown = e;
    if (e instanceof MethodInvocationException && e.getCause() != null) {
      thrown = e.getCause();
    }
    if (thrown instanceof Error error) {
      // An Error (an assertion, OutOfMemoryError, a linkage failure) is never a tool failure to
      // translate or downgrade: let it reach the transport, which logs it at ERROR.
      throw error;
    }
    return toolError(tool, thrown);
  }

  private ToolError toolError(RegisteredTool tool, Throwable thrown) {
    String name = tool.signature().name();
    Optional<ToolError> translated = translated(name, thrown);
    if (translated.isPresent()) {
      return translated.get();
    }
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

  /**
   * Returns the translator's error, or empty if none matches or the translator itself fails. A
   * translator's {@link ProtocolError} is thrown as that JSON-RPC error.
   */
  private Optional<ToolError> translated(String toolName, Throwable thrown) {
    TranslatedError result;
    try {
      result = translators.translate(thrown).orElse(null);
    } catch (RuntimeException translatorFailure) {
      // Log both failures as they are; neither is changed (the tool's may be a shared instance).
      LOG.warn(
          "Tool '{}' failed with {}; its translator {}; the client was told only \"{}\"",
          toolName,
          thrown.getClass().getName(),
          ExceptionTranslators.returnedNull(translatorFailure)
              ? "returned null"
              : "threw " + translatorFailure.getClass().getName(),
          GENERIC_FAILURE,
          thrown);
      if (translatorFailure != thrown && !ExceptionTranslators.returnedNull(translatorFailure)) {
        LOG.warn(
            "The translator for {} used by tool '{}' threw",
            thrown.getClass().getName(),
            toolName,
            translatorFailure);
      }
      return Optional.of(ToolError.of(GENERIC_FAILURE));
    }
    return switch (result) {
      case null -> Optional.empty();
      case ToolError error -> Optional.of(error);
      case ProtocolError error -> throw failures.fromProtocolError(label(toolName), error);
    };
  }
}
