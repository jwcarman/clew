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
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.aot.generate.NameGenerator;
import org.springframework.aot.hint.ResourcePatternHint;
import org.springframework.aot.hint.ResourcePatternHints;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.ResourceHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.javapoet.ClassName;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewSkillsAotProcessorTest {

  private static final ResourceHintsPredicates RESOURCE = RuntimeHintsPredicates.resource();

  private static final String SKILL =
      """
      ---
      name: decoy
      description: A decoy skill.
      ---
      Body.
      """;

  @TempDir Path dir;

  private static BeanFactoryInitializationAotContribution contribution(
      ClassLoader loader, Map<String, Object> properties) {
    StandardEnvironment environment = new StandardEnvironment();
    environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
    DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
    beanFactory.setBeanClassLoader(loader);
    beanFactory.registerSingleton(
        ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME, environment);
    return new ClewSkillsAotProcessor().processAheadOfTime(beanFactory);
  }

  private static RuntimeHints hintsOf(BeanFactoryInitializationAotContribution contribution) {
    DefaultGenerationContext generationContext =
        new DefaultGenerationContext(
            new NameGenerator(ClassName.get(ClewSkillsAotProcessorTest.class)),
            new InMemoryGeneratedFiles());
    contribution.applyTo(generationContext, null);
    return generationContext.getRuntimeHints();
  }

  private static ClassLoader testLoader() {
    return ClewSkillsAotProcessorTest.class.getClassLoader();
  }

  @Nested
  class Classpath_locations {

    @Test
    void registers_each_skill_file_exactly() {
      RuntimeHints hints =
          hintsOf(
              contribution(
                  testLoader(),
                  Map.of("clew.skills.locations", "classpath:skill-fixtures/nested/")));

      assertThat(hints)
          .matches(RESOURCE.forResource("skill-fixtures/nested/labyrinth-guide/SKILL.md"))
          .matches(RESOURCE.forResource("skill-fixtures/nested/labyrinth-guide/reference/map.md"))
          .matches(
              RESOURCE.forResource(
                  "skill-fixtures/nested/labyrinth-guide/expedition-planning/SKILL.md"))
          .doesNotMatch(RESOURCE.forResource("skill-fixtures/nested/other.md"))
          .doesNotMatch(RESOURCE.forResource("skill-fixtures/nested/labyrinth-guide/other.md"));
      assertThat(hints.resources().resourcePatternHints())
          .flatExtracting(ResourcePatternHints::getIncludes)
          .extracting(ResourcePatternHint::getPattern)
          // Spring adds each file's parent folders as entries of their own, never their contents.
          .noneMatch(pattern -> pattern.contains("*"))
          .contains(
              "skill-fixtures/nested/labyrinth-guide/SKILL.md",
              "skill-fixtures/nested/labyrinth-guide/expedition-planning/SKILL.md",
              "skill-fixtures/nested/labyrinth-guide/reference/map.md");
    }

    @Test
    void every_classpath_location_is_hinted() {
      RuntimeHints hints =
          hintsOf(
              contribution(
                  testLoader(),
                  Map.of(
                      "clew.skills.locations",
                      "classpath*:/skill-fixtures/weather,classpath:skill-fixtures/namespaced")));

      assertThat(hints)
          .matches(RESOURCE.forResource("skill-fixtures/weather/weather/SKILL.md"))
          .matches(RESOURCE.forResource("skill-fixtures/weather/weather/reference/units.md"))
          .matches(RESOURCE.forResource("skill-fixtures/namespaced/acme/billing/refunds/SKILL.md"));
    }

    @Test
    void a_jar_under_the_default_location_gets_no_hints() throws IOException {
      Path jar = dir.resolve("decoy.jar");
      try (OutputStream out = Files.newOutputStream(jar);
          JarOutputStream entries = new JarOutputStream(out)) {
        for (String name : List.of("skills/", "skills/decoy/", "skills/decoy/SKILL.md")) {
          entries.putNextEntry(new JarEntry(name));
          if (!name.endsWith("/")) {
            entries.write(SKILL.getBytes(StandardCharsets.UTF_8));
          }
          entries.closeEntry();
        }
      }

      try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
        assertThat(contribution(loader, Map.of())).isNull();
      }
    }
  }

  @Nested
  class Other_locations {

    @Test
    void file_locations_get_no_hints() throws IOException {
      Path skill = Files.createDirectories(dir.resolve("skills/decoy"));
      Files.writeString(skill.resolve("SKILL.md"), SKILL);

      assertThat(
              contribution(
                  testLoader(),
                  Map.of("clew.skills.locations", dir.resolve("skills").toUri().toString())))
          .isNull();
    }

    @Test
    void no_skills_contributes_nothing() throws IOException {
      try (URLClassLoader loader = new URLClassLoader(new URL[0], null)) {
        assertThat(contribution(loader, Map.of())).isNull();
      }
    }
  }
}
