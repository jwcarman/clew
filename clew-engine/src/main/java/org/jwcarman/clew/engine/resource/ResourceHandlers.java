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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.apps.ViewUris;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.VisibleList;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayRequest;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ListResourceTemplatesResult;
import org.jwcarman.clew.model.resource.ListResourcesResult;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.ResourceTemplate;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code resources/list}, {@code resources/templates/list} and {@code resources/read} method
 * handlers.
 */
public final class ResourceHandlers {

  private static final String READ_METHOD = "resources/read";

  private final ResourceRegistry resources;
  private final ResourceResultMapper mapper;
  private final HandlerFailures failures;
  private final ObjectMapper wire;
  private final Replay replay;
  private final AppViews apps;

  /** Each non-reloading static resource's result, written once by {@link #registerWith}. */
  private final Map<String, JsonNode> prebuilt = new ConcurrentHashMap<>();

  /**
   * Creates handlers over the registry that send a resource's failure through {@code failures};
   * {@code wire} writes the results. {@code replay} gives each request the round its steps and
   * elicits run in. {@code apps} says how views are listed and what metadata each carries.
   */
  public ResourceHandlers(
      ResourceRegistry resources,
      ResourceResultMapper mapper,
      HandlerFailures failures,
      ObjectMapper wire,
      Replay replay,
      AppViews apps) {
    this.resources = Objects.requireNonNull(resources, "resources");
    this.mapper = Objects.requireNonNull(mapper, "mapper");
    this.failures = Objects.requireNonNull(failures, "failures");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.replay = Objects.requireNonNull(replay, "replay");
    this.apps = Objects.requireNonNull(apps, "apps");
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
    for (StaticResource content : resources.statics()) {
      if (!content.reloads()) {
        prebuilt.put(content.uri(), prebuild(content));
      }
    }
    boolean appsOnly = apps.listing() == AppListing.FILTERED;
    List<VisibleList.Entry> resourceEntries = new ArrayList<>();
    for (RegisteredResource resource : resources.resources()) {
      resourceEntries.add(
          new VisibleList.Entry(
              resource.invoker().gate(), appsOnly && ViewUris.isView(resource.signature().uri())));
    }
    for (StaticResource content : listedStatics()) {
      resourceEntries.add(VisibleList.Entry.open(appsOnly && ViewUris.isView(content.uri())));
    }
    List<VisibleList.Entry> templateEntries =
        resources.templates().stream()
            .map(template -> VisibleList.Entry.of(template.invoker()))
            .toList();
    registry.register(
        "resources/list", VisibleList.handler(listResult, "resources", resourceEntries));
    registry.register(
        "resources/templates/list",
        VisibleList.handler(templatesResult, "resourceTemplates", templateEntries));
    registry.register(READ_METHOD, this::read);
  }

  /** A non-reloading static's result, built once; a failure here is a startup failure. */
  private JsonNode prebuild(StaticResource content) {
    try {
      return wire.valueToTree(content.read().get());
    } catch (RuntimeException e) {
      throw new IllegalStateException(
          "Static resource '%s' could not be built at startup: %s"
              .formatted(content.uri(), e.getMessage()),
          e);
    }
  }

  /** The statics {@code resources/list} shows; the listing and its entries both draw on this. */
  private List<StaticResource> listedStatics() {
    return resources.statics().stream().filter(StaticResource::listed).toList();
  }

