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
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.autoconfigure.apps.ConventionViews;
import org.jwcarman.clew.engine.apps.AppLink;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerNames;
import org.springframework.aot.generate.GenerationContext;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.aot.BeanRegistrationCode;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragments;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragmentsDecorator;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.core.GenericTypeResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.javapoet.CodeBlock;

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
 *       gets {@code T}'s binding. A handler's context ({@link ClewToolContext}, {@link
 *       ClewPromptContext}, {@link ClewResourceContext} or {@link ClewCompletionContext}) is not
 *       bound from JSON, so it gets none;
 *   <li>a resource hint for a {@code @ClewTool(inputSchema)} or {@code @ClewTool(outputSchema)}
 *       file;
 *   <li>a resource hint for the exact file {@code ui/<path>.html} of each tool linked to a view
 *       with {@code @ClewApp}, never a pattern over {@code ui/};
 *   <li>a type hint on each superclass and interface that declares a method the handler overrides
 *       or implements. Method security finds an annotation there through that type's declared
 *       methods, which a native image lists only for a registered type; without the hint the
 *       annotation is not found, and the handler admits every caller. Spring registers a bean's
 *       interfaces for the same reason, but not its superclasses.
 * </ul>
 *
 * <p>It also marks the bean's generated definition with {@link ClewHandlerScanner#HAS_HANDLERS}, so
 * the scanner, running from the generated code, introspects only the marked beans: in a native
 * image the other beans' methods are not registered for reflection.
 *
 * <p>A class-level {@code @ClewApp} on a bean with no {@code @ClewTool} method fails the build with
 * the scanner's message, since a native run may never scan that bean. A bean with no handler
 * methods otherwise contributes nothing. Types a handler names only in its body (elicited, step
 * result and error data types) are the application's to register, with
 * {@code @RegisterReflectionForBinding}.
 */
final class ClewHandlerAotProcessor implements BeanRegistrationAotProcessor {

  /** How a startup error names a tool method, as {@code ToolSignature} does. */
  private static final String TOOL_LABEL = "Tool method";

  private final BindingReflectionHintsRegistrar bindings = new BindingReflectionHintsRegistrar();

