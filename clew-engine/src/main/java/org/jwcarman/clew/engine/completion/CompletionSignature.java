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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.handler.StringSourced;
import org.jwcarman.clew.model.completion.CompleteResult;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one completer method, derived once at startup: the prompt or resource
 * template it completes, the argument it completes, and the {@link HandlerMethod} that is the
 * single source for its parameters and their binding.
 *
 * <p>Whether the prompt or template and the argument exist is checked when the completer is
 * registered ({@link CompletionRegistry#register}), since only the registry knows them.
 */
public record CompletionSignature(CompletionRef ref, String argument, HandlerMethod handler) {

  /** Starts every startup error about a completer method. */
  static final String LABEL = "Completion method";

  /** Requires all three. */
  public CompletionSignature {
    Objects.requireNonNull(ref, "ref");
    Objects.requireNonNull(argument, "argument");
    Objects.requireNonNull(handler, "handler");
  }

  /**
   * Derives the signature of {@code method}, annotated with {@link ClewCompletion}, as a completer
   * of {@code beanClass}, whose parameters {@code converter} converts.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}, or is
   *     not annotated with {@link ClewCompletion}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method; if the annotation
   *     sets both or neither of {@code prompt} and {@code resourceTemplate}, or an empty {@code
   *     argument}; if {@code converter} cannot convert a parameter's type; if a parameter other
   *     than the completed argument and a {@code ClewCompletionContext} is required or primitive;
   *     or if the return type is neither {@code List<String>} nor {@code CompleteResult}
   */
  public static CompletionSignature of(
      Method method, Class<?> beanClass, StringConverter converter) {
    return of(method, beanClass, converter, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class, StringConverter)}, resolving each parameter description with
   * {@code text}.
   *
   * @throws IllegalStateException also if a description has a placeholder {@code text} cannot
   *     resolve
   */
  public static CompletionSignature of(
      Method method, Class<?> beanClass, StringConverter converter, AnnotationText text) {
    ClewCompletion annotation = method.getAnnotation(ClewCompletion.class);
    if (annotation == null) {
      throw new IllegalArgumentException(
          "Method %s is not annotated with @ClewCompletion".formatted(method));
    }
    HandlerMethod handler =
        HandlerMethod.of(method, beanClass, LABEL, HandlerKind.COMPLETION, text);
    String subject = HandlerMethod.describe(LABEL, method, beanClass);
    CompletionRef ref = ref(subject, annotation);
    if (annotation.argument().isEmpty()) {
      throw new IllegalStateException(
          "%s has an empty @ClewCompletion argument; name the argument or variable it completes"
              .formatted(subject));
    }
    StringSourced.requireConvertible(handler, LABEL, converter);
    requireOptionalContext(subject, annotation.argument(), handler);
    if (!isCompletionResult(handler.resultType())) {
      throw new IllegalStateException(
          "%s returns %s, which a completer cannot return; return List<String> or CompleteResult"
              .formatted(subject, handler.resultType().type().getTypeName()));
    }
    return new CompletionSignature(ref, annotation.argument(), handler);
  }

  /**
   * Every parameter but the completed argument and a {@code ClewCompletionContext} receives a value
   * from {@code context.arguments}, which clients need not send, so it must be optional. A
   * primitive cannot be: its absent value (0 or false) could not be told from a value the client
   * sent.
   */
  private static void requireOptionalContext(
      String subject, String argument, HandlerMethod handler) {
    for (HandlerParameter parameter : handler.parameters()) {
      if (parameter.isContext() || parameter.name().equals(argument)) {
        continue;
      }
      if (parameter.type().erasure().isPrimitive()) {
        throw new IllegalStateException(
            ("%s has the primitive parameter '%s', read from context.arguments, whose absent value"
                    + " could not be told from one the client sent; declare it Optional or @Nullable (on the boxed"
                    + " type); clients need not send context.arguments")
                .formatted(subject, parameter.name()));
      }
      if (parameter.required()) {
        throw new IllegalStateException(
            ("%s has the required parameter '%s', read from context.arguments; declare it Optional or"
                    + " @Nullable; clients need not send context.arguments")
                .formatted(subject, parameter.name()));
      }
    }
  }

  private static CompletionRef ref(String subject, ClewCompletion annotation) {
    boolean prompt = !annotation.prompt().isEmpty();
    boolean template = !annotation.resourceTemplate().isEmpty();
    if (prompt == template) {
      throw new IllegalStateException(
          ("%s must set exactly one of prompt and resourceTemplate on @ClewCompletion, naming the"
                  + " prompt or resource template it completes")
              .formatted(subject));
    }
    return prompt
        ? CompletionRef.prompt(annotation.prompt())
        : CompletionRef.resourceTemplate(annotation.resourceTemplate());
  }

  private static boolean isCompletionResult(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (List.class.isAssignableFrom(erasure)) {
      return type.typeArgument(List.class, 0).filter(CompletionSignature::isString).isPresent();
    }
    return erasure == CompleteResult.class;
  }

  /** {@code String}, or a wildcard bounded above by it ({@code ? extends String}). */
  private static boolean isString(TypeRef<?> element) {
    if (element.isWildcard()) {
      return element.upperBounds().stream().anyMatch(bound -> bound.erasure() == String.class);
    }
    return element.erasure() == String.class;
  }
}
