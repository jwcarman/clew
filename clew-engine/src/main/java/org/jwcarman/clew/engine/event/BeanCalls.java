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
package org.jwcarman.clew.engine.event;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.methodical.MethodInvocationException;

/**
 * Calls the application's code whose types are known only at startup: an event's access, predicate
 * and source beans, whose type arguments the catalog has checked, and the accessors of its records.
 * What that code throws arrives as it was thrown, except that a checked exception is wrapped in a
 * {@link MethodInvocationException}, as clew's handler invoker wraps one.
 */
final class BeanCalls {

  private static final Method ALLOWS_METHOD =
      method(ClewEventAccess.class, "allows", Object.class, ClewEventContext.class);

  /** {@link ClewEventPredicate#accepts}. */
  static final Method ACCEPTS_METHOD =
      method(
          ClewEventPredicate.class, "accepts", Object.class, Object.class, ClewEventContext.class);

  /** {@link ClewEventSource#head}. */
  static final Method HEAD_METHOD =
      method(ClewEventSource.class, "head", Object.class, ClewEventContext.class);

  /** {@link ClewEventSource#read}. */
  static final Method READ_METHOD =
      method(ClewEventSource.class, "read", Object.class, Object.class, ClewEventReadContext.class);

  private BeanCalls() {}

  /** Asks {@code access} whether the caller may subscribe with {@code input}. */
  static boolean allows(ClewEventAccess<?, ?> access, Object input, ClewEventContext context) {
    return (boolean) invoke(ALLOWS_METHOD, access, input, context);
  }

  /** Asks {@code predicate} whether the subscriber gets {@code payload}. */
  static boolean accepts(
      ClewEventPredicate<?, ?> predicate, Object payload, Object input, ClewEventContext context) {
    return (boolean) invoke(ACCEPTS_METHOD, predicate, payload, input, context);
  }

  /** Asks {@code source} for the end of its feed; null if it breaks its contract. */
  static Object head(ClewEventSource<?, ?, ?> source, Object input, ClewEventContext context) {
    return invoke(HEAD_METHOD, source, input, context);
  }

  /** Asks {@code source} for what follows {@code after}; null if it breaks its contract. */
  static ClewEventPage<?, ?> read(
      ClewEventSource<?, ?, ?> source, Object after, Object input, ClewEventReadContext context) {
    return (ClewEventPage<?, ?>) invoke(READ_METHOD, source, after, input, context);
  }

  /** Calls {@code method} on {@code target}. */
  static Object invoke(Method method, Object target, Object... arguments) {
    try {
      return method.invoke(target, arguments);
    } catch (InvocationTargetException e) {
      switch (e.getCause()) {
        case RuntimeException failure -> throw failure;
        case Error failure -> throw failure;
        case null, default -> throw new MethodInvocationException(method + " failed", e.getCause());
      }
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(method + " is not accessible", e);
    }
  }

  private static Method method(Class<?> type, String name, Class<?>... parameters) {
    try {
      return type.getMethod(name, parameters);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }
}