  private ListResourcesResult listResourcesResult() {
    List<Resource> descriptors = new ArrayList<>();
    resources.resources().forEach(resource -> descriptors.add(descriptor(resource)));
    listedStatics().forEach(content -> descriptors.add(content.descriptor()));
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

  private Resource descriptor(RegisteredResource resource) {
    ResourceSignature sig = resource.signature();
    // Only a view has configured metadata.
    Map<String, Object> meta =
        apps.meta(sig.uri()).<Map<String, Object>>map(ui -> Map.of("ui", ui)).orElse(null);
    return new Resource(
        sig.uri(),
        sig.name(),
        sig.title(),
        sig.description(),
        sig.mimeType(),
        null,
        null,
        sig.icons().isEmpty() ? null : sig.icons(),
        meta);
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
    // a hidden non-template resource lets a template that matches its URI answer. Matching asks
    // what the caller may see; only the match that answers is asked to admit the call, so a hidden
    // resource a template stands in for is not reported as a refused call.
    Optional<ResourceMatch> visible =
        resources.resolve(uri, invoker -> invoker.permits(ctx.identity()));
    // The request is observed by the entry that answers this caller; if the caller may see none,
    // by the entry it was refused, so the refusal is still observed and audited. Only the
    // observation names it: the response is the unknown-resource error either way.
    visible
        .or(() -> resources.resolve(uri, _ -> true))
        .ifPresent(found -> replay.observations().targetNamed(found.target()));
    return switch (visible.orElseThrow(() -> notFound(READ_METHOD, uri))) {
      case ResourceMatch.Static found -> readStatic(found.resource());
      case ResourceMatch.Method found -> readMethod(found, uri, params, ctx, sink);
    };
  }

  private JsonNode readMethod(
      ResourceMatch.Method match,
      String uri,
      JsonNode params,
      RequestContext ctx,
      ResponseSink sink) {
    if (!match.invoker().admits(ctx.identity())) {
      throw notFound(READ_METHOD, uri);
    }
    String label = match.label();
    ReplayRequest request = ReplayRequest.of(READ_METHOD, uri, wire.createObjectNode(), params);
    Round round = replay.begin(request, ctx, false);
    HandlerContext context =
        new HandlerContext(
            ctx.identity(),
            ctx.meta() == null ? null : ctx.meta().progressToken(),
            sink,
            HandlerFailures.capitalised(label),
            wire,
            round);
    return execute(match, uri, request, round, ctx, context);
  }

  /** A static has no handler and no round: its result, shared or read afresh. */
  private JsonNode readStatic(StaticResource content) {
    JsonNode shared = prebuilt.get(content.uri());
    if (shared != null) {
      return shared;
    }
    String label = "resource '" + content.uri() + "'";
    ReadResourceResult result;
    try {
      result = content.read().get();
    } catch (RuntimeException e) {
      throw failures.toProtocolFailure(label, e);
    }
    return HandlerFailures.write(label, () -> wire.valueToTree(result));
  }

  /**
   * Runs the resource and settles its round before it maps the value or the exception, so a
   * resource that caught and swallowed the round's signal or failure still gets the right outcome.
   * The template variables come from the URI, which the token binds, so every round binds the same
   * ones.
   */
  private JsonNode execute(
      ResourceMatch.Method match,
      String uri,
      ReplayRequest request,
      Round round,
      RequestContext ctx,
      ClewResourceContext context) {
    // The label holds no client input: a registered URI or template, never the requested URI.
    String label = match.label();
    Object value;
    String problem;
    try {
      // Reading the returned file or list is still the resource's code: one that throws is its
      // failure.
      value = mapper.read(match.invoker().invoke(variables(match), context));
      problem = contentsProblem(value);
    } catch (RuntimeException e) {
      Optional<JsonNode> settled = replay.settle(round, request, ctx, label, false, null);
      if (settled.isPresent()) {
        return settled.get();
      }
      throw failures.toProtocolFailure(label, match.invoker().handler(), e);
    }
    Optional<JsonNode> settled = replay.settle(round, request, ctx, label, true, null);
    if (settled.isPresent()) {
      return settled.get();
    }
    if (value == null) {
      // A resource that returns null, or a missing file, does not exist right now (SEP-2164).
      throw notFound(label, uri);
    }
    if (problem != null) {
      throw failures.badResult(label, problem);
    }
    return render(uri, value, match, label);
  }

  /**
   * A template's variables as the arguments object, each a string; null for a non-template
   * resource.
   */
  private static JsonNode variables(ResourceMatch.Method match) {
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
    return failures.fromClewProtocolError(
        label, ProtocolError.invalidParams("Resource not found").withData(Map.of("uri", uri)));
  }

  private JsonNode render(String uri, Object value, ResourceMatch.Method match, String label) {
    return HandlerFailures.write(
        label,
        () -> {
          ReadResourceResult result = mapper.map(value, uri, match.mimeType());
          return wire.valueToTree(
              ViewUris.isView(match.target()) ? asView(result, match.target()) : result);
        });
  }

  /**
   * A method view's result with every content item at the view's URI and MIME type, and the view's
   * configured {@code _meta.ui} on each item that has none of its own.
   */
  private ReadResourceResult asView(ReadResourceResult result, String view) {
    AppViewMeta configured = apps.meta(view).orElse(null);
    List<ResourceContents> contents =
        result.contents().stream().map(item -> asView(item, view, configured)).toList();
    return new ReadResourceResult(
        result.meta(), result.resultType(), result.ttlMs(), result.cacheScope(), contents);
  }

  private static ResourceContents asView(
      ResourceContents item, String view, AppViewMeta configured) {
    return switch (item) {
      case TextResourceContents text -> {
        var forced =
            new TextResourceContents(view, AppsExtension.MIME_TYPE, text.text(), text.meta());
        yield addsUi(text.meta(), configured) ? forced.withUi(configured) : forced;
      }
      case BlobResourceContents blob -> {
        var forced =
            new BlobResourceContents(view, AppsExtension.MIME_TYPE, blob.blob(), blob.meta());
        yield addsUi(blob.meta(), configured) ? forced.withUi(configured) : forced;
      }
    };
  }

  private static boolean addsUi(Map<String, Object> itemMeta, AppViewMeta configured) {
    return configured != null && (itemMeta == null || !itemMeta.containsKey("ui"));
  }
}
