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

import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.engine.handler.internal.ArgumentResolver;
import org.jwcarman.clew.engine.handler.internal.Invocation;
import org.jwcarman.methodical.MethodInvoker;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Invokes one handler method on its bean, binding the arguments object to parameters by the names
 * and types in its {@link HandlerMethod}; built once, then safe to call from any thread. Arguments
 * are JSON read by a mapper (tools) or strings converted by a {@link StringConverter} (prompts,
 * resource templates and completers); a handler with no arguments (a static resource) only receives
 * its context.
 */
public final class HandlerInvoker {

  private final MethodInvoker<Invocation> invoker;

  /**
   * Builds the invoker; all reflection happens here.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the handler's bean class
   */
  public HandlerInvoker(HandlerMethod handler, Object bean, ObjectMapper mapper) {
    this(handler, bean, ArgumentResolver.json(handler.parameters(), mapper));
  }

  /**
   * Builds an invoker whose arguments are strings, each converted to its parameter's type by {@code
   * converter}; all reflection happens here. Check the parameters with {@link
   * StringSourced#requireConvertible} first.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the handler's bean class
   */
  public HandlerInvoker(HandlerMethod handler, Object bean, StringConverter converter) {
    this(handler, bean, ArgumentResolver.strings(handler.parameters(), converter));
  }

  /**
   * Builds an invoker for a handler that takes no arguments, only {@link ClewContext} parameters if
   * any; all reflection happens here.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the handler's bean
   *     class, or a parameter is not a {@code ClewContext}
   */
  public HandlerInvoker(HandlerMethod handler, Object bean) {
    this(handler, bean, ArgumentResolver.contextOnly(handler.parameters()));
  }

  private HandlerInvoker(HandlerMethod handler, Object bean, ArgumentResolver resolver) {
    if (!handler.beanClass().isInstance(bean)) {
      throw new IllegalArgumentException(
          "Bean %s is not an instance of %s"
              .formatted(bean.getClass().getName(), handler.beanClass().getName()));
    }
    this.invoker =
        MethodInvoker.builder(handler.method(), bean, Invocation.class).resolver(resolver).build();
  }

  /**
   * Binds {@code arguments} (null means none) and {@code context} (passed to every {@link
   * ClewContext} parameter) and invokes the handler, returning its value as-is, or null for a
   * {@code void} handler.
   *
   * @throws ArgumentException if an argument is missing or cannot be read into its type
   * @throws RuntimeException whatever the handler throws; a checked exception arrives wrapped, with
   *     the original as its cause
   */
  public Object invoke(JsonNode arguments, ClewContext context) {
    return invoker.invoke(new Invocation(arguments, context));
  }
}
