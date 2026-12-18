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
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.HeaderSafe;
import org.jwcarman.specular.TypeRef;

/**
 * Everything clew knows about one tool method, derived once at startup: its name, title and
 * description, and the {@link HandlerMethod} that is the single source for its input schema, output
 * schema and argument binding.
 *
 * <p>{@code title} and {@code description} are null when the annotation leaves them empty.
 */
public record ToolSignature(String name, String title, String description, HandlerMethod handler) {

  private static final String LABEL = "Tool method";

  /** Requires the name and the handler method. */
  public ToolSignature {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(handler, "handler");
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

  /** Returns the tool's result type, or {@link HandlerMethod#VOID} for none. */
  public TypeRef<?> resultType() {
    return handler.resultType();
  }

  /** Returns whether the tool returns nothing. */
  public boolean returnsVoid() {
    return handler.returnsVoid();
  }

  /**
   * Derives the signature of {@code method} as a tool of {@code beanClass}.
   *
   * @throws IllegalArgumentException if {@code method} is not a method of {@code beanClass}
   * @throws IllegalStateException if {@link HandlerMethod#of} rejects the method, or if the tool
   *     name cannot travel in the {@code Mcp-Name} header
   */
  public static ToolSignature of(Method method, Class<?> beanClass) {
    HandlerMethod handler = HandlerMethod.of(method, beanClass, LABEL);
    ClewTool tool = method.getAnnotation(ClewTool.class);
    String name = HandlerNames.nameOrDefault(tool == null ? "" : tool.name(), method);
    HeaderSafe.problem(name)
        .ifPresent(problem -> {
          throw new IllegalStateException(
              ("%s %s.%s has the name '%s', which cannot travel in the Mcp-Name header, so the"
                      + " tool could never be called: %s")
                  .formatted(
                      LABEL,
                      beanClass.getName(),
                      method.getName(),
                      name.replaceAll("\\p{Cntrl}", "?"),
                      problem));
        });
    return new ToolSignature(
        name,
        tool == null ? null : emptyToNull(tool.title()),
        tool == null ? null : emptyToNull(tool.description()),
        handler);
  }

  private static String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }
}
