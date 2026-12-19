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

package org.jwcarman.clew.autoconfigure;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.List;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.StepKey;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.core.GenericTypeResolver;
import org.springframework.core.io.ClassPathResource;

/**
 * Registers, at build time, the reflection a native image needs to run the handlers {@link
 * ClewHandlerScanner} will find on a bean: the scanner discovers handlers by reflection at startup,
 * and methodical invokes them, Jackson binds their arguments and results, and victools reads their
 * types to generate the schemas (design §13, plan Decision 1).
 *
 * <p>For each handler method of the bean's user class, as {@link ClewHandlerScanner#handlerMethods}
 * finds them:
 *
 * <ul>
 *   <li>an {@code INVOKE} hint on the method;
 *   <li>binding hints ({@link BindingReflectionHintsRegistrar}) for each parameter type and the
 *       return type, resolved against the user class, so a handler inherited from {@code Base<T>}
 *       gets {@code T}'s binding. A {@link ClewContext}, a {@link StepKey} and a header-bound
 *       {@code String} are not bound from JSON, so they get none;
 *   <li>a resource hint for a {@code @ClewTool(inputSchema)} file.
 * </ul>
 *
 * <p>A bean with no handler methods contributes nothing. Types a handler names only in its body
 * (elicited, step result and error data types) are the application's to register, with
 * {@code @RegisterReflectionForBinding}.
 */
final class ClewHandlerAotProcessor implements BeanRegistrationAotProcessor {

  private final BindingReflectionHintsRegistrar bindings = new BindingReflectionHintsRegistrar();

  @Override
  public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean registeredBean) {
    Class<?> userClass = registeredBean.getBeanClass();
    List<Method> handlers = ClewHandlerScanner.handlerMethods(userClass);
    if (handlers.isEmpty()) {
      return null;
    }
    return (generationContext, code) -> {
      RuntimeHints hints = generationContext.getRuntimeHints();
      for (Method handler : handlers) {
        register(hints, handler, userClass);
      }
    };
  }

  private void register(RuntimeHints hints, Method handler, Class<?> userClass) {
    hints.reflection().registerMethod(handler, ExecutableMode.INVOKE);
    Parameter[] parameters = handler.getParameters();
    Type[] types = handler.getGenericParameterTypes();
    for (int i = 0; i < parameters.length; i++) {
      if (isBound(parameters[i])) {
        bind(hints, types[i], userClass);
      }
    }
    bind(hints, handler.getGenericReturnType(), userClass);
    ClewTool tool = handler.getAnnotation(ClewTool.class);
    if (tool != null && !tool.inputSchema().isEmpty()) {
      // The path as the scanner reads it: from the classpath root, without a leading slash.
      hints.resources().registerPattern(new ClassPathResource(tool.inputSchema()).getPath());
    }
  }

  private void bind(RuntimeHints hints, Type type, Class<?> userClass) {
    bindings.registerReflectionHints(
        hints.reflection(), GenericTypeResolver.resolveType(type, userClass));
  }

  /** Whether the parameter's value is bound from JSON, so its type needs binding hints. */
  private static boolean isBound(Parameter parameter) {
    Class<?> type = parameter.getType();
    if (type == ClewContext.class || type == StepKey.class) {
      return false;
    }
    ClewParam param = parameter.getAnnotation(ClewParam.class);
    return !(type == String.class && param != null && !param.header().isEmpty());
  }
}
