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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ContentBlock;
import org.jwcarman.clew.model.ServerCapabilities;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.util.ClassUtils;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewRuntimeHintsTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();
  private static final ClassLoader LOADER = ClewRuntimeHintsTest.class.getClassLoader();
  private static final String AOT_FACTORIES = "META-INF/spring/aot.factories";

  private static RuntimeHints hints() {
    RuntimeHints hints = new RuntimeHints();
    new ClewRuntimeHints().registerHints(hints, LOADER);
    return hints;
  }

  /**
   * Every class compiled into {@code org.jwcarman.clew.model}, listed from the class files
   * themselves, not by the scan under test.
   */
  private static List<Class<?>> modelClasses() throws IOException {
    Resource[] files =
        new PathMatchingResourcePatternResolver(LOADER)
            .getResources("classpath*:org/jwcarman/clew/model/*.class");
    List<Class<?>> classes = new ArrayList<>();
    for (Resource file : files) {
      String simple = file.getFilename().replace(".class", "");
      if (!simple.equals("package-info")) {
        classes.add(ClassUtils.resolveClassName("org.jwcarman.clew.model." + simple, LOADER));
      }
    }
    return classes;
  }

  @Nested
  class Model_types {

    @Test
    void every_model_type_has_binding_hints() throws IOException {
      RuntimeHints hints = hints();
      List<Class<?>> classes = modelClasses();

      assertThat(classes)
          .contains(CallToolResult.class, ContentBlock.class, ServerCapabilities.Tools.class);
      assertThat(classes)
          .allSatisfy(type ->
              assertThat(hints)
                  .as(type.getName())
                  .matches(
                      REFLECTION
                          .onType(type)
                          .withMemberCategories(
                              MemberCategory.ACCESS_DECLARED_FIELDS,
                              MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)));
    }

    @Test
    void the_scan_finds_exactly_the_model_classes() throws IOException {
      assertThat(ClewRuntimeHints.modelTypes(LOADER))
          .containsExactlyInAnyOrderElementsOf(modelClasses());
    }

    @Test
    void record_accessors_are_invocable() {
      assertThat(hints())
          .matches(REFLECTION.onMethodInvocation(CallToolResult.class, "content"))
          .matches(REFLECTION.onMethodInvocation(CallToolResult.class, "structuredContent"));
    }
  }

  @Nested
  class Probed_names {

    @Test
    void present_probed_names_are_registered() {
      RuntimeHints hints = hints();
      List<String> names = new ArrayList<>(Nullability.KNOWN_ANNOTATIONS);
      names.addAll(AnnotationModules.MARKERS);
      List<String> present = names.stream().filter(n -> ClassUtils.isPresent(n, LOADER)).toList();

      assertThat(present)
          .contains("jakarta.annotation.Nullable", "org.springframework.lang.Nullable");
      assertThat(present)
          .allSatisfy(name ->
              assertThat(hints).as(name).matches(REFLECTION.onType(TypeReference.of(name))));
    }

    @Test
    void absent_probed_names_are_not_registered() {
      RuntimeHints hints = hints();
      List<String> absent =
          ClewRuntimeHints.probedNames().stream()
              .filter(n -> !ClassUtils.isPresent(n, LOADER))
              .toList();

      assertThat(absent).contains("androidx.annotation.Nullable");
      assertThat(absent)
          .allSatisfy(name ->
              assertThat(hints)
                  .as(name)
                  .matches(REFLECTION.onType(TypeReference.of(name)).negate()));
    }
  }

  @Nested
  class Registration {

    @Test
    void every_registrar_is_listed_in_aot_factories() {
      assertThat(
              SpringFactoriesLoader.forResourceLocation(AOT_FACTORIES, LOADER)
                  .load(RuntimeHintsRegistrar.class)
                  .stream()
                  .map(registrar -> registrar.getClass().getName())
                  .filter(name -> name.startsWith("org.jwcarman.clew."))
                  .toList())
          .containsExactlyInAnyOrder(
              ClewRuntimeHints.class.getName(),
              "org.jwcarman.clew.autoconfigure.oauth2.ClewOAuth2RuntimeHints",
              "org.jwcarman.clew.autoconfigure.security.MethodSecurityRuntimeHints",
              "org.jwcarman.clew.autoconfigure.stdio.StdioRuntimeHints",
              "org.jwcarman.clew.autoconfigure.task.TaskStoreRuntimeHints",
              "org.jwcarman.clew.autoconfigure.task.jdbc.JdbcScriptRuntimeHints");
    }
  }

  @Nested
  class Prompt_templates {

    @Test
    void prompts_pattern_is_registered() {
      assertThat(hints())
          .matches(RuntimeHintsPredicates.resource().forResource("prompts/greeting.txt"))
          .matches(RuntimeHintsPredicates.resource().forResource("prompts/nested/deep.txt"))
          .matches(RuntimeHintsPredicates.resource().forResource("templates/other.txt").negate());
    }
  }
}
