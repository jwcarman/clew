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

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The default name of a handler: its method name in snake_case ({@code findTrails} becomes {@code
 * find_trails}).
 */
public final class HandlerNames {

  private static final Pattern ACRONYM_BOUNDARY = Pattern.compile("([A-Z]+)([A-Z][a-z])");
  private static final Pattern WORD_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");

  private HandlerNames() {}

  /** Returns {@code declaredName}, or the default name of {@code method} if it is empty. */
  public static String nameOrDefault(String declaredName, Method method) {
    return declaredName.isEmpty() ? defaultName(method) : declaredName;
  }

  /** Returns the name of {@code method} in snake_case; an acronym becomes one word. */
  public static String defaultName(Method method) {
    String split = ACRONYM_BOUNDARY.matcher(method.getName()).replaceAll("$1_$2");
    return WORD_BOUNDARY.matcher(split).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
  }
}
