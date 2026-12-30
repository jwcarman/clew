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

import java.lang.reflect.Parameter;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.methodical.MethodInterceptor;
import org.jwcarman.methodical.MethodInvoker;
import org.jwcarman.methodical.ParameterInfo;
import org.jwcarman.methodical.ParameterResolutionException;
import org.jwcarman.methodical.ParameterResolver;
import org.jwcarman.methodical.jackson3.Jackson3ParameterResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Invokes one handler method on its bean, binding the arguments object to parameters by the names
 * and types in its {@link HandlerMethod}; built once, then safe to call from any thread. Arguments
 * are JSON read by a mapper (tools) or strings converted by a {@link StringConverter} (prompts,
 * resource templates and completers); a handler with no arguments (a non-template resource) only
 * receives its context.
 */
public final class HandlerInvoker {

  private final HandlerMethod handler;
  private final Object bean;
  private final ParameterResolver<JsonNode> resolver;
  private final HandlerGate gate;
  private final MethodInvoker<Invocation> invoker;

  /** Builds the invoker; all reflection happens here. */
  public HandlerInvoker(HandlerMethod handler, Object bean, ObjectMapper mapper) {
    this(handler, bean, new Jackson3ParameterResolver(mapper));
  }

  /**
   * Builds an invoker whose arguments are strings, each converted to its parameter's type by {@code
   * converter}; all reflection happens here. Check the parameters with {@link
   * StringSourced#requireConvertible} first.
   */
  public HandlerInvoker(HandlerMethod handler, Object bean, StringConverter converter) {
    this(handler, bean, new StringArguments(converter));
  }

  /**
   * Builds an invoker for a handler that takes no arguments, only context parameters if any; all
   * reflection happens here.
   *
   * @throws IllegalArgumentException if a parameter is not a context
   */
  public HandlerInvoker(HandlerMethod handler, Object bean) {
    this(handler, bean, HandlerInvoker::refuse);
  }

  private static Optional<ParameterResolver.Binding<JsonNode>> refuse(ParameterInfo parameter) {
    throw new IllegalArgumentException(
        "Parameter '%s' is not a context, but the handler takes no arguments"
            .formatted(parameter.name()));
  }

  private HandlerInvoker(HandlerMethod handler, Object bean, ParameterResolver<JsonNode> resolver) {
    this(handler, bean, resolver, HandlerGate.OPEN);
  }

  private HandlerInvoker(
      HandlerMethod handler, Object bean, ParameterResolver<JsonNode> resolver, HandlerGate gate) {
    this.handler = handler;
    this.bean = bean;
    this.resolver = resolver;
    this.gate = Objects.requireNonNull(gate, "gate");
    Map<Parameter, String> names = names(handler);
    var builder =
        MethodInvoker.builder(handler.method(), bean, Invocation.class)
            .nameResolver(parameter -> Optional.of(names.get(parameter)))
            .resolver(HandlerInvoker::context)
            .resolver(resolver.from(Invocation::arguments))
            .requireValues();
    if (gate != HandlerGate.OPEN) {
      builder.interceptor(gateInterceptor(gate));
    }
    this.invoker = builder.build();
  }

  /** Each parameter's name in the arguments object, as the schema has it. */
  private static Map<Parameter, String> names(HandlerMethod handler) {
    Parameter[] declared = handler.method().getParameters();
    return IntStream.range(0, declared.length)
        .boxed()
        .collect(Collectors.toMap(i -> declared[i], i -> handler.parameters().get(i).name()));
  }

  /** Gives a context parameter the request's context, whatever the arguments hold. */
  private static Optional<ParameterResolver.Binding<Invocation>> context(ParameterInfo parameter) {
    return HandlerKind.CONTEXT_TYPES.contains(parameter.resolvedType())
        ? Optional.of(Invocation::context)
        : Optional.empty();
  }

  /** Runs the gate around the bound call, with the caller and task run read from its context. */
  private static MethodInterceptor<Invocation> gateInterceptor(HandlerGate gate) {
    return invocation -> {
      // Binds the arguments, which is otherwise left until the call goes on past the gate.
      invocation.resolvedParameters();
      ClewRequestContext context = invocation.argument().context();
      boolean taskRun =
          context instanceof HandlerContext handlerContext && handlerContext.taskRun();
      ClewIdentity caller = context == null ? ClewIdentity.ANONYMOUS : context.identity();
      return gate.invoke(caller, taskRun, invocation::proceed);
    };
  }

  /**
   * Returns an invoker for the same handler, bean and argument binding that runs under {@code
   * gate}. {@link HandlerGate#OPEN} adds no interceptor; any other gate is called around the
   * handler once its arguments are bound.
   */
  public HandlerInvoker withGate(HandlerGate gate) {
    return new HandlerInvoker(handler, bean, resolver, gate);
  }

  /** The handler this invoker calls. */
  public HandlerMethod handler() {
    return handler;
  }

  /** The gate this invoker runs under; {@link HandlerGate#OPEN} unless one was set. */
  public HandlerGate gate() {
    return gate;
  }

  /**
   * The argument-free check: whether {@code caller} may use this handler at all. True for {@link
   * HandlerGate#OPEN}.
   */
  public boolean permits(ClewIdentity caller) {
    return gate.permits(caller);
  }

  /**
   * The argument-free check for what reveals this handler without calling it, such as the
   * completions of its arguments (see {@link HandlerGate#permitsWithoutCalling}). True for {@link
   * HandlerGate#OPEN}.
   */
  public boolean permitsWithoutCalling(ClewIdentity caller) {
    return gate.permitsWithoutCalling(caller);
  }

  /**
   * The argument-free check at the start of a call: whether {@code caller} may call this handler.
   * The same decision as {@link #permits}, which a gate may report as a refused call. True for
   * {@link HandlerGate#OPEN}.
   */
  public boolean admits(ClewIdentity caller) {
    return gate.admits(caller);
  }

  /**
   * Binds {@code arguments} (null means none) and {@code context} (passed to every context
   * parameter; the handler kind's own context type, which {@link HandlerContext} implements for
   * every kind) and invokes the handler, returning its value as-is, or null for a {@code void}
   * handler.
   *
   * @throws ParameterResolutionException if an argument is missing or cannot be read into its type
   * @throws RuntimeException whatever the handler throws; a checked exception arrives wrapped, with
   *     the original as its cause
   */
  public Object invoke(JsonNode arguments, ClewRequestContext context) {
    return invoker.invoke(new Invocation(arguments, context));
  }
}
