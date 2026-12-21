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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerMethod;

/**
 * The resources and resource templates a server offers: resources in registration order, templates
 * in precedence order.
 *
 * <p>A URI resolves to the resource at exactly that URI if there is one; otherwise to the first
 * template that matches it, trying templates by most literal characters, then by fewer {@code
 * {+name}} variables, then in registration order.
 *
 * <p>Registration happens at startup, before requests are served. Lookups never lock: they read a
 * concurrent map, a copy-on-write list and an immutable template list published atomically.
 */
public final class ResourceRegistry {

  /**
   * The longest requested URI matched against templates; a longer one matches no template, so it is
   * "Resource not found" unless a resource has exactly that URI. This bounds the work a client can
   * make the matcher do.
   */
  public static final int MAX_TEMPLATE_URI_LENGTH = 2048;

  private static final Comparator<RegisteredResourceTemplate> PRECEDENCE =
      Comparator.<RegisteredResourceTemplate>comparingInt(
              t -> -t.signature().parsed().literalLength())
          .thenComparingInt(t -> t.signature().parsed().reservedCount());

  private final Map<String, RegisteredResource> byUri = new ConcurrentHashMap<>();
  private final List<RegisteredResource> ordered = new CopyOnWriteArrayList<>();
  private final Map<String, StaticResource> staticByUri = new ConcurrentHashMap<>();
  private final List<StaticResource> staticOrdered = new CopyOnWriteArrayList<>();
  private final Map<String, RegisteredResourceTemplate> bySkeleton = new ConcurrentHashMap<>();
  private final Map<String, RegisteredResourceTemplate> byTemplate = new ConcurrentHashMap<>();

  /** An immutable list in precedence order, replaced whole on each template registration. */
  private final AtomicReference<List<RegisteredResourceTemplate>> templates =
      new AtomicReference<>(List.of());

  private volatile boolean frozen;

  /**
   * Registers a resource.
   *
   * @throws IllegalStateException if a resource at the same URI is already registered, naming both
   *     methods, or if the registry was frozen because the resource handlers were already
   *     registered from it
   */
  public void register(RegisteredResource resource) {
    String uri = resource.signature().uri();
    requireNotFrozen("resource", uri);
    StaticResource taken = staticByUri.get(uri);
    if (taken != null) {
      throw duplicate(uri, subject(taken), resource.signature().subject());
    }
    RegisteredResource existing = byUri.putIfAbsent(uri, resource);
    if (existing != null) {
      throw duplicate(uri, existing.signature().subject(), resource.signature().subject());
    }
    ordered.add(resource);
  }

  /**
   * Registers a static resource.
   *
   * @throws IllegalStateException if a resource of either kind is already registered at the same
   *     URI, or if the registry was frozen because the resource handlers were already registered
   *     from it
   */
  public void register(StaticResource resource) {
    String uri = resource.uri();
    requireNotFrozen("resource", uri);
    RegisteredResource method = byUri.get(uri);
    if (method != null) {
      throw duplicate(uri, method.signature().subject(), subject(resource));
    }
    StaticResource taken = staticByUri.putIfAbsent(uri, resource);
    if (taken != null) {
      throw duplicate(uri, subject(taken), subject(resource));
    }
    staticOrdered.add(resource);
  }

  private static String subject(StaticResource resource) {
    return "static resource '" + resource.descriptor().name() + "'";
  }

  private static IllegalStateException duplicate(String uri, String first, String second) {
    return new IllegalStateException(
        "Duplicate resource URI '%s': %s and %s both declare it; keep one"
            .formatted(uri, first, second));
  }

  /**
   * Registers a resource template.
   *
   * @throws IllegalStateException if a template with the same skeleton (the same template but for
   *     its variable names, so it would match the same URIs) is already registered, naming both, or
   *     if the registry was frozen because the resource handlers were already registered from it
   */
  public void register(RegisteredResourceTemplate template) {
    ResourceTemplateSignature signature = template.signature();
    requireNotFrozen("resource template", signature.uriTemplate());
    RegisteredResourceTemplate existing = bySkeleton.putIfAbsent(signature.skeleton(), template);
    if (existing != null) {
      throw new IllegalStateException(
          ("Resource templates '%s' (%s) and '%s' (%s) differ only in their variable names, so"
                  + " they match the same URIs; remove one or change its literal text")
              .formatted(
                  existing.signature().uriTemplate(),
                  describe(existing.signature()),
                  signature.uriTemplate(),
                  describe(signature)));
    }
    byTemplate.put(signature.uriTemplate(), template);
    templates.updateAndGet(current -> withTemplate(current, template));
  }

