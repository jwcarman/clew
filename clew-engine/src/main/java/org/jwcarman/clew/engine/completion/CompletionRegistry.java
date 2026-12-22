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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.resource.ResourceRegistry;

/**
 * The completers a server offers, each for one argument of a registered prompt or one variable of a
 * registered resource template.
 *
 * <p>Register the prompts and templates first: a completer is checked against them. Registration
 * happens at startup, before requests are served. Lookups never lock: they read concurrent maps.
 */
public final class CompletionRegistry {

  private final PromptRegistry prompts;
  private final ResourceRegistry resources;
  private final Map<Key, RegisteredCompletion> byKey = new ConcurrentHashMap<>();
  private final List<RegisteredCompletion> ordered = new CopyOnWriteArrayList<>();
  private final Map<CompletionRef, List<String>> argumentNames = new ConcurrentHashMap<>();
  private volatile boolean frozen;

  /** A completer's identity: what it completes. */
  private record Key(CompletionRef ref, String argument) {}

  /** Creates a registry whose completers complete the arguments of these prompts and templates. */
  public CompletionRegistry(PromptRegistry prompts, ResourceRegistry resources) {
    this.prompts = Objects.requireNonNull(prompts, "prompts");
    this.resources = Objects.requireNonNull(resources, "resources");
  }

  /**
   * Registers a completer.
   *
   * @throws IllegalStateException if the prompt or template it completes does not exist; if the
   *     argument it completes, or a parameter other than a {@code ClewCompletionContext}, is not
   *     one of that prompt's arguments or template's variables; if another completer already
   *     completes the same argument, naming both; or if the registry was frozen because the
   *     completion handlers were already registered from it
   */
  public void register(RegisteredCompletion completion) {
    CompletionSignature signature = completion.signature();
    CompletionRef ref = signature.ref();
    String subject = describe(signature);
    if (frozen) {
      throw new IllegalStateException(
          "Cannot register %s: completers were already published".formatted(subject));
    }
    List<String> arguments =
        argumentsOf(ref)
            .orElseThrow(() ->
                new IllegalStateException(
                    "%s completes %s, which does not exist".formatted(subject, ref.describe())));
    requireArgument(subject, "completes", signature.argument(), ref, arguments);
    for (HandlerParameter parameter : signature.handler().parameters()) {
      if (!parameter.isContext()) {
        requireArgument(subject, "has parameter", parameter.name(), ref, arguments);
      }
    }
    RegisteredCompletion existing =
        byKey.putIfAbsent(new Key(ref, signature.argument()), completion);
    if (existing != null) {
      throw new IllegalStateException(
          "%s and %s both complete argument '%s' of %s; keep one"
              .formatted(
                  describe(existing.signature()), subject, signature.argument(), ref.describe()));
    }
    ordered.add(completion);
  }

  /** Returns the completer of {@code argument} of {@code ref}, or empty if there is none. */
  public Optional<RegisteredCompletion> find(CompletionRef ref, String argument) {
    return Optional.ofNullable(byKey.get(new Key(ref, argument)));
  }

  /**
   * Returns the argument names of the prompt, or the variables of the template, that {@code ref}
   * names, whether or not a completer completes each; empty if {@code ref} names none that {@code
   * caller} may use, which to anyone else is as unknown as a name that was never registered. A
   * completion never calls its target, so the target's {@code permitsWithoutCalling} decides, never
   * its {@code permits}.
   *
   * <p>The names are those of the prompts and templates registered when the completion handlers
   * were registered from this registry.
   */
  public Optional<List<String>> argumentsVisibleTo(CompletionRef ref, ClewIdentity caller) {
    boolean visible =
        ref.isPrompt()
            ? prompts
                .find(ref.name())
                .filter(p -> p.invoker().permitsWithoutCalling(caller))
                .isPresent()
            : resources
                .findTemplate(ref.name())
                .filter(t -> t.invoker().permitsWithoutCalling(caller))
                .isPresent();
    return visible ? Optional.ofNullable(argumentNames.get(ref)) : Optional.empty();
  }

  /**
   * Returns whether there is no completer: the one test of whether {@code completion/complete} and
   * the {@code completions} capability exist.
   */
  public boolean isEmpty() {
    return byKey.isEmpty();
  }

  /** Returns every completer, in registration order. */
  public List<RegisteredCompletion> all() {
    return List.copyOf(ordered);
  }

  /**
   * Returns whether {@code ref} is a resource reference naming a registered non-template resource,
   * which has no arguments to complete, that {@code caller} may read; to anyone else it is absent.
   * A static resource, such as a file view, is open to every caller.
   */
  public boolean namesStaticResource(CompletionRef ref, ClewIdentity caller) {
    return !ref.isPrompt()
        && (resources.findStatic(ref.name()).isPresent()
            || resources
                .find(ref.name())
                .filter(r -> r.invoker().permitsWithoutCalling(caller))
                .isPresent());
  }

  /**
   * Rejects every later registration, and reads the argument names of every prompt and template
   * once, for the requests; called once the completion handlers are registered.
   */
  void freeze() {
    prompts
        .all()
        .forEach(prompt ->
            argumentNames.put(
                CompletionRef.prompt(prompt.signature().name()),
                argumentNames(prompt.signature().handler())));
    resources
        .templates()
        .forEach(template ->
            argumentNames.put(
                CompletionRef.resourceTemplate(template.signature().uriTemplate()),
                template.signature().variables()));
    frozen = true;
  }

  /** The argument names of the prompt, or the variables of the template, {@code ref} names. */
  private Optional<List<String>> argumentsOf(CompletionRef ref) {
    if (ref.isPrompt()) {
      return prompts.find(ref.name()).map(prompt -> argumentNames(prompt.signature().handler()));
    }
    return resources.findTemplate(ref.name()).map(template -> template.signature().variables());
  }

  private static List<String> argumentNames(HandlerMethod handler) {
    return handler.parameters().stream()
        .filter(parameter -> !parameter.isContext())
        .map(HandlerParameter::name)
        .toList();
  }

  private static void requireArgument(
      String subject, String role, String name, CompletionRef ref, List<String> arguments) {
    if (!arguments.contains(name)) {
      throw new IllegalStateException(
          "%s %s '%s', which is not one of the %s of %s: %s"
              .formatted(
                  subject,
                  role,
                  name,
                  ref.isPrompt() ? "arguments" : "variables",
                  ref.describe(),
                  arguments));
    }
  }

  private static String describe(CompletionSignature signature) {
    return HandlerMethod.describe(
        CompletionSignature.LABEL, signature.handler().method(), signature.handler().beanClass());
  }
}
