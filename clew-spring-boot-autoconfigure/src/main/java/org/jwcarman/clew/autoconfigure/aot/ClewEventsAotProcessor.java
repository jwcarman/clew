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
package org.jwcarman.clew.autoconfigure.aot;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import javax.lang.model.element.Modifier;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.events.ClewEventsAutoConfiguration;
import org.jwcarman.clew.autoconfigure.events.EventBeanResolver;
import org.jwcarman.clew.autoconfigure.events.EventRecordScanner;
import org.jwcarman.clew.autoconfigure.events.RecordedEvents;
import org.springframework.aot.generate.GeneratedMethod;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.ReflectionHints;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.aot.BeanFactoryInitializationCode;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.javapoet.CodeBlock;

/**
 * When events are enabled, which is decided at build time, finds the {@code @ClewEvent} types,
 * since a native image has no class files to scan: the generated code registers them as {@link
 * RecordedEvents}. It also registers the reflection they need:
 *
 * <ul>
 *   <li>binding hints for each event's payload and input, and for each source's cursor type;
 *   <li>a type hint on the class of each access, predicate and source bean and on its supertypes,
 *       whose generic signatures say which event the bean is for;
 *   <li>an {@code INVOKE} hint on each method clew calls that such a bean declares or inherits, as
 *       for a handler method, so that method security finds its annotations.
 * </ul>
 *
 * <p>A bean's class is the one its definition declares, so a {@code @Bean} method that returns an
 * annotated access bean, or any predicate or source that is not a lambda, must declare its class as
 * the return type.
 */
final class ClewEventsAotProcessor implements BeanFactoryInitializationAotProcessor {

  private static final List<Class<?>> BEAN_KINDS =
      List.of(ClewEventAccess.class, ClewEventPredicate.class, ClewEventSource.class);

  private final BindingReflectionHintsRegistrar bindings = new BindingReflectionHintsRegistrar();

  @Override
  public BeanFactoryInitializationAotContribution processAheadOfTime(
      ConfigurableListableBeanFactory beanFactory) {
    boolean enabled =
        beanFactory
            .getBean(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME, Environment.class)
            .getProperty(ClewEventsAutoConfiguration.ENABLED, Boolean.class, false);
    List<Class<?>> events = enabled ? EventRecordScanner.scan(beanFactory) : List.of();
    if (events.isEmpty()) {
      return null;
    }
    return (generationContext, code) -> {
      ReflectionHints hints = generationContext.getRuntimeHints().reflection();
      registerTypes(events, code);
      events.forEach(event -> registerEvent(hints, event));
      BEAN_KINDS.forEach(kind -> registerBeans(hints, beanFactory, kind));
    };
  }

  /** Generates the registration of the types by name, since a type may be private. */
  private static void registerTypes(List<Class<?>> events, BeanFactoryInitializationCode code) {
    CodeBlock names =
        events.stream()
            .map(event -> CodeBlock.of("$S", event.getName()))
            .collect(CodeBlock.joining(", "));
    GeneratedMethod method =
        code.getMethods()
            .add(
                "registerClewEvents",
                builder ->
                    builder
                        .addJavadoc("Registers the {@code @ClewEvent} types found at build time.")
                        .addModifiers(Modifier.PRIVATE)
                        .addParameter(
                            DefaultListableBeanFactory.class,
                            BeanFactoryInitializationCode.BEAN_FACTORY_VARIABLE)
                        .addStatement(
                            "$L.registerSingleton($S, new $T($T.of($L)))",
                            BeanFactoryInitializationCode.BEAN_FACTORY_VARIABLE,
                            RecordedEvents.BEAN_NAME,
                            RecordedEvents.class,
                            List.class,
                            names));
    code.addInitializer(method.toMethodReference());
  }

  private void registerEvent(ReflectionHints hints, Class<?> event) {
    bindings.registerReflectionHints(hints, event);
    Class<?> input = event.getAnnotation(ClewEvent.class).input();
    if (input != Void.class) {
      bindings.registerReflectionHints(hints, input);
    }
  }

  private void registerBeans(
      ReflectionHints hints, ConfigurableListableBeanFactory beanFactory, Class<?> kind) {
    for (String name : beanFactory.getBeanNamesForType(kind, true, false)) {
      Class<?> beanClass = RegisteredBean.of(beanFactory, name).getBeanClass();
      Stream.concat(Stream.of(beanClass), Supertypes.of(beanClass).stream())
          .forEach(type -> registerBeanType(hints, type, kind));
      if (kind == ClewEventSource.class) {
        bindings.registerReflectionHints(
            hints,
            EventBeanResolver.cursorType(EventBeanResolver.declaredType(beanFactory, name, kind)));
      }
    }
  }

  private static void registerBeanType(ReflectionHints hints, Class<?> type, Class<?> kind) {
    hints.registerType(type);
    for (Method method : type.getDeclaredMethods()) {
      if (Arrays.stream(kind.getMethods()).anyMatch(called -> implementsCall(method, called))) {
        hints.registerMethod(method, ExecutableMode.INVOKE);
      }
    }
  }

  private static boolean implementsCall(Method method, Method called) {
    return method.getName().equals(called.getName())
        && method.getParameterCount() == called.getParameterCount();
  }
}