  /** Returns every resource, in registration order. */
  public List<RegisteredResource> resources() {
    return List.copyOf(ordered);
  }

  /** Returns every static resource, in registration order. */
  public List<StaticResource> statics() {
    return List.copyOf(staticOrdered);
  }

  /**
   * Returns every resource template, in precedence order, which is the order {@link #resolve} tries
   * them and the order {@code resources/templates/list} lists them.
   */
  public List<RegisteredResourceTemplate> templates() {
    return templates.get();
  }

  /** Returns the resource at exactly that URI, or empty if there is none. */
  public Optional<RegisteredResource> find(String uri) {
    return Optional.ofNullable(byUri.get(uri));
  }

  /** Returns the static resource at exactly that URI, or empty if there is none. */
  public Optional<StaticResource> findStatic(String uri) {
    return Optional.ofNullable(staticByUri.get(uri));
  }

  /**
   * Returns the template written exactly as {@code uriTemplate}, or empty if there is none; this is
   * how a completion reference names a template, not how a URI is matched (see {@link #resolve}).
   */
  public Optional<RegisteredResourceTemplate> findTemplate(String uriTemplate) {
    return Optional.ofNullable(byTemplate.get(uriTemplate));
  }

  /**
   * Returns what reads {@code uri}: the resource at exactly that URI, else (if the URI is no longer
   * than {@link #MAX_TEMPLATE_URI_LENGTH}) the first template in precedence order that matches it,
   * with its decoded variables; empty if nothing does. A resource or template whose handler {@code
   * visible} refuses counts as absent: a hidden non-template resource lets a template that matches
   * its URI answer.
   *
   * @param visible whether the caller may use a handler
   */
  Optional<ResourceMatch> resolve(String uri, Predicate<HandlerInvoker> visible) {
    StaticResource content = staticByUri.get(uri);
    if (content != null) {
      return Optional.of(new ResourceMatch.Static(content, uri));
    }
    RegisteredResource resource = byUri.get(uri);
    if (resource != null && visible.test(resource.invoker())) {
      return Optional.of(
          new ResourceMatch.Method(
              resource.invoker(),
              resource.signature().mimeType(),
              Map.of(),
              "resource '" + uri + "'",
              resource.signature().uri()));
    }
    if (uri.length() > MAX_TEMPLATE_URI_LENGTH) {
      return Optional.empty();
    }
    for (RegisteredResourceTemplate template : templates.get()) {
      ResourceTemplateSignature signature = template.signature();
      Optional<Map<String, String>> variables = signature.parsed().match(uri);
      // Match first: the gate is asked only of a template that would answer this URI.
      if (variables.isPresent() && visible.test(template.invoker())) {
        return Optional.of(
            new ResourceMatch.Method(
                template.invoker(),
                signature.mimeType(),
                variables.get(),
                "resource template '" + signature.uriTemplate() + "'",
                signature.uriTemplate()));
      }
    }
    return Optional.empty();
  }

  /**
   * Returns whether the registry holds nothing a client could list or read: no resource and no
   * template. This is the one test of whether the resource methods and capability exist, so it must
   * cover every kind of entry the registry holds.
   */
  public boolean isEmpty() {
    return ordered.isEmpty() && staticOrdered.isEmpty() && templates.get().isEmpty();
  }

  /** Rejects every later registration; called once the resource handlers are registered. */
  void freeze() {
    frozen = true;
  }

  private void requireNotFrozen(String kind, String uri) {
    if (frozen) {
      throw new IllegalStateException(
          "Cannot register %s '%s': the resource list was already published".formatted(kind, uri));
    }
  }

  /** Returns {@code current} with {@code template} added, in precedence order. */
  private static List<RegisteredResourceTemplate> withTemplate(
      List<RegisteredResourceTemplate> current, RegisteredResourceTemplate template) {
    List<RegisteredResourceTemplate> next = new ArrayList<>(current);
    next.add(template);
    // A stable sort, so registration order breaks a tie.
    next.sort(PRECEDENCE);
    return List.copyOf(next);
  }

  private static String describe(ResourceTemplateSignature signature) {
    return HandlerMethod.describe(
        ResourceTemplateSignature.LABEL,
        signature.handler().method(),
        signature.handler().beanClass());
  }
}
