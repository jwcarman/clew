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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Whether a handler parameter, or a field of an argument or result, may be null or left out: it is
 * an {@code Optional}, {@code OptionalInt}, {@code OptionalLong} or {@code OptionalDouble}, or it
 * is not a primitive and carries a known {@code @Nullable}, as a declaration or type-use
 * annotation.
 *
 * <p>The known {@code @Nullable} annotations are JSpecify's, Jakarta's, JSR-305's ({@code
 * javax.annotation}), Spring's ({@code org.springframework.lang}), JetBrains', the Checker
 * Framework's, AndroidX's and SpotBugs' ({@code edu.umd.cs.findbugs.annotations}). Each is loaded
 * once, if it is on the class path, and matched by type; any other annotation named {@code
 * Nullable} is not honoured.
 */
public final class Nullability {

  private static final Set<Class<?>> OPTIONALS =
      Set.of(Optional.class, OptionalInt.class, OptionalLong.class, OptionalDouble.class);

  /**
   * The class names of the known {@code @Nullable} annotations, each loaded by name if it is on the
   * class path; clew's AOT hints register each one, so a native image loads them too.
   */
  public static final List<String> KNOWN_ANNOTATIONS =
      List.of(
          "org.jspecify.annotations.Nullable",
          "jakarta.annotation.Nullable",
          "javax.annotation.Nullable",
          "org.springframework.lang.Nullable",
          "org.jetbrains.annotations.Nullable",
          "org.checkerframework.checker.nullness.qual.Nullable",
          "androidx.annotation.Nullable",
          "edu.umd.cs.findbugs.annotations.Nullable");

  private static final List<Class<?>> NULLABLES = load(KNOWN_ANNOTATIONS);

  private Nullability() {}

  /** The named annotations that are on the class path; an absent one is skipped. */
  private static List<Class<?>> load(List<String> names) {
    List<Class<?>> found = new ArrayList<>();
    for (String name : names) {
      try {
        found.add(Class.forName(name, false, Nullability.class.getClassLoader()));
      } catch (ClassNotFoundException | LinkageError _) {
        // Not on the class path, so nothing can carry it. A native image built with exact
        // reachability metadata throws a LinkageError for a name it has no registration for.
      }
    }
    return List.copyOf(found);
  }

  /** Whether {@code type} is one of the {@code Optional} kinds. */
  public static boolean isOptional(Class<?> type) {
    return OPTIONALS.contains(type);
  }

  /** Whether {@code annotation} is one of the known {@code @Nullable} annotations, by type. */
  public static boolean isNullable(Annotation annotation) {
    Class<? extends Annotation> type = annotation.annotationType();
    for (Class<?> nullable : NULLABLES) {
      if (nullable == type) {
        return true;
      }
    }
    return false;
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
   * Whether {@code parameter} carries a known {@code @Nullable}, as a declaration or type-use
   * annotation, whatever its type.
   */
  public static boolean carriesNullable(Parameter parameter) {
    for (Annotation annotation : parameter.getAnnotations()) {
      if (isNullable(annotation)) {
        return true;
      }
    }
    return isNullable(parameter.getAnnotatedType());
  }

  /**
   * Whether a handler parameter may be null or left out: an {@code Optional} of any kind, or a
   * non-primitive parameter with a known {@code @Nullable}.
   */
  public static boolean isNullable(Parameter parameter) {
    Class<?> type = parameter.getType();
    if (isOptional(type)) {
      return true;
    }
    if (type.isPrimitive()) {
      return false;
    }
    return carriesNullable(parameter);
  }
}
