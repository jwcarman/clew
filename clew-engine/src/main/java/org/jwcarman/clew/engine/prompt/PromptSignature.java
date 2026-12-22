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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Descriptions;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.clew.engine.handler.IconSources;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.handler.StringSourced;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.prompt.PromptArgument;
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one prompt method, derived once at startup: its name, title and
 * description, and the {@link HandlerMethod} that is the single source for its arguments and their
 * binding.
 *
 * <p>{@code title} and {@code description} are null when the annotation leaves them empty.
 */
public record PromptSignature(
    String name, String title, String description, List<Icon> icons, HandlerMethod handler) {

  private static final String LABEL = "Prompt method";

  /** Requires the name and the handler method. */
  public PromptSignature {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(handler, "handler");
    icons = List.copyOf(icons);
  }

  /** Names the prompt method in a startup error, as {@link HandlerMethod#describe} does. */
  String subject() {
    return HandlerMethod.describe(LABEL, handler.method(), handler.beanClass());
  }

  /** Returns the prompt's arguments, in method parameter order; a context parameter is not one. */
  public List<PromptArgument> arguments() {
    return handler.parameters().stream()
        .filter(parameter -> !parameter.isContext())
        .map(parameter ->
            new PromptArgument(
                parameter.name(), null, parameter.description(), parameter.required()))
        .toList();
  }

  /**
   * Derives the signature of {@code method} as a prompt of {@code beanClass}, whose arguments
   * {@code converter} converts.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method, if {@code
   *     converter} cannot convert a parameter's type, if the return type is not one a prompt may
   *     return, or if the prompt name cannot travel in the {@code Mcp-Name} header
   */
  public static PromptSignature of(Method method, Class<?> beanClass, StringConverter converter) {
    return of(method, beanClass, converter, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class, StringConverter)}, resolving the title, the description and each
   * parameter description with {@code text}; the name is never resolved.
   *
   * @throws IllegalStateException also if one of them has a placeholder {@code text} cannot resolve
   */
  public static PromptSignature of(
      Method method, Class<?> beanClass, StringConverter converter, AnnotationText text) {
    HandlerMethod handler = HandlerMethod.of(method, beanClass, LABEL, HandlerKind.PROMPT, text);
    String subject = HandlerMethod.describe(LABEL, method, beanClass);
    StringSourced.requireConvertible(handler, LABEL, converter);
    if (!isPromptResult(handler.resultType())) {
      throw new IllegalStateException(
          ("%s returns %s, which a prompt cannot return; return String, a ContentBlock,"
                  + " PromptMessage, a List of PromptMessage or GetPromptResult")
              .formatted(subject, handler.resultType().type().getTypeName()));
    }
    ClewPrompt prompt = method.getAnnotation(ClewPrompt.class);
    String name = HandlerNames.nameOrDefault(prompt == null ? "" : prompt.name(), method);
    HeaderSafe.requireName(subject, name);
    String description =
        Descriptions.requireHandler(
            "ClewPrompt",
            method,
            beanClass,
            prompt == null
                ? null
                : AnnotationText.resolve(
                    text, subject, "@ClewPrompt description", prompt.description()));
    Descriptions.requireParameters(handler);
    return new PromptSignature(
        name,
        prompt == null
            ? null
            : emptyToNull(
                AnnotationText.resolve(text, subject, "@ClewPrompt title", prompt.title())),
        description,
        IconSources.of(subject, method.getAnnotationsByType(ClewIcon.class)),
        handler);
  }

  private static boolean isPromptResult(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (List.class.isAssignableFrom(erasure)) {
      return type.typeArgument(List.class, 0).filter(PromptSignature::isMessageType).isPresent();
    }
    return erasure == String.class
        || ContentBlock.class.isAssignableFrom(erasure)
        || erasure == PromptMessage.class
        || erasure == GetPromptResult.class;
  }

  /** {@code PromptMessage}, or a wildcard bounded above by it ({@code ? extends PromptMessage}). */
  private static boolean isMessageType(TypeRef<?> element) {
    if (element.isWildcard()) {
      return element.upperBounds().stream()
          .anyMatch(bound -> bound.erasure() == PromptMessage.class);
    }
    return element.erasure() == PromptMessage.class;
  }

  private static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }
}
