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
package org.jwcarman.clew.engine.completion;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.model.CompleteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The {@code completion/complete} method handler. */
public final class CompletionHandlers {

  private static final Logger LOG = LoggerFactory.getLogger(CompletionHandlers.class);
  private static final String METHOD = "completion/complete";

  private final CompletionRegistry completions;
  private final CompletionResultMapper mapper;
  private final HandlerFailures failures;
  private final ObjectMapper wire;
  private final Replay replay;

  /**
   * Creates handlers over the registry that send a completer's failure through {@code failures};
   * {@code wire} writes the results. {@code replay} gives each request the round its steps and
   * elicits run in.
   */
  public CompletionHandlers(
      CompletionRegistry completions,
      CompletionResultMapper mapper,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay) {
    this.completions = Objects.requireNonNull(completions, "completions");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
  }

  /**
   * Registers {@code completion/complete}, or nothing when there is no completer, so a server
   * without completers answers it with method not found.
   *
   * <p>Register every completer before calling this: it freezes the registry, so a later
   * registration throws.
   */
  public void registerWith(MethodRegistry registry) {
    completions.freeze();
    if (completions.isEmpty()) {
      return;
    }
    // One node is handed to every request for an argument without a completer. Nothing downstream
    // mutates a result node (the codec only wraps it), so sharing is safe; keep it that way or
    // deep-copy per request.
    JsonNode empty = wire.valueToTree(CompleteResult.of(List.of()));
    registry.register(METHOD, (params, ctx, sink) -> complete(params, ctx, sink, empty));
  }

  private JsonNode complete(
      JsonNode params, RequestContext ctx, ResponseSink sink, JsonNode empty) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams(METHOD + " params must be an object");
    }
    CompletionRef ref = CompletionRef.parse(params.get("ref"));
    JsonNode argument = params.get("argument");
    if (argument == null
        || !argument.isObject()
        || !isString(argument.get("name"))
        || !isString(argument.get("value"))) {
      throw new JsonRpcException.InvalidParams(
          METHOD + " requires an argument with a string name and a string value");
    }
    JsonNode contextArguments = contextArguments(params.get("context"));
    String name = argument.get("name").asString();
    ClewIdentity caller = ctx.identity();
    if (completions.namesStaticResource(ref, caller)) {
      throw new JsonRpcException.InvalidParams(
          "Resource '%s' has no arguments to complete".formatted(LogSafe.clientString(ref.name())));
    }
    if (!completions.knows(ref, caller)) {
      throw unknownRef(ref);
    }
    if (!completions.knows(ref, name)) {
      throw new JsonRpcException.InvalidParams(
          "Unknown argument '%s' of %s".formatted(LogSafe.clientString(name), ref.describe()));
    }
    RegisteredCompletion completer = completions.find(ref, name).orElse(null);
    if (completer == null) {
      return empty;
    }
    if (!completer.invoker().admits(caller)) {
      // Looks exactly like an argument nobody completes, so a gated completer does not show.
      LOG.atDebug()
          .setMessage("Completion of {} refused: the caller may not use its completer")
          .addArgument(() -> ref.describe())
          .log();
      return empty;
    }
    ObjectNode arguments = JsonNodeFactory.instance.objectNode();
    if (contextArguments != null) {
      contextArguments
          .properties()
          .forEach(entry -> arguments.set(entry.getKey(), entry.getValue()));
    }
    arguments.set(name, argument.get("value"));
    return invoke(completer, arguments, ctx, sink);
  }

  private static JsonRpcException.InvalidParams unknownRef(CompletionRef ref) {
    return new JsonRpcException.InvalidParams(
        "Unknown %s: %s"
            .formatted(
                ref.isPrompt() ? "prompt" : "resource template", LogSafe.clientString(ref.name())));
  }

  private JsonNode invoke(
      RegisteredCompletion completer, ObjectNode arguments, RequestContext ctx, ResponseSink sink) {
    CompletionSignature signature = completer.signature();
    String label =
        "completer of argument '%s' of %s"
            .formatted(signature.argument(), signature.ref().describe());
    HandlerContext context =
        new HandlerContext(
            ctx.identity(),
            ctx.meta() == null ? null : ctx.meta().progressToken(),
            sink,
            Character.toUpperCase(label.charAt(0)) + label.substring(1),
            wire,
            replay.ephemeral(METHOD));
    Object value;
    String problem;
    try {
      value = completer.invoker().invoke(arguments, context);
      // Reading the returned values is still the completer's code: a list that throws is its
      // failure.
      problem = valuesProblem(value);
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure(label, e);
    }
    if (value == null) {
      throw failures.nullResult(label);
    }
    if (problem != null) {
      throw failures.badResult(label, problem);
    }
    return render(value, label);
  }

  /**
   * The {@code context.arguments} object, or null if there is none. Like prompt arguments these are
   * a map of strings (spec {@code CompleteRequestParams.context.arguments}), so every value must be
   * a JSON string, whether or not the completer declares it.
   */
  private static JsonNode contextArguments(JsonNode context) {
    if (context == null) {
      return null;
    }
    if (!context.isObject()) {
      throw new JsonRpcException.InvalidParams(METHOD + " context must be an object");
    }
    JsonNode arguments = context.get("arguments");
    if (arguments == null) {
      return null;
    }
    if (!arguments.isObject()) {
      throw new JsonRpcException.InvalidParams(METHOD + " context arguments must be an object");
    }
    for (Map.Entry<String, JsonNode> entry : arguments.properties()) {
      if (!entry.getValue().isString()) {
        throw new JsonRpcException.InvalidParams(
            "Context argument '%s' must be a string"
                .formatted(LogSafe.clientString(entry.getKey())));
      }
    }
    return arguments;
  }

  private static boolean isString(JsonNode node) {
    return node != null && node.isString();
  }

  /** What is wrong with the values a completer returned, or null if nothing is. */
  private static String valuesProblem(Object value) {
    return switch (value) {
      case List<?> values when values.stream().anyMatch(v -> !(v instanceof String)) ->
          "returned a null value, or one that is not a String, in its list";
      case CompleteResult result when result.completion() == null ->
          "returned a CompleteResult with a null completion";
      case CompleteResult result when result.completion().values() == null ->
          "returned a CompleteResult with null values";
      case CompleteResult result
          when result.completion().values().stream().anyMatch(Objects::isNull) ->
          "returned a CompleteResult holding a null value";
      case null, default -> null;
    };
  }

  /**
   * Maps and serializes the result. A failure here (a value the application mapper cannot write,
   * such as a {@code _meta} value, or a clew bug) is not a protocol error the completer chose, so
   * it is an internal error and its text never reaches the client.
   */
  private JsonNode render(Object value, String label) {
    try {
      return wire.valueToTree(mapper.map(value));
    } catch (RuntimeException e) {
      LOG.warn(
          "The result of {} could not be written; the client was told only \"{}\"",
          label,
          ErrorCodes.INTERNAL_ERROR_MESSAGE,
          e);
      throw new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
  }
}
