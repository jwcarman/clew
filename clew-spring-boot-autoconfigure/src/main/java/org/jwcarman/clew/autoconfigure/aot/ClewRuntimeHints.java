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
 *   <li>a type hint for each class name the engine probes with {@code Class.forName}, when it is
 *       present: the known {@code @Nullable} annotations and the annotation-module markers. A
 *       missing one would fail silently (Decision 8). Autoconfigure's own probes are registered by
 *       a registrar in each probing package;
 *   <li>the public methods of Swagger's {@code @Schema}, whose deprecated {@code required} the
 *       engine reads by name to refuse it;
 *   <li>the conventional prompt-template location {@code prompts/**} (Decision 7).
 * </ul>
 */
public final class ClewRuntimeHints implements RuntimeHintsRegistrar {

  /** Where prompt templates conventionally live, as Thymeleaf's live under {@code templates/}. */
  static final String PROMPTS = "prompts/**";

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    BindingReflectionHintsRegistrar bindings = new BindingReflectionHintsRegistrar();
    for (Class<?> type : modelTypes(classLoader)) {
      bindings.registerReflectionHints(hints.reflection(), type);
    }
    for (String name : probedNames()) {
      hints.reflection().registerTypeIfPresent(classLoader, name);
    }
    // The engine reads Schema's deprecated required attribute by name, to refuse it.
    hints.reflection().registerType(Schema.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    hints.resources().registerPattern(PROMPTS);
  }

  /**
   * The class names the engine loads with {@code Class.forName} to see whether a library is
   * present. Autoconfigure's own probes are registered beside them, by each package's registrar.
   */
  static List<String> probedNames() {
    List<String> names = new ArrayList<>(Nullability.KNOWN_ANNOTATIONS);
    names.addAll(AnnotationModules.MARKERS);
    return names;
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
