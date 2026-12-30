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

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.model.Role;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.util.ClassUtils;

/**
 * The native-image hints for clew's own types in its Spring-free modules (plan Decision 5):
 *
 * <ul>
 *   <li>binding hints for every type in {@code org.jwcarman.clew.model} and its spec-area
 *       subpackages, found by scanning them, so a new model type needs no list kept in step;
 *   <li>a type hint for each class name clew probes to see whether a library is present, when it is
 *       present at build time: the engine's known {@code @Nullable} annotations and
 *       annotation-module markers, and the auto-configuration's own probes. In a native image, a
 *       probe for an unregistered class would say it is absent, and the code would silently take
 *       the other branch (Decision 8);
 *   <li>the public methods of Swagger's {@code @Schema}, whose deprecated {@code required} the
 *       engine reads by name to refuse it;
 *   <li>the conventional prompt-template location {@code prompts/**} (Decision 7);
 *   <li>clew's own build-info, which the startup banner reads its version from.
 * </ul>
 */
final class ClewRuntimeHints implements RuntimeHintsRegistrar {

  /** Where prompt templates conventionally live, as Thymeleaf's live under {@code templates/}. */
  static final String PROMPTS = "prompts/**";

  /** clew's build-info, beside {@code ClewStartupBanner} in its jar. */
  static final String BUILD_INFO = "org/jwcarman/clew/autoconfigure/build-info.properties";

  /** The class names the auto-configuration probes, by the package that probes them. */
  private static final List<String> AUTOCONFIGURE_PROBES =
      List.of(
          // ValidatedArguments: without it, a native image finds no constraint on any argument
          "jakarta.validation.Constraint",
          // security: ClewOAuth2AutoConfiguration
          "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath",
          // security: MethodSecurityHandlerAccess
          "jakarta.annotation.security.RolesAllowed",
          "org.springframework.security.config.core.GrantedAuthorityDefaults",
          // stdio: StdioOutputGuard
          "org.jwcarman.clew.stdio.StdioTransport",
          "org.jwcarman.clew.http.ClewHttpController",
          // task: ClewTaskStores
          "org.jwcarman.clew.task.redis.RedisTaskStore",
          "org.jwcarman.clew.task.jdbc.JdbcTaskStore",
          // events: ClewEventStores
          "org.jwcarman.clew.event.redis.RedisEventStore",
          "org.jwcarman.clew.event.jdbc.JdbcEventStore",
          "org.jwcarman.clew.event.kafka.KafkaEventStore",
          "org.jwcarman.clew.event.nats.NatsEventStore");

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    BindingReflectionHintsRegistrar bindings = new BindingReflectionHintsRegistrar();
    for (Class<?> type : modelTypes(classLoader)) {
      bindings.registerReflectionHints(hints.reflection(), type);
    }
    for (String name : probedNames()) {
      hints.reflection().registerTypeIfPresent(classLoader, name);
    }
    for (String name : introspectedNames()) {
      hints
          .reflection()
          .registerType(TypeReference.of(name), MemberCategory.INVOKE_DECLARED_METHODS);
    }
    // The engine reads Schema's deprecated required attribute by name, to refuse it.
    hints.reflection().registerType(Schema.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    hints.resources().registerPattern(PROMPTS);
    hints.resources().registerPattern(BUILD_INFO);
  }

  /**
   * The class names clew loads to see whether a library is present: the engine's, and the
   * auto-configuration's. The auto-configuration's are written out here, since the classes that
   * probe them keep their constants to their own packages; a test in each probing package checks
   * that its constants are listed.
   */
  static List<String> probedNames() {
    List<String> names = new ArrayList<>(Nullability.KNOWN_ANNOTATIONS);
    names.addAll(AnnotationModules.MARKERS);
    names.addAll(AUTOCONFIGURE_PROBES);
    return names;
  }

  /**
   * The class names clew reads the declared methods of, which a bare type hint does not allow: the
   * method-security probes, which {@code AdvisorCoverage} finds by name and asks each advisor's
   * pointcut about. They take {@code INVOKE_DECLARED_METHODS}, as Spring deprecates {@code
   * INTROSPECT_DECLARED_METHODS} for removal; the probes are never called. Written out here, since
   * the class is package-private to {@code security}; a test there checks that its name is listed.
   */
  static List<String> introspectedNames() {
    return List.of("org.jwcarman.clew.autoconfigure.security.MethodSecurityProbes");
  }

  /**
   * Every top-level and static nested type of the model package and its subpackages, interfaces
   * included. The scan is recursive, so it starts at the model's root package.
   */
  static List<Class<?>> modelTypes(ClassLoader classLoader) {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false) {
          @Override
          protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
            return definition.getMetadata().isIndependent();
          }
        };
    scanner.setResourceLoader(new DefaultResourceLoader(classLoader));
    scanner.addIncludeFilter((reader, factory) -> true);
    return scanner.findCandidateComponents(Role.class.getPackageName()).stream()
        .map(BeanDefinition::getBeanClassName)
        .filter(name -> !name.endsWith(".package-info"))
        .<Class<?>>map(name -> ClassUtils.resolveClassName(name, classLoader))
        .toList();
  }
}
