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
package org.jwcarman.clew.engine.resource;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ProtocolError;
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
import org.jwcarman.clew.model.ListResourceTemplatesResult;
import org.jwcarman.clew.model.ListResourcesResult;
import org.jwcarman.clew.model.ReadResourceResult;
import org.jwcarman.clew.model.Resource;
import org.jwcarman.clew.model.ResourceTemplate;
import org.jwcarman.clew.model.ResultType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code resources/list}, {@code resources/templates/list} and {@code resources/read} method
 * handlers.
 */
public final class ResourceHandlers {

  private static final Logger LOG = LoggerFactory.getLogger(ResourceHandlers.class);
  private static final String READ_METHOD = "resources/read";

  private final ResourceRegistry resources;
  private final ResourceResultMapper mapper;
  private final HandlerFailures failures;
  private final ObjectMapper wire;
  private final Replay replay;

  /**
   * Creates handlers over the registry that send a resource's failure through {@code failures};
   * {@code wire} writes the results. {@code replay} gives each request the round its steps and
   * elicits run in.
   */
  public ResourceHandlers(
      ResourceRegistry resources,
      ResourceResultMapper mapper,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay) {
    this.resources = Objects.requireNonNull(resources, "resources");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
  }

  /**
   * Registers {@code resources/list}, {@code resources/templates/list} and {@code resources/read},
   * or nothing when the registry is {@linkplain ResourceRegistry#isEmpty() empty} (no resource and
   * no template), so a server without either answers them with method not found.
   *
   * <p>{@code resources/templates/list} lists the templates in the order {@code resources/read}
   * tries them ({@link ResourceRegistry#templates()}). Both list results are built here, once:
   * resources and templates do not change after startup. Register every resource and template
   * before calling this: it freezes the registry, so a later registration throws.
   */
  public void registerWith(MethodRegistry registry) {
    resources.freeze();
    if (resources.isEmpty()) {
      return;
    }
    // One node is handed to every resources/list request. Nothing downstream mutates a result
    // node (the codec only wraps it), so sharing is safe; keep it that way or deep-copy per
    // request.
    JsonNode listResult = wire.valueToTree(listResourcesResult());
    JsonNode templatesResult = wire.valueToTree(listResourceTemplatesResult());
    List<HandlerInvoker> resourceInvokers =
        resources.resources().stream().map(RegisteredResource::invoker).toList();
    List<HandlerInvoker> templateInvokers =
        resources.templates().stream().map(RegisteredResourceTemplate::invoker).toList();
    // When every gate is visible to all the one prebuilt node is the answer, as it always was.
    boolean resourcesVisible = VisibleList.allVisible(resourceInvokers);
    boolean templatesVisible = VisibleList.allVisible(templateInvokers);
    registry.register(
        "resources/list",
        (params, ctx, sink) -> {
          Pagination.requireNoCursor(params);
          return resourcesVisible
              ? listResult
              : VisibleList.of(listResult, "resources", resourceInvokers, ctx.identity());
        });
    registry.register(
        "resources/templates/list",
        (params, ctx, sink) -> {
          Pagination.requireNoCursor(params);
          return templatesVisible
              ? templatesResult
              : VisibleList.of(
                  templatesResult, "resourceTemplates", templateInvokers, ctx.identity());
        });
    registry.register(
        READ_METHOD,
        MethodHandler.withTarget(
            this::read,
            (params, ctx) -> {
              // The entry read chooses for this caller; if the caller may see none, the entry it
              // was refused, so the refusal is still observed and audited. Only the observation
              // names it: the response is the unknown-resource error either way.
              JsonNode uri = params == null ? null : params.get("uri");
              if (uri == null || !uri.isString()) {
                return Optional.empty();
              }
              String requested = uri.asString();
              return resources
                  .resolve(requested, invoker -> invoker.permits(ctx.identity()))
                  .or(() -> resources.resolve(requested, _ -> true))
                  .map(ResourceMatch::target);
            }));
  }

  private ListResourcesResult listResourcesResult() {
    List<Resource> descriptors =
        resources.resources().stream().map(ResourceHandlers::descriptor).toList();
    // "private" is the least sharing CacheScope, as for tools/list.
    return new ListResourcesResult(
        null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, descriptors, null);
  }

  private ListResourceTemplatesResult listResourceTemplatesResult() {
    List<ResourceTemplate> descriptors =
        resources.templates().stream().map(ResourceHandlers::descriptor).toList();
    return new ListResourceTemplatesResult(
        null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, descriptors, null);
  }

