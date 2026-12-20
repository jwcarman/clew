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
package org.jwcarman.clew.engine.prompt;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.Pagination;
import org.jwcarman.clew.engine.handler.VisibleList;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayRequest;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.GetPromptResult;
import org.jwcarman.clew.model.ListPromptsResult;
import org.jwcarman.clew.model.Prompt;
import org.jwcarman.clew.model.PromptArgument;
import org.jwcarman.clew.model.ResultType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The {@code prompts/list} and {@code prompts/get} method handlers. */
public final class PromptHandlers {

  private static final Logger LOG = LoggerFactory.getLogger(PromptHandlers.class);

  private final PromptRegistry prompts;
  private final PromptResultMapper mapper;
  private final HandlerFailures failures;
  private final ObjectMapper wire;
  private final Replay replay;

  /**
   * Creates handlers over the registry that send a prompt's failure through {@code failures};
   * {@code wire} writes the results. {@code replay} gives each request the round its steps and
   * elicits run in.
   */
  public PromptHandlers(
      PromptRegistry prompts,
      PromptResultMapper mapper,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay) {
    this.prompts = Objects.requireNonNull(prompts, "prompts");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
  }

  /**
   * Registers {@code prompts/list} and {@code prompts/get}, or nothing when there is no prompt, so
   * a server without prompts answers them with method not found.
   *
   * <p>The {@code prompts/list} result is built here, once: prompts do not change after startup.
   * Register every prompt before calling this: it freezes the registry, so a later registration
   * throws.
   */
  public void registerWith(MethodRegistry registry) {
    prompts.freeze();
    if (prompts.all().isEmpty()) {
      return;
    }
    // One node is handed to every prompts/list request. Nothing downstream mutates a result node
    // (the codec only wraps it), so sharing is safe; keep it that way or deep-copy per request.
    JsonNode listResult = wire.valueToTree(listPromptsResult());
    List<HandlerInvoker> invokers = prompts.all().stream().map(RegisteredPrompt::invoker).toList();
    // When every gate is visible to all the one prebuilt node is the answer, as it always was.
    boolean allVisible = VisibleList.allVisible(invokers);
    registry.register(
        "prompts/list",
        (params, ctx, sink) -> {
          Pagination.requireNoCursor(params);
          return allVisible
              ? listResult
              : VisibleList.of(listResult, "prompts", invokers, ctx.identity());
        });
    registry.register(
        "prompts/get", MethodHandler.withTarget(this::get, (params, _) -> observedTarget(params)));
  }

  /** The registered prompt a {@code prompts/get} names, whether or not its caller may get it. */
  private Optional<String> observedTarget(JsonNode params) {
    JsonNode name = params == null ? null : params.get("name");
    if (name == null || !name.isString()) {
      return Optional.empty();
    }
    return prompts.find(name.asString()).map(prompt -> prompt.signature().name());
  }

  private ListPromptsResult listPromptsResult() {
    List<Prompt> descriptors = prompts.all().stream().map(PromptHandlers::descriptor).toList();
    // "private" is the least sharing CacheScope, as for tools/list.
    return new ListPromptsResult(
        null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, descriptors, null);
  }

  private static Prompt descriptor(RegisteredPrompt prompt) {
    PromptSignature sig = prompt.signature();
    List<PromptArgument> arguments = sig.arguments();
    return new Prompt(
        sig.name(),
        sig.title(),
        sig.description(),
        arguments.isEmpty() ? null : arguments,
        sig.icons().isEmpty() ? null : sig.icons(),
        null);
  }

  private JsonNode get(JsonNode params, RequestContext ctx, ResponseSink sink) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams("prompts/get params must be an object");
    }
    JsonNode name = params.get("name");
    if (name == null || !name.isString() || name.asString().isEmpty()) {
      throw new JsonRpcException.InvalidParams("prompts/get requires a prompt name");
    }
    RegisteredPrompt prompt =
        prompts
            .find(name.asString())
            .filter(found -> found.invoker().admits(ctx.identity()))
            .orElseThrow(() ->
                new JsonRpcException.InvalidParams(
                    "Unknown prompt: " + LogSafe.clientString(name.asString())));
    JsonNode arguments = params.get("arguments");
    if (arguments == null) {
      arguments = wire.createObjectNode();
    } else if (!arguments.isObject()) {
      throw new JsonRpcException.InvalidParams("prompts/get arguments must be an object");
    }
    requireStringValues(arguments);
    String promptName = prompt.signature().name();
    ReplayRequest request = ReplayRequest.of("prompts/get", promptName, arguments, params);
    Round round = replay.begin(request, ctx);
    HandlerContext context =
        new HandlerContext(
            ctx.identity(),
            ctx.meta() == null ? null : ctx.meta().progressToken(),
            sink,
            "Prompt '" + promptName + "'",
            wire,
            round);
    return execute(prompt, round, request, ctx, context);
  }

  /**
   * Runs the prompt and settles its round before it maps the value or the exception, so a prompt
   * that caught and swallowed the round's signal or failure still gets the right outcome. The
   * prompt binds the round's canonical arguments.
   */
  private JsonNode execute(
      RegisteredPrompt prompt,
      Round round,
      ReplayRequest request,
      RequestContext ctx,
      ClewContext context) {
    String label = "prompt '" + LogSafe.clientString(prompt.signature().name()) + "'";
    Object value;
    String problem;
    try {
      value = prompt.invoker().invoke(round.arguments(), context);
      // Reading the returned list is still the prompt's code: a list that throws is its failure.
      problem = messagesProblem(value);
    } catch (RuntimeException e) {
      Optional<JsonNode> settled = replay.settle(round, request, ctx, label, false);
      if (settled.isPresent()) {
        return settled.get();
      }
      throw failures.toProtocolFailure(label, e);
    }
    Optional<JsonNode> settled = replay.settle(round, request, ctx, label, true);
    if (settled.isPresent()) {
      return settled.get();
    }
    if (value == null) {
      throw failures.nullResult(label);
    }
    if (problem != null) {
      throw failures.badResult(label, problem);
    }
    return render(label, value, prompt.signature().description());
  }

  /** What is wrong with the messages a prompt returned, or null if nothing is. */
  private static String messagesProblem(Object value) {
    return switch (value) {
      case List<?> messages when hasNull(messages) -> "returned a null message in its list";
      case GetPromptResult result when result.messages() == null ->
          "returned a GetPromptResult with null messages";
      case GetPromptResult result when hasNull(result.messages()) ->
          "returned a GetPromptResult holding a null message";
      case null, default -> null;
    };
  }

  private static boolean hasNull(List<?> values) {
    return values.stream().anyMatch(Objects::isNull);
  }

  /**
   * Prompt arguments are a map of strings (spec {@code GetPromptRequestParams.arguments}), so every
   * value must be a JSON string, whether or not the prompt declares it.
   */
  private static void requireStringValues(JsonNode arguments) {
    for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
      if (!argument.getValue().isString()) {
        throw new JsonRpcException.InvalidParams(
            "Argument '%s' must be a string".formatted(LogSafe.clientString(argument.getKey())));
      }
    }
  }

  /**
   * Maps and serializes the result. A failure here (a value the application mapper cannot write,
   * such as a {@code _meta} value, or a clew bug) is not a protocol error the prompt chose, so it
   * is an internal error and its text never reaches the client.
   */
  private JsonNode render(String label, Object value, String description) {
    try {
      GetPromptResult result = mapper.map(value, description);
      return wire.valueToTree(result);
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
