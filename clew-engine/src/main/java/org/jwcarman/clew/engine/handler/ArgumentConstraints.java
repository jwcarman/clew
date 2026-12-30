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
package org.jwcarman.clew.engine.handler;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads the failure of a handler whose bean Spring validates ({@code @Validated}): an argument that
 * breaks a Jakarta Validation constraint is the client's mistake, not the handler's. Loaded only
 * when the Jakarta Validation jar is on the class path.
 */
final class ArgumentConstraints {

  private ArgumentConstraints() {}

  /** An argument, by its position in the method, and what is wrong with it. */
  private record Broken(int position, String message) {}

  /**
   * The argument of {@code handler} that {@code cause} refuses, the first in the method's order.
   * Empty for any other failure, which includes a violation in a bean the handler itself called or
   * in the handler's own result.
   */
  static Optional<ArgumentException> refusal(HandlerMethod handler, Throwable cause) {
    if (!(cause instanceof ConstraintViolationException violated)) {
      return Optional.empty();
    }
    return violated.getConstraintViolations().stream()
        .flatMap(violation -> broken(handler, violation))
        .min(Comparator.comparingInt(Broken::position).thenComparing(Broken::message))
        .map(broken -> {
          String name = handler.parameters().get(broken.position()).name();
          return new ArgumentException(
              name, "Invalid value for argument '%s': %s".formatted(name, broken.message()), cause);
        });
  }

  private static Stream<Broken> broken(HandlerMethod handler, ConstraintViolation<?> violation) {
    if (violation.getRootBeanClass() != handler.beanClass()) {
      return Stream.empty();
    }
    Iterator<Path.Node> path = violation.getPropertyPath().iterator();
    if (!path.hasNext() || !isMethod(path.next(), handler) || !path.hasNext()) {
      return Stream.empty();
    }
    Path.Node argument = path.next();
    return argument.getKind() == ElementKind.PARAMETER
        ? Stream.of(
            new Broken(
                argument.as(Path.ParameterNode.class).getParameterIndex(), violation.getMessage()))
        : Stream.empty();
  }

  private static boolean isMethod(Path.Node node, HandlerMethod handler) {
    List<Class<?>> types = Arrays.asList(handler.method().getParameterTypes());
    return node.getKind() == ElementKind.METHOD
        && node.getName().equals(handler.method().getName())
        && node.as(Path.MethodNode.class).getParameterTypes().equals(types);
  }
}