  @Override
  public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean registeredBean) {
    Class<?> userClass = registeredBean.getBeanClass();
    List<Method> handlers = ClewHandlerScanner.handlerMethods(userClass);
    // The scanner fails startup for this; in a native image it may never see the bean.
    if (userClass.isAnnotationPresent(ClewApp.class)
        && handlers.stream().noneMatch(m -> m.isAnnotationPresent(ClewTool.class))) {
      throw new IllegalStateException(
          ClewHandlerScanner.classAppWithoutToolMessage(registeredBean.getBeanName(), userClass));
    }
    if (handlers.isEmpty()) {
      return null;
    }
    return new BeanRegistrationAotContribution() {
      @Override
      public BeanRegistrationCodeFragments customizeBeanRegistrationCodeFragments(
          GenerationContext generationContext, BeanRegistrationCodeFragments codeFragments) {
        return new MarkedAsHandlers(codeFragments);
      }

      @Override
      public void applyTo(GenerationContext generationContext, BeanRegistrationCode code) {
        RuntimeHints hints = generationContext.getRuntimeHints();
        for (Method handler : handlers) {
          register(hints, handler, userClass);
        }
      }
    };
  }

  /** Writes {@link ClewHandlerScanner#HAS_HANDLERS} into the bean's generated definition. */
  static final class MarkedAsHandlers extends BeanRegistrationCodeFragmentsDecorator {

    MarkedAsHandlers(BeanRegistrationCodeFragments delegate) {
      super(delegate);
    }

    @Override
    public CodeBlock generateSetBeanDefinitionPropertiesCode(
        GenerationContext generationContext,
        BeanRegistrationCode beanRegistrationCode,
        RootBeanDefinition beanDefinition,
        Predicate<String> attributeFilter) {
      RootBeanDefinition marked = new RootBeanDefinition(beanDefinition);
      marked.setAttribute(ClewHandlerScanner.HAS_HANDLERS, Boolean.TRUE);
      return super.generateSetBeanDefinitionPropertiesCode(
          generationContext,
          beanRegistrationCode,
          marked,
          attributeFilter.or(ClewHandlerScanner.HAS_HANDLERS::equals));
    }
  }

  private static boolean isContext(Class<?> type) {
    return Arrays.stream(HandlerKind.values()).anyMatch(kind -> kind.contextType() == type);
  }

  private void register(RuntimeHints hints, Method handler, Class<?> userClass) {
    hints.reflection().registerMethod(handler, ExecutableMode.INVOKE);
    registerDeclaringSupertypes(hints, handler, userClass);
    Class<?>[] raw = handler.getParameterTypes();
    Type[] types = handler.getGenericParameterTypes();
    for (int i = 0; i < types.length; i++) {
      // The request's context is supplied by clew, not bound from JSON.
      if (!isContext(raw[i])) {
        bind(hints, types[i], userClass);
      }
    }
    bind(hints, handler.getGenericReturnType(), userClass);
    ClewTool tool = handler.getAnnotation(ClewTool.class);
    if (tool != null) {
      for (String schema : List.of(tool.inputSchema(), tool.outputSchema())) {
        if (!schema.isEmpty()) {
          // The path as the scanner reads it: from the classpath root, without a leading slash.
          hints.resources().registerPattern(new ClassPathResource(schema).getPath());
        }
      }
      registerView(hints, handler, userClass, tool);
    }
  }

  /**
   * Registers the file a linked tool's view is read from, {@code ui/<path>.html}, as {@code
   * ConventionViews} reads it. The name and the link are derived as at run time, so the build
   * registers exactly the file the run looks for, and a link that would fail startup fails the
   * build.
   */
  private static void registerView(
      RuntimeHints hints, Method handler, Class<?> userClass, ClewTool tool) {
    String name = HandlerNames.nameOrDefault(tool.name(), handler);
    String subject = HandlerMethod.describe(TOOL_LABEL, handler, userClass);
    AppLink.of(handler, userClass, name, subject)
        .ifPresent(link -> hints.resources().registerPattern(ConventionViews.file(link.uri())));
  }

  /**
   * Registers each supertype of {@code userClass} that declares a method of the handler's name and
   * arity, which is where method security looks for an annotation the handler inherits. Matching on
   * arity, not parameter types, also covers a generic supertype's erased signature.
   */
  private static void registerDeclaringSupertypes(
      RuntimeHints hints, Method handler, Class<?> userClass) {
    for (Class<?> type : supertypes(userClass)) {
      if (declares(type, handler)) {
        hints.reflection().registerType(type);
      }
    }
  }

  /**
   * Every superclass of {@code userClass} but {@code Object}, and every interface it implements,
   * directly or through another interface: the types method security's annotation search reads.
   * Spring's {@code ClassUtils.getAllInterfacesForClassAsSet} stops at the interfaces a class
   * names, so an interface's own super-interfaces are followed here.
   */
  private static Set<Class<?>> supertypes(Class<?> userClass) {
    Set<Class<?>> supertypes = new LinkedHashSet<>();
    Deque<Class<?>> pending = new ArrayDeque<>();
    pending.add(userClass);
    while (!pending.isEmpty()) {
      Class<?> type = pending.poll();
      Class<?> superclass = type.getSuperclass();
      if (superclass != null && superclass != Object.class) {
        supertypes.add(superclass);
        pending.add(superclass);
      }
      // An interface reached twice is walked twice; the set keeps it once.
      Collections.addAll(supertypes, type.getInterfaces());
      Collections.addAll(pending, type.getInterfaces());
    }
    return supertypes;
  }

  private static boolean declares(Class<?> type, Method handler) {
    for (Method method : type.getDeclaredMethods()) {
      if (method.getName().equals(handler.getName())
          && method.getParameterCount() == handler.getParameterCount()) {
        return true;
      }
    }
    return false;
  }

  private void bind(RuntimeHints hints, Type type, Class<?> userClass) {
    bindings.registerReflectionHints(
        hints.reflection(), GenericTypeResolver.resolveType(type, userClass));
  }
}
