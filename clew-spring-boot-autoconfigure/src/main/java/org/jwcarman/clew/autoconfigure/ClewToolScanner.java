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
import java.lang.reflect.Modifier;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.discover.DiscoverHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.Implementation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.ObjectMapper;

/**
 * Finds {@code @ClewTool} methods on every singleton bean once all singletons exist, registers
 * them, then registers the {@code server/discover}, {@code tools/list} and {@code tools/call}
 * handlers.
 *
 * <p>This runs in {@link SmartInitializingSingleton#afterSingletonsInstantiated()}, which is the
 * end of context refresh's singleton phase, so it completes before the embedded web server starts
 * accepting requests.
 *
 * <p>A tool's signature comes from the bean's user class, but the tool is invoked on the bean
 * itself, so advice such as {@code @Transactional} still applies. That needs a class-based (CGLIB)
 * proxy; a JDK dynamic proxy hides the tool methods, so a bean like that fails startup, as does a
 * {@code final} tool method on a proxied bean. A non-singleton bean or a {@code FactoryBean}
 * product with tool methods is skipped with a warning naming it.
 */
final class ClewToolScanner implements SmartInitializingSingleton {

  private static final Logger LOG = LoggerFactory.getLogger(ClewToolScanner.class);

  /** Where a tool name was first declared, for the duplicate message. */
  private record Origin(String beanName, Method method) {
    @Override
    public String toString() {
      return "bean '%s' (%s.%s)"
          .formatted(beanName, method.getDeclaringClass().getName(), method.getName());
    }
  }

  /** The collaborators that describe tools, run them and map their outcomes. */
  record ToolServices(
      ToolRegistry tools,
      ToolSchemaGenerator schemas,
      ToolResultMapper resultMapper,
      ExceptionTranslators translators) {}

  private final ConfigurableListableBeanFactory beanFactory;
  private final ToolRegistry tools;
  private final ToolSchemaGenerator schemas;
  private final ToolResultMapper resultMapper;
  private final ExceptionTranslators translators;
  private final MethodRegistry methods;
  private final Implementation serverInfo;
  private final ObjectMapper json;

  ClewToolScanner(
      ConfigurableListableBeanFactory beanFactory,
      ToolServices services,
      MethodRegistry methods,
      Implementation serverInfo,
      ObjectMapper json) {
    this.beanFactory = beanFactory;
    this.tools = services.tools();
    this.schemas = services.schemas();
    this.resultMapper = services.resultMapper();
    this.translators = services.translators();
    this.methods = methods;
    this.serverInfo = serverInfo;
    this.json = json;
  }

  @Override
  public void afterSingletonsInstantiated() {
    Map<String, Origin> seen = new HashMap<>();
    for (String beanName : beanFactory.getBeanDefinitionNames()) {
      scan(beanName, seen);
    }
    new ToolHandlers(tools, resultMapper, translators, new HandlerFailures(translators, json), json)
        .registerWith(methods);
    // Capabilities are computed after scanning: they depend on whether any tool exists.
    new DiscoverHandler(serverInfo, DiscoverHandler.capabilitiesFor(tools), json)
        .registerWith(methods);
    LOG.debug("Registered {} Clew tool(s)", tools.all().size());
  }

