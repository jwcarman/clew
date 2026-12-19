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

import java.util.Objects;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.internal.ArgumentResolver;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.handler.internal.Invocation;
import org.jwcarman.methodical.MethodInterceptor;
import org.jwcarman.methodical.MethodInvocation;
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

  private final HandlerMethod handler;
  private final Object bean;
  private final ArgumentResolver resolver;
  private final HandlerGate gate;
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
    this(handler, bean, resolver, HandlerGate.OPEN);
  }

  private HandlerInvoker(
      HandlerMethod handler, Object bean, ArgumentResolver resolver, HandlerGate gate) {
    if (!handler.beanClass().isInstance(bean)) {
      throw new IllegalArgumentException(
          "Bean %s is not an instance of %s"
              .formatted(bean.getClass().getName(), handler.beanClass().getName()));
    }
    this.handler = handler;
    this.bean = bean;
    this.resolver = resolver;
    this.gate = Objects.requireNonNull(gate, "gate");
    var builder =
        MethodInvoker.builder(handler.method(), bean, Invocation.class).resolver(resolver);
    if (!gate.isOpen()) {
      builder.interceptor(gateInterceptor(gate));
    }
    this.invoker = builder.build();
  }

  /** Builds a gated call from what methodical bound and the request's context. */
  private static MethodInterceptor<Invocation> gateInterceptor(HandlerGate gate) {
    return (MethodInvocation<? extends Invocation> invocation) -> {
      ClewContext context = invocation.argument().context();
      boolean taskRun =
          context instanceof HandlerContext handlerContext && handlerContext.taskRun();
      ClewIdentity caller = context == null ? ClewIdentity.ANONYMOUS : context.identity();
      return gate.invoke(
          new GatedCall(
              invocation.method(),
              invocation.target(),
              invocation.resolvedParameters(),
              caller,
              taskRun),
          invocation::proceed);
    };
  }

  /**
   * Returns an invoker for the same handler, bean and argument binding that runs under {@code
   * gate}. An open gate adds no interceptor; a closed one is called around the handler once its
   * arguments are bound.
   */
  public HandlerInvoker withGate(HandlerGate gate) {
    return new HandlerInvoker(handler, bean, resolver, gate);
  }

  /** The gate this invoker runs under; {@link HandlerGate#OPEN} unless one was set. */
  public HandlerGate gate() {
    return gate;
  }

  /**
   * The argument-free check: whether {@code caller} may use this handler at all. True for an open
   * gate.
   */
  public boolean permits(ClewIdentity caller) {
    return gate.permits(caller);
  }

  /**
   * The argument-free check at the start of a call: whether {@code caller} may call this handler.
   * The same decision as {@link #permits}, which a gate may report as a refused call. True for an
   * open gate.
   */
  public boolean admits(ClewIdentity caller) {
    return gate.admits(caller);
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