  private static ResourceTemplate descriptor(RegisteredResourceTemplate template) {
    ResourceTemplateSignature sig = template.signature();
    return new ResourceTemplate(
        sig.uriTemplate(),
        sig.name(),
        sig.title(),
        sig.description(),
        sig.mimeType(),
        null,
        sig.icons().isEmpty() ? null : sig.icons(),
        null);
  }

  private static Resource descriptor(RegisteredResource resource) {
    ResourceSignature sig = resource.signature();
    return new Resource(
        sig.uri(),
        sig.name(),
        sig.title(),
        sig.description(),
        sig.mimeType(),
        null,
        null,
        sig.icons().isEmpty() ? null : sig.icons(),
        null);
  }

  private JsonNode read(JsonNode params, RequestContext ctx, ResponseSink sink) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams("resources/read params must be an object");
    }
    JsonNode requested = params.get("uri");
    if (requested == null || !requested.isString()) {
      throw new JsonRpcException.InvalidParams("resources/read requires a resource uri");
    }
    String uri = requested.asString();
    // The gate comes first: a resource the caller may not read is as absent as an unknown one, and
    // a hidden static resource lets a template that matches its URI answer. Matching asks what the
    // caller may see; only the match that answers is asked to admit the call, so a hidden resource
    // a template stands in for is not reported as a refused call.
    ResourceMatch match =
        resources
            .resolve(uri, invoker -> invoker.permits(ctx.identity()))
            .filter(found -> found.invoker().admits(ctx.identity()))
            .orElseThrow(() -> notFound(READ_METHOD, uri));
    String label = match.label();
    ReplayRequest request = ReplayRequest.of(READ_METHOD, uri, wire.createObjectNode(), params);
    Round round = replay.begin(request, ctx);
    HandlerContext context =
        new HandlerContext(
            ctx.identity(),
            ctx.meta() == null ? null : ctx.meta().progressToken(),
            sink,
            Character.toUpperCase(label.charAt(0)) + label.substring(1),
            wire,
            round);
    return execute(match, uri, request, round, ctx, context);
  }

  /**
   * Runs the resource and settles its round before it maps the value or the exception, so a
   * resource that caught and swallowed the round's signal or failure still gets the right outcome.
   * The template variables come from the URI, which the token binds, so every round binds the same
   * ones.
   */
  private JsonNode execute(
      ResourceMatch match,
      String uri,
      ReplayRequest request,
      Round round,
      RequestContext ctx,
      ClewContext context) {
    // The label holds no client input: a registered URI or template, never the requested URI.
    String label = match.label();
    Object value;
    String problem;
    try {
      value = match.invoker().invoke(variables(match), context);
      // Reading the returned list is still the resource's code: a list that throws is its failure.
      problem = contentsProblem(value);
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
      // A resource that returns null does not exist right now (SEP-2164).
      throw notFound(label, uri);
    }
    if (problem != null) {
      throw failures.badResult(label, problem);
    }
    return render(uri, value, match.mimeType(), label);
  }

  /** A template's variables as the arguments object, each a string; null for a static resource. */
  private static JsonNode variables(ResourceMatch match) {
    if (match.variables().isEmpty()) {
      return null;
    }
    ObjectNode arguments = JsonNodeFactory.instance.objectNode();
    match.variables().forEach(arguments::put);
    return arguments;
  }

  /** What is wrong with the contents a resource returned, or null if nothing is. */
  private static String contentsProblem(Object value) {
    return switch (value) {
      case List<?> contents when hasNull(contents) -> "returned a null contents in its list";
      case ReadResourceResult result when result.contents() == null ->
          "returned a ReadResourceResult with null contents";
      case ReadResourceResult result when hasNull(result.contents()) ->
          "returned a ReadResourceResult holding a null contents";
      case null, default -> null;
    };
  }

  private static boolean hasNull(List<?> values) {
    return values.stream().anyMatch(Objects::isNull);
  }

  /**
   * The one "Resource not found" of {@code resources/read}: -32602 with the URI as data, which is
   * clew's own, so clew's mapper writes it.
   */
  private JsonRpcException notFound(String label, String uri) {
    return failures.fromClewProtocolError(label, ProtocolError.resourceNotFound(uri));
  }

  /**
   * Maps and serializes the result. A failure here (a value the application mapper cannot write,
   * such as a {@code _meta} value, or a clew bug) is not a protocol error the resource chose, so it
   * is an internal error and its text never reaches the client.
   */
  private JsonNode render(String uri, Object value, String mimeType, String label) {
    try {
      ReadResourceResult result = mapper.map(value, uri, mimeType);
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