  private void scan(String beanName, Map<String, Origin> seen) {
    BeanDefinition definition = beanFactory.getMergedBeanDefinition(beanName);
    if (definition.isAbstract()) {
      return;
    }
    if (!definition.isSingleton()) {
      warnIfTools(
          beanName,
          "is %s-scoped; clew registers tools only from singleton beans"
              .formatted(scope(definition)));
      return;
    }
    if (beanFactory.isFactoryBean(beanName)) {
      // A scoped proxy is a FactoryBean too; its target bean was already warned about above.
      if (!beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName(beanName))) {
        warnIfTools(
            beanName,
            "is produced by a FactoryBean; clew registers tools only from singleton beans declared"
                + " directly");
      }
      return;
    }
    Object existing = beanFactory.getSingleton(beanName);
    Class<?> userClass =
        existing != null
            ? AopProxyUtils.ultimateTargetClass(existing)
            : userClass(beanFactory.getType(beanName, false));
    if (userClass != null) {
      warnAboutInterfaceOnlyTools(beanName, userClass);
    }
    List<Method> toolMethods = toolMethods(userClass);
    if (toolMethods.isEmpty()) {
      return;
    }
    Object bean = existing != null ? existing : beanFactory.getBean(beanName);
    if (AopUtils.isJdkDynamicProxy(bean)) {
      throw new IllegalStateException(
          ("Bean '%s' is a JDK dynamic proxy, which hides the @ClewTool methods of its target"
                  + " class %s. Use class-based proxies instead, for example"
                  + " spring.aop.proxy-target-class=true.")
              .formatted(beanName, userClass.getName()));
    }
    boolean proxied = AopUtils.isAopProxy(bean);
    for (Method method : toolMethods) {
      if (proxied && Modifier.isFinal(method.getModifiers())) {
        throw new IllegalStateException(
            ("Bean '%s' is a proxy, but its @ClewTool method %s.%s is final, so the proxy cannot"
                    + " intercept it: it would run against the proxy's own empty fields. Remove"
                    + " final from the method.")
                .formatted(beanName, userClass.getName(), method.getName()));
      }
      register(beanName, userClass, method, bean, seen);
    }
  }

  /**
   * Warns, naming the bean, when a bean clew cannot register tools from has {@code @ClewTool}
   * methods. It may be intentional, so startup goes on.
   */
  private void warnIfTools(String beanName, String reason) {
    Class<?> type = userClass(beanFactory.getType(beanName, false));
    if (type != null && !toolMethods(type).isEmpty()) {
      LOG.warn(
          "Bean '{}' ({}) has @ClewTool methods but {}, so they are not registered as tools.",
          beanName,
          type.getName(),
          reason);
    }
  }

  private static String scope(BeanDefinition definition) {
    String scope = definition.getScope();
    return scope == null || scope.isEmpty() ? BeanDefinition.SCOPE_PROTOTYPE : scope;
  }

  /** Warns about {@code @ClewTool} on an interface method whose implementation lacks it. */
  private static void warnAboutInterfaceOnlyTools(String beanName, Class<?> userClass) {
    try {
      for (Class<?> iface : ClassUtils.getAllInterfacesForClassAsSet(userClass)) {
        for (Method declared : iface.getDeclaredMethods()) {
          if (declared.isAnnotationPresent(ClewTool.class)
              && ClassUtils.getMostSpecificMethod(declared, userClass).getAnnotation(ClewTool.class)
                  == null) {
            LOG.warn(
                "Bean '{}': {}.{} is annotated with @ClewTool, but {} does not repeat it, so it is"
                    + " not a tool. Annotate the concrete method.",
                beanName,
                iface.getName(),
                declared.getName(),
                userClass.getName());
          }
        }
      }
    } catch (LinkageError | IllegalStateException e) {
      // This check runs for every bean, clew's or not, so an interface naming a class absent from
      // the classpath must never fail startup: skip the check for this bean.
      if (!isUnresolvableClass(e)) {
        throw e;
      }
      LOG.debug(
          "Skipping the interface check of {}: its interfaces cannot be resolved", beanName, e);
    }
  }

  private void register(
      String beanName, Class<?> userClass, Method method, Object bean, Map<String, Origin> seen) {
    ToolSignature signature = ToolSignature.of(method, userClass);
    Origin origin = new Origin(beanName, method);
    Origin earlier = seen.putIfAbsent(signature.name(), origin);
    if (earlier != null) {
      throw new IllegalStateException(
          "Duplicate tool name '%s': declared by %s and by %s"
              .formatted(signature.name(), earlier, origin));
    }
    tools.register(RegisteredTool.of(signature, schemas, bean, json));
  }

  private static Class<?> userClass(Class<?> type) {
    return type == null ? null : ClassUtils.getUserClass(type);
  }

  private static List<Method> toolMethods(Class<?> type) {
    if (type == null) {
      return List.of();
    }
    try {
      return MethodIntrospector.selectMethods(
              type,
              (MethodIntrospector.MetadataLookup<ClewTool>)
                  method -> method.getAnnotation(ClewTool.class))
          .keySet()
          .stream()
          .sorted(Comparator.comparing(Method::toGenericString))
          .toList();
    } catch (LinkageError | IllegalStateException e) {
      // A bean class whose method signatures name classes absent from the classpath cannot hold
      // tools we could describe; skip it as Spring's own method scanners do.
      if (!isUnresolvableClass(e)) {
        throw e;
      }
      LOG.debug("Skipping {}: its methods cannot be resolved", type.getName(), e);
      return List.of();
    }
  }

  /**
   * Returns whether {@code failure} is a class that cannot be linked, either directly or as the
   * cause that Spring's reflection helpers wrap in an {@link IllegalStateException}.
   */
  private static boolean isUnresolvableClass(Throwable failure) {
    return failure instanceof LinkageError || failure.getCause() instanceof LinkageError;
  }
}
