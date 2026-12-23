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
package org.jwcarman.clew.autoconfigure.events;

import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.event.EventBean;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.ResolvableType;

/**
 * Matches the application's {@link ClewEventAccess}, {@link ClewEventPredicate} and {@link
 * ClewEventSource} beans to its events, by the generic types their bean definitions declare: a
 * lambda's class, or a generic one's, does not have them.
 */
public final class EventBeanResolver {

  private final ConfigurableListableBeanFactory beanFactory;
  private final Map<Class<?>, String> events;
  private final Map<Class<?>, Found<ClewEventAccess<?, ?>>> access;
  private final Map<Class<?>, Found<ClewEventPredicate<?, ?>>> predicates;
  private final Map<Class<?>, Found<ClewEventSource<?, ?, ?>>> sources;

  private record Found<T>(EventBean<T> bean, ResolvableType declared) {}

  /**
   * One event's beans, each null if it has none.
   *
   * @param cursorType the type of the source's positions; null without a source
   */
  record Beans(
      EventBean<ClewEventAccess<?, ?>> access,
      EventBean<ClewEventPredicate<?, ?>> predicate,
      EventBean<ClewEventSource<?, ?, ?>> source,
      Type cursorType) {}

  /**
   * Gets every such bean, a parent context's included, which creates those that do not exist yet.
   *
   * @param events the names of the events by payload type
   * @throws IllegalStateException if a bean has a scoped proxy or its types cannot be resolved, a
   *     bean is for a type that is no event, or two beans of one kind are for the same event
   */
  EventBeanResolver(ConfigurableListableBeanFactory beanFactory, Map<Class<?>, String> events) {
    this.beanFactory = beanFactory;
    this.events = events;
    this.access = find(ClewEventAccess.class, bean -> (ClewEventAccess<?, ?>) bean);
    this.predicates = find(ClewEventPredicate.class, bean -> (ClewEventPredicate<?, ?>) bean);
    this.sources = find(ClewEventSource.class, bean -> (ClewEventSource<?, ?, ?>) bean);
  }

  /**
   * Returns the beans of the event with that payload type.
   *
   * @throws IllegalStateException if it has a source whose cursor type is not concrete
   */
  Beans beansOf(Class<?> payloadType) {
    Found<ClewEventSource<?, ?, ?>> source = sources.get(payloadType);
    return new Beans(
        bean(access.get(payloadType)),
        bean(predicates.get(payloadType)),
        bean(source),
        source == null ? null : concreteCursorType(source));
  }

  /**
   * Returns {@code kind} with the type arguments the bean's definition gives it. An argument that
   * the definition leaves open does not resolve.
   */
  public static ResolvableType declaredType(
      ConfigurableListableBeanFactory beanFactory, String beanName, Class<?> kind) {
    return beanFactory.getMergedBeanDefinition(beanName).getResolvableType().as(kind);
  }

  /** Returns the cursor type of a source's {@link #declaredType declared type}. */
  public static Type cursorType(ResolvableType source) {
    return javaType(source.getGeneric(2));
  }

  private static <T> EventBean<T> bean(Found<T> found) {
    return found == null ? null : found.bean();
  }

  private <T> Map<Class<?>, Found<T>> find(Class<?> kind, Function<Object, T> cast) {
    Map<Class<?>, Found<T>> byPayload = new HashMap<>();
    // Injection sees a parent context's beans, so an access bean there must count too.
    for (String name : BeanFactoryUtils.beanNamesForTypeIncludingAncestors(beanFactory, kind)) {
      if (ScopedProxyUtils.isScopedTarget(name)) {
        throw new IllegalStateException(
            "%s %s (bean '%s') has a scoped proxy; an event's bean must be a singleton"
                .formatted(
                    kind.getSimpleName(),
                    beanFactory.getType(name).getName(),
                    ScopedProxyUtils.getOriginalBeanName(name)));
      }
      T bean = cast.apply(beanFactory.getBean(name));
      Class<?> beanClass = AopProxyUtils.ultimateTargetClass(bean);
      ResolvableType declared = declaredType(beanFactory, name, kind);
      Class<?> payload = declared.resolveGeneric(0);
      Class<?> subscription = declared.resolveGeneric(1);
      if (payload == null || subscription == null) {
        throw new IllegalStateException(
            ("%s %s (bean '%s'): the types it is for cannot be resolved; declare it as a class that"
                    + " names them, or as a @Bean method with a full generic return type, such as"
                    + " %s")
                .formatted(kind.getSimpleName(), beanClass.getName(), name, example(kind)));
      }
      if (!events.containsKey(payload)) {
        throw new IllegalStateException(
            "%s %s is for %s, which %s"
                .formatted(
                    kind.getSimpleName(), beanClass.getName(), payload.getName(), whyNot(payload)));
      }
      EventBean<T> found = new EventBean<>(bean, beanClass, subscription);
      Found<T> earlier = byPayload.put(payload, new Found<>(found, declared));
      if (earlier != null) {
        throw new IllegalStateException(
            "Event '%s' has two %s beans: %s and %s; keep one"
                .formatted(
                    events.get(payload),
                    kind.getSimpleName(),
                    earlier.bean().beanClass().getName(),
                    beanClass.getName()));
      }
    }
    return byPayload;
  }

  private static String whyNot(Class<?> payload) {
    return payload.isAnnotationPresent(ClewEvent.class)
        ? "is outside the packages clew searches (@AutoConfigurationPackage(basePackages = …) on a"
            + " configuration class adds one)"
        : "has no @ClewEvent";
  }

  private static String example(Class<?> kind) {
    return kind == ClewEventSource.class
        ? "ClewEventSource<OrderShipped, OrderSubscription, Long>"
        : kind.getSimpleName() + "<OrderShipped, OrderSubscription>";
  }

  /**
   * The payload and subscription types resolve, so only the cursor type may still be open. It is
   * judged as a type argument: on its own, an open type variable resolves to its bound.
   */
  private static Type concreteCursorType(Found<ClewEventSource<?, ?, ?>> source) {
    ResolvableType declared = source.declared().getGeneric(2);
    Type cursor = declared.getType();
    ResolvableType other = ResolvableType.forClass(String.class);
    if (cursor instanceof WildcardType
        || ResolvableType.forClassWithGenerics(ClewEventSource.class, other, other, declared)
            .hasUnresolvableGenerics()) {
      throw new IllegalStateException(
          ("ClewEventSource %s: cursor type %s is not concrete; declare a class or record the"
                  + " JsonMapper can read and write")
              .formatted(source.bean().beanClass().getName(), cursor.getTypeName()));
    }
    return cursorType(source.declared());
  }

  /** The type with its variables replaced, which {@link ResolvableType#getType} leaves in. */
  private static Type javaType(ResolvableType type) {
    if (!type.hasGenerics()) {
      return type.toClass();
    }
    ResolvableType[] arguments =
        Arrays.stream(type.getGenerics())
            .map(argument -> ResolvableType.forType(javaType(argument)))
            .toArray(ResolvableType[]::new);
    return ResolvableType.forClassWithGenerics(type.toClass(), arguments).getType();
  }
}
