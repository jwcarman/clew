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

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.engine.ParamHeaders;
import org.jwcarman.clew.engine.apps.AppLink;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Descriptions;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.clew.engine.handler.IconSources;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.tool.ToolAnnotations;

/**
 * Everything clew knows about one tool method, derived once at startup: its name, title and
 * description, and the {@link HandlerMethod} that is the single source for its input schema, output
 * schema and argument binding.
 *
 * <p>{@code title} is null when the annotation leaves it empty; {@code description} is required;
 * {@code app} is null when the tool links to no view.
 */
public record ToolSignature(
    String name,
    String title,
    String description,
    ToolAnnotations annotations,
    List<Icon> icons,
    HandlerMethod handler,
    AppLink app) {

  /** Starts every startup error about a tool method. */
  static final String LABEL = "Tool method";

  /** A header suffix clew accepts: a safe subset of the HTTP token characters. */
  private static final Pattern HEADER_SUFFIX = Pattern.compile("[A-Za-z0-9-]+");

  /** Requires the name and the handler method. */
  public ToolSignature {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(handler, "handler");
    icons = List.copyOf(icons);
  }

  /** Returns the tool method. */
  public Method method() {
    return handler.method();
  }

  /** Returns the class the tool's types are resolved against. */
  public Class<?> beanClass() {
    return handler.beanClass();
  }

  /** Returns the tool's arguments, in method parameter order. */
  public List<HandlerParameter> parameters() {
    return handler.parameters();
  }

  /** Names the tool method in a startup error, as {@link HandlerMethod#describe} does. */
  String subject() {
    return HandlerMethod.describe(LABEL, method(), beanClass());
  }

  /** Returns whether the tool returns nothing. */
  public boolean returnsVoid() {
    return handler.returnsVoid();
  }

  /**
   * Derives the signature of {@code method} as a tool of {@code beanClass}.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method, if the tool name
   *     cannot travel in the {@code Mcp-Name} header, if a {@code @ClewParam(header)} is not
   *     letters, digits and {@code -}, or repeats another parameter's ignoring case, or if the
   *     tool, an argument or a component of a record argument has no description (see {@link
   *     Descriptions})
   */
  public static ToolSignature of(Method method, Class<?> beanClass) {
    return of(method, beanClass, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #of(Method, Class)}, resolving the title, the description and each parameter
   * description with {@code text}; the name is never resolved.
   *
   * @throws IllegalStateException also if one of them has a placeholder {@code text} cannot resolve
   */
  public static ToolSignature of(Method method, Class<?> beanClass, AnnotationText text) {
    HandlerMethod handler = HandlerMethod.of(method, beanClass, LABEL, HandlerKind.TOOL, text);
    ClewTool tool = method.getAnnotation(ClewTool.class);
    String name = HandlerNames.nameOrDefault(tool == null ? "" : tool.name(), method);
    String subject = HandlerMethod.describe(LABEL, method, beanClass);
    HeaderSafe.requireName(subject, name);
    requireHeaders(subject, handler.parameters());
    String description =
        Descriptions.requireHandler(
            "ClewTool",
            method,
            beanClass,
            tool == null
                ? null
                : AnnotationText.resolve(
                    text, subject, "@ClewTool description", tool.description()));
    Descriptions.requireParameters(handler);
    return new ToolSignature(
        name,
        tool == null
            ? null
            : emptyToNull(AnnotationText.resolve(text, subject, "@ClewTool title", tool.title())),
        description,
        tool == null ? null : annotations(tool),
        IconSources.of(subject, method.getAnnotationsByType(ClewIcon.class)),
        handler,
        AppLink.of(method, beanClass, name, subject).orElse(null));
  }

  /** The stated hints, or {@code null} when none is stated; the title travels as the tool's. */
  private static ToolAnnotations annotations(ClewTool tool) {
    Boolean readOnly = stated(tool.readOnly());
    Boolean destructive = stated(tool.destructive());
    Boolean idempotent = stated(tool.idempotent());
    Boolean openWorld = stated(tool.openWorld());
    if (readOnly == null && destructive == null && idempotent == null && openWorld == null) {
      return null;
    }
    return new ToolAnnotations(null, readOnly, destructive, idempotent, openWorld);
  }

  private static Boolean stated(Hint hint) {
    return switch (hint) {
      case DEFAULT -> null;
      case TRUE -> Boolean.TRUE;
      case FALSE -> Boolean.FALSE;
    };
  }

  /** Header suffixes must be well-formed and, as header names are, unique ignoring case. */
  private static void requireHeaders(String subject, List<HandlerParameter> parameters) {
    Map<String, HandlerParameter> seen = new HashMap<>();
    for (HandlerParameter parameter : parameters) {
      String header = parameter.header();
      if (header == null) {
        continue;
      }
      if (!HEADER_SUFFIX.matcher(header).matches()) {
        throw new IllegalStateException(
            ("%s: parameter '%s' has @ClewParam(header = \"%s\"), but a header suffix must be"
                    + " letters, digits and '-' only")
                .formatted(subject, parameter.name(), header.replaceAll("\\p{Cntrl}", "?")));
      }
      HandlerParameter earlier = seen.putIfAbsent(header.toLowerCase(Locale.ROOT), parameter);
      if (earlier != null) {
        throw new IllegalStateException(
            ("%s: parameters '%s' and '%s' both map to header %s%s; header names ignore case, so"
                    + " each parameter needs its own")
                .formatted(subject, earlier.name(), parameter.name(), ParamHeaders.PREFIX, header));
      }
    }
  }

  private static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }
}
