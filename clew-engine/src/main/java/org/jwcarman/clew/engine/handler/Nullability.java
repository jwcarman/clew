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

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Parameter;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Whether a handler parameter, or a field of an argument or result, may be null or left out: it is
 * an {@code Optional}, {@code OptionalInt}, {@code OptionalLong} or {@code OptionalDouble}, or it
 * is not a primitive and carries a {@code @Nullable}, as a declaration or type-use annotation,
 * matched by simple name so that JSpecify, Jakarta and Spring all work.
 */
public final class Nullability {

  private static final Set<Class<?>> OPTIONALS =
      Set.of(Optional.class, OptionalInt.class, OptionalLong.class, OptionalDouble.class);

  private Nullability() {}

  /** Whether {@code type} is one of the {@code Optional} kinds. */
  public static boolean isOptional(Class<?> type) {
    return OPTIONALS.contains(type);
  }

  /** Whether {@code annotation} is a {@code @Nullable}, by simple name. */
  public static boolean isNullable(Annotation annotation) {
    return annotation.annotationType().getSimpleName().equals("Nullable");
  }

  /** Whether {@code type}, if any, carries a type-use {@code @Nullable}. */
  public static boolean isNullable(AnnotatedType type) {
    if (type == null) {
      return false;
    }
    for (Annotation annotation : type.getAnnotations()) {
      if (isNullable(annotation)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether a handler parameter may be null or left out: an {@code Optional} of any kind, or a
   * non-primitive parameter with a {@code @Nullable}.
   */
  public static boolean isNullable(Parameter parameter) {
    Class<?> type = parameter.getType();
    if (isOptional(type)) {
      return true;
    }
    if (type.isPrimitive()) {
      return false;
    }
    for (Annotation annotation : parameter.getAnnotations()) {
      if (isNullable(annotation)) {
        return true;
      }
    }
    return isNullable(parameter.getAnnotatedType());
  }
}
