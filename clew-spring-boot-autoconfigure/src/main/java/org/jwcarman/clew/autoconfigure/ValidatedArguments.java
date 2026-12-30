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
package org.jwcarman.clew.autoconfigure;

import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.AnnotatedWildcardType;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.springframework.aop.PointcutAdvisor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.util.ClassUtils;
import org.springframework.validation.beanvalidation.MethodValidationInterceptor;

/**
 * The startup check of Jakarta Validation constraints on the arguments of a prompt, a resource
 * template or a completer. They have no schema, so only Spring's method validation can enforce a
 * constraint there: without it the handler would run with a value its author believes was checked.
 */
final class ValidatedArguments {

  private static final String CONSTRAINT = "jakarta.validation.Constraint";
  private static final String NOT_NULL = "jakarta.validation.constraints.NotNull";

  private ValidatedArguments() {}

  /**
   * Requires that {@code bean} is validated by Spring if an argument of {@code handler} has a
   * constraint. A {@code @NotNull} that clew itself keeps needs no validation: a required argument
   * is never null, and an {@code Optional} never is.
   *
   * @param label starts the startup error, such as {@code "Prompt method"}
   * @throws IllegalStateException naming the method, the argument and its constraint
   */
  static void require(String label, HandlerMethod handler, Object bean) {
    Parameter[] declared = handler.method().getParameters();
    for (int i = 0; i < declared.length; i++) {
      HandlerParameter parameter = handler.parameters().get(i);
      Optional<String> constraint = constraint(declared[i], parameter);
      if (constraint.isPresent() && !isValidated(bean, handler)) {
        throw new IllegalStateException(
            ("%s: argument '%s' has @%s, which nothing enforces, so any value would pass. Annotate"
                    + " %s with Spring's @Validated and add spring-boot-starter-validation, or"
                    + " remove the constraint and check the value in the method.")
                .formatted(
                    HandlerMethod.describe(label, handler.method(), handler.beanClass()),
                    parameter.name(),
                    constraint.get(),
                    ClassUtils.getShortName(handler.beanClass())));
      }
    }
  }

  /** The simple name of a constraint on the argument or inside its type that clew does not keep. */
  private static Optional<String> constraint(Parameter declared, HandlerParameter parameter) {
    boolean neverNull = parameter.required() || declared.getType() == Optional.class;
    AnnotatedType type = declared.getAnnotatedType();
    return Stream.concat(
            Stream.concat(constraints(declared), constraints(type))
                .filter(name -> !(neverNull && name.equals(NOT_NULL))),
            inside(type).flatMap(ValidatedArguments::constraints))
        .map(ClassUtils::getShortName)
        .findFirst();
  }

  private static Stream<String> constraints(AnnotatedElement element) {
    return MergedAnnotations.from(element).stream(CONSTRAINT)
        .map(constraint -> constraint.getRoot().getType().getName());
  }

  /** The types inside {@code type}, at any depth: type arguments, array elements and bounds. */
  private static Stream<AnnotatedType> inside(AnnotatedType type) {
    List<AnnotatedType> parts =
        switch (type) {
          case AnnotatedParameterizedType generic ->
              Arrays.asList(generic.getAnnotatedActualTypeArguments());
          case AnnotatedArrayType array -> List.of(array.getAnnotatedGenericComponentType());
          case AnnotatedWildcardType wildcard ->
              Stream.of(wildcard.getAnnotatedUpperBounds(), wildcard.getAnnotatedLowerBounds())
                  .flatMap(Arrays::stream)
                  .toList();
          default -> List.of();
        };
    return parts.stream().flatMap(part -> Stream.concat(Stream.of(part), inside(part)));
  }

  /** Whether {@code bean} is a proxy whose method validation covers the handler. */
  private static boolean isValidated(Object bean, HandlerMethod handler) {
    return bean instanceof Advised advised
        && Arrays.stream(advised.getAdvisors())
            .filter(advisor -> advisor.getAdvice() instanceof MethodValidationInterceptor)
            .anyMatch(advisor ->
                advisor instanceof PointcutAdvisor pointcut
                    && AopUtils.canApply(pointcut.getPointcut(), handler.beanClass()));
  }
}
