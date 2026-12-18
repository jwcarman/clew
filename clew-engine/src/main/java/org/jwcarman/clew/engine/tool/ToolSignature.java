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
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.methodical.Named;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one tool method, derived once at startup; the single source for its
 * input schema, output schema and argument binding.
 *
 * <p>Every type is resolved against {@code beanClass}, so type variables bound by a subclass of a
 * generic base resolve. {@code title} and {@code description} are null when the annotation leaves
 * them empty. {@code resultType} is {@link #VOID} for {@code void} and {@code Void} methods.
 */
public record ToolSignature(
    String name,
    String title,
    String description,
    Method method,
    Class<?> beanClass,
    List<ToolParameter> parameters,
    TypeRef<?> resultType) {

  /** The result type of a tool that returns nothing ({@code void} or {@code Void}). */
  public static final TypeRef<Void> VOID = TypeRef.of(void.class);

  private static final Pattern ACRONYM_BOUNDARY = Pattern.compile("([A-Z]+)([A-Z][a-z])");
  private static final Pattern WORD_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
  private static final String REACTIVE_STREAMS_PUBLISHER = "org.reactivestreams.Publisher";

  /** Creates a signature, copying {@code parameters}. */
  public ToolSignature {
    parameters = List.copyOf(parameters);
  }

  /** Returns whether the tool returns nothing. */
  public boolean returnsVoid() {
    return VOID.equals(resultType);
  }

  /**
   * Derives the signature of {@code method} as a tool of {@code beanClass}.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}
   * @throws IllegalStateException if a parameter or the result has a type clew cannot describe, or
   *     the result is an {@code Optional}, a future or a reactive publisher
   */
  public static ToolSignature of(Method method, Class<?> beanClass) {
    if (!method.getDeclaringClass().isAssignableFrom(beanClass)) {
      throw new IllegalArgumentException(
          "Method %s is not a method of %s".formatted(method, beanClass.getName()));
    }
    ClewTool tool = method.getAnnotation(ClewTool.class);
    String name = tool == null ? "" : tool.name();
    Parameter[] declared = method.getParameters();
    List<ToolParameter> parameters = new ArrayList<>(declared.length);
    Map<String, Integer> positions = new HashMap<>();
    for (int i = 0; i < declared.length; i++) {
      ToolParameter parameter = parameter(declared[i], i, method, beanClass);
      Integer previous = positions.putIfAbsent(parameter.name(), i);
      if (previous != null) {
        throw new IllegalStateException(
            "Tool method %s.%s has two parameters named '%s', at positions %d and %d"
                .formatted(beanClass.getName(), method.getName(), parameter.name(), previous, i));
      }
      parameters.add(parameter);
    }
    return new ToolSignature(
        name.isEmpty() ? kebabCase(method.getName()) : name,
        tool == null ? null : emptyToNull(tool.title()),
        tool == null ? null : emptyToNull(tool.description()),
        method,
        beanClass,
        parameters,
        resultType(method, beanClass));
  }

  private static ToolParameter parameter(
      Parameter parameter, int position, Method method, Class<?> beanClass) {
    TypeRef<?> type = TypeRef.parameterType(parameter, beanClass);
    if (!type.unresolvedVariables().isEmpty()) {
      throw new IllegalStateException(
          "Tool method %s.%s has parameter '%s' of type %s, whose type variables %s cannot be resolved against %s"
              .formatted(
                  beanClass.getName(),
                  method.getName(),
                  parameter.getName(),
                  type.type().getTypeName(),
                  type.unresolvedVariables(),
                  beanClass.getName()));
    }
    ClewParam clewParam = parameter.getAnnotation(ClewParam.class);
    boolean optional = type.erasure() == Optional.class;
    return new ToolParameter(
        parameterName(parameter, position, clewParam, method, beanClass),
        type,
        !optional && (clewParam == null || clewParam.required()),
        clewParam == null ? null : emptyToNull(clewParam.description()));
  }

  private static String parameterName(
      Parameter parameter, int position, ClewParam clewParam, Method method, Class<?> beanClass) {
    if (clewParam != null && !clewParam.name().isEmpty()) {
      return clewParam.name();
    }
    Named named = parameter.getAnnotation(Named.class);
    if (named != null) {
      return named.value();
    }
    if (!parameter.isNamePresent()) {
      throw new IllegalStateException(
          ("Tool method %s.%s: parameter %d has no name; compile with -parameters or set"
                  + " @ClewParam(name = ...)")
              .formatted(beanClass.getName(), method.getName(), position));
    }
    return parameter.getName();
  }

  private static TypeRef<?> resultType(Method method, Class<?> beanClass) {
    TypeRef<?> type = TypeRef.returnType(method, beanClass);
    Class<?> erasure = type.erasure();
    if (erasure == void.class || erasure == Void.class) {
      return VOID;
    }
    resultTypeProblem(type)
        .ifPresent(problem -> {
          throw new IllegalStateException(
              "Tool method %s.%s returns %s, which is not supported: %s"
                  .formatted(
                      beanClass.getName(), method.getName(), type.type().getTypeName(), problem));
        });
    return type;
  }

  /** Why {@code type} cannot be a tool's result type, or empty if it can. */
  static Optional<String> resultTypeProblem(TypeRef<?> type) {
    if (!type.unresolvedVariables().isEmpty()) {
      return Optional.of(
          "its type variables " + type.unresolvedVariables() + " cannot be resolved");
    }
    if (type.isWildcard()) {
      return Optional.of("a bare wildcard type cannot be described by an output schema");
    }
    Class<?> erasure = type.erasure();
    if (erasure == Optional.class) {
      return Optional.of(
          "return the value instead of an Optional; for an absent value return a result record"
              + " with a nullable field, or throw ClewToolException");
    }
    if (Future.class.isAssignableFrom(erasure) || CompletionStage.class.isAssignableFrom(erasure)) {
      return Optional.of(
          "return the value directly instead of a future; tools run on their own virtual thread"
              + " and may block");
    }
    if (Flow.Publisher.class.isAssignableFrom(erasure) || isReactiveStreamsPublisher(erasure)) {
      return Optional.of("reactive publishers are not supported; return the value directly");
    }
    return Optional.empty();
  }

  /** Matches by name so clew needs no Reactive Streams dependency. */
  private static boolean isReactiveStreamsPublisher(Class<?> type) {
    if (type == null) {
      return false;
    }
    if (type.getName().equals(REACTIVE_STREAMS_PUBLISHER)) {
      return true;
    }
    return isReactiveStreamsPublisher(type.getSuperclass())
        || Arrays.stream(type.getInterfaces()).anyMatch(ToolSignature::isReactiveStreamsPublisher);
  }

  private static String kebabCase(String name) {
    String split = ACRONYM_BOUNDARY.matcher(name).replaceAll("$1-$2");
    return WORD_BOUNDARY.matcher(split).replaceAll("$1-$2").toLowerCase(Locale.ROOT);
  }

  private static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }
}
