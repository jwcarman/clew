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

import org.jwcarman.clew.engine.tool.internal.ToolArgumentResolver;
import org.jwcarman.methodical.MethodInvoker;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Invokes one tool method on its bean, binding the {@code arguments} object to parameters by the
 * names and types in its {@link ToolSignature}; built once, then safe to call from any thread.
 */
public final class ToolInvoker {

  private final MethodInvoker<JsonNode> invoker;

  /**
   * Builds the invoker; all reflection happens here.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   */
  public ToolInvoker(ToolSignature sig, Object bean, ObjectMapper mapper) {
    if (!sig.beanClass().isInstance(bean)) {
      throw new IllegalArgumentException(
          "Bean %s is not an instance of %s"
              .formatted(bean.getClass().getName(), sig.beanClass().getName()));
    }
    this.invoker =
        MethodInvoker.builder(sig.method(), bean, JsonNode.class)
            .resolver(new ToolArgumentResolver(sig.parameters(), mapper))
            .build();
  }

  /**
   * Binds {@code arguments} (null means none) and invokes the tool, returning its value as-is, or
   * null for a {@code void} tool.
   *
   * @throws ToolArgumentException if an argument is missing or cannot be read into its type
   * @throws RuntimeException whatever the tool throws; a checked exception arrives wrapped, with
   *     the original as its cause
   */
  public Object invoke(JsonNode arguments) {
    return invoker.invoke(arguments);
  }
}
