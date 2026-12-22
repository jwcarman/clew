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
package org.jwcarman.clew.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ApiPackagesTest {

  @Nested
  class Layout {

    @Test
    void the_root_package_holds_only_shared_types() throws IOException, URISyntaxException {
      assertThat(topLevelTypesBeside(ClewParam.class))
          .containsExactlyInAnyOrder(
              ClewBeta.class,
              ClewParam.class,
              ClewIcon.class,
              ClewIcons.class,
              Theme.class,
              ClewClaims.class,
              ClewIdentity.class,
              ClewRequestContext.class,
              ClewInteractiveContext.class,
              Progress.class,
              StepKey.class);
    }

    /** The compiled main classes in the type's package; the tests compile to another directory. */
    private static List<Class<?>> topLevelTypesBeside(Class<?> type)
        throws IOException, URISyntaxException {
      Path directory = Path.of(type.getResource(type.getSimpleName() + ".class").toURI());
      try (var files = Files.list(directory.getParent())) {
        return files
            .map(file -> file.getFileName().toString())
            .filter(name -> name.endsWith(".class"))
            .map(name -> name.substring(0, name.length() - ".class".length()))
            .filter(name -> !name.contains("$") && !name.equals("package-info"))
            .<Class<?>>map(name -> load(type.getPackageName() + "." + name))
            .toList();
      }
    }

    private static Class<?> load(String name) {
      try {
        return Class.forName(name);
      } catch (ClassNotFoundException e) {
        throw new IllegalStateException(name + " is on disk but not on the classpath", e);
      }
    }
  }

  @Nested
  class Documentation {

    private static final Path SOURCES = Path.of("src/main/java");

    /** Read from the sources: an unannotated {@code package-info} compiles to no class file. */
    @Test
    void every_package_has_package_info_with_the_semver_statement() throws IOException {
      assertThat(packageDirectories())
          .isNotEmpty()
          .allSatisfy(directory ->
              assertThat(directory.resolve("package-info.java"))
                  .content()
                  .contains("<strong>Public API.</strong>")
                  .contains("semver"));
    }

    private static List<Path> packageDirectories() throws IOException {
      try (var files = Files.walk(SOURCES)) {
        return files
            .filter(file -> file.getFileName().toString().endsWith(".java"))
            .map(Path::getParent)
            .distinct()
            .toList();
      }
    }
  }
}
