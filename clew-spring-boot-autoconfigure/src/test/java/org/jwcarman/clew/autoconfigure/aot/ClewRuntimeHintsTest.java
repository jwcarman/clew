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

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.apps.AppPermission;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.completion.CompleteResult;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.elicitation.ElicitRequest;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.resource.ResourceTemplate;
import org.jwcarman.clew.model.server.ServerCapabilities;
import org.jwcarman.clew.model.task.TaskStatus;
import org.jwcarman.clew.model.tool.CallToolResult;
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
  private static final String MODEL_PATH = "org/jwcarman/clew/model/";

  private static RuntimeHints hints() {
    RuntimeHints hints = new RuntimeHints();
    new ClewRuntimeHints().registerHints(hints, LOADER);
    return hints;
  }

  /**
   * Every class compiled into {@code org.jwcarman.clew.model} and its subpackages, listed from the
   * class files themselves, not by the scan under test.
   */
  private static List<Class<?>> modelClasses() throws IOException {
    Resource[] files =
        new PathMatchingResourcePatternResolver(LOADER)
            .getResources("classpath*:" + MODEL_PATH + "**/*.class");
    List<Class<?>> classes = new ArrayList<>();
    for (Resource file : files) {
      String path = file.getURL().getPath();
      String name = path.substring(path.lastIndexOf(MODEL_PATH)).replace(".class", "");
      if (!name.endsWith("package-info")) {
        classes.add(ClassUtils.resolveClassName(name.replace('/', '.'), LOADER));
      }
    }
    return classes;
  }

  @Nested
  class Model_types {

    @Test
    void every_model_type_has_a_reflection_hint() throws IOException {
      RuntimeHints hints = hints();
      List<Class<?>> classes = modelClasses();

      assertThat(classes)
          .contains(
              Role.class,
              ServerCapabilities.Tools.class,
              ContentBlock.class,
              CallToolResult.class,
              GetPromptResult.class,
              ResourceTemplate.class,
              CompleteResult.class,
              ElicitRequest.class,
              TaskStatus.class)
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
    void app_view_meta_is_bindable() {
      assertThat(hints())
          .matches(REFLECTION.onType(AppViewMeta.class))
          .matches(REFLECTION.onMethodInvocation(AppViewMeta.class, "csp"))
          .matches(REFLECTION.onMethodInvocation(AppViewMeta.class, "permissionsWire"))
          .matches(REFLECTION.onType(AppViewMeta.Csp.class))
          .matches(REFLECTION.onType(AppPermission.class));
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

    /** Every class name clew probes, engine and auto-configuration alike; each is a hint. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "jakarta.annotation.Nullable",
          "org.springframework.lang.Nullable",
          "org.jspecify.annotations.Nullable",
          "jakarta.validation.Constraint",
          "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath",
          "jakarta.annotation.security.RolesAllowed",
          "org.springframework.security.config.core.GrantedAuthorityDefaults",
          "org.jwcarman.clew.stdio.StdioTransport",
          "org.jwcarman.clew.http.ClewHttpController",
          "org.jwcarman.clew.task.redis.RedisTaskStore",
          "org.jwcarman.clew.task.jdbc.JdbcTaskStore",
          "org.jwcarman.clew.event.redis.RedisEventStore",
          "org.jwcarman.clew.event.jdbc.JdbcEventStore",
          "org.jwcarman.clew.event.kafka.KafkaEventStore",
          "org.jwcarman.clew.event.nats.NatsEventStore"
        })
    void each_probe_is_listed_and_registered_when_present(String name) {
      assertThat(ClewRuntimeHints.probedNames()).contains(name);
      assertThat(ClassUtils.isPresent(name, LOADER)).as(name).isTrue();
      assertThat(hints()).as(name).matches(REFLECTION.onType(TypeReference.of(name)));
    }

    @Test
    void the_probes_are_exactly_these() {
      assertThat(ClewRuntimeHints.probedNames())
          .containsExactlyInAnyOrder(
              "org.jspecify.annotations.Nullable",
              "jakarta.annotation.Nullable",
              "javax.annotation.Nullable",
              "org.springframework.lang.Nullable",
              "org.jetbrains.annotations.Nullable",
              "org.checkerframework.checker.nullness.qual.Nullable",
              "androidx.annotation.Nullable",
              "edu.umd.cs.findbugs.annotations.Nullable",
              "jakarta.validation.constraints.NotNull",
              "jakarta.validation.Constraint",
              "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath",
              "jakarta.annotation.security.RolesAllowed",
              "org.springframework.security.config.core.GrantedAuthorityDefaults",
              "org.jwcarman.clew.stdio.StdioTransport",
              "org.jwcarman.clew.http.ClewHttpController",
              "org.jwcarman.clew.task.redis.RedisTaskStore",
              "org.jwcarman.clew.task.jdbc.JdbcTaskStore",
              "org.jwcarman.clew.event.redis.RedisEventStore",
              "org.jwcarman.clew.event.jdbc.JdbcEventStore",
              "org.jwcarman.clew.event.kafka.KafkaEventStore",
              "org.jwcarman.clew.event.nats.NatsEventStore");
    }

    @Test
    void present_probed_names_are_registered() {
      RuntimeHints hints = hints();
      List<String> names = new ArrayList<>(Nullability.KNOWN_ANNOTATIONS);
      names.addAll(AnnotationModules.MARKERS);
      List<String> present = names.stream().filter(n -> ClassUtils.isPresent(n, LOADER)).toList();

      assertThat(present)
          .contains("jakarta.annotation.Nullable", "org.springframework.lang.Nullable")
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

      assertThat(absent)
          .contains("androidx.annotation.Nullable")
          .allSatisfy(name ->
              assertThat(hints)
                  .as(name)
                  .matches(REFLECTION.onType(TypeReference.of(name)).negate()));
    }
  }

  @Nested
  class Introspected_names {

    @Test
    void every_introspected_name_has_its_declared_methods_registered() {
      assertThat(ClewRuntimeHints.introspectedNames())
          .isNotEmpty()
          .allSatisfy(name ->
              assertThat(hints())
                  .as(name)
                  .matches(
                      REFLECTION
                          .onType(TypeReference.of(name))
                          .withMemberCategory(MemberCategory.INVOKE_DECLARED_METHODS)));
    }
  }

  @Nested
  class Swagger_schema {

    @Test
    void schema_attributes_are_invocable_by_name() {
      assertThat(hints()).matches(REFLECTION.onMethodInvocation(Schema.class, "required"));
    }
  }

  @Nested
  class Registration {

    @Test
    void the_one_registrar_is_listed_in_aot_factories() {
      assertThat(
              SpringFactoriesLoader.forResourceLocation(AOT_FACTORIES, LOADER)
                  .load(RuntimeHintsRegistrar.class)
                  .stream()
                  .map(registrar -> registrar.getClass().getName())
                  .filter(name -> name.startsWith("org.jwcarman.clew.autoconfigure."))
                  .toList())
          .containsExactly(ClewRuntimeHints.class.getName());
    }
  }

  @Nested
  class Build_info {

    @Test
    void clews_build_info_is_kept_and_is_on_the_classpath() {
      assertThat(hints())
          .matches(RuntimeHintsPredicates.resource().forResource(ClewRuntimeHints.BUILD_INFO));
      assertThat(LOADER.getResource(ClewRuntimeHints.BUILD_INFO)).isNotNull();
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
