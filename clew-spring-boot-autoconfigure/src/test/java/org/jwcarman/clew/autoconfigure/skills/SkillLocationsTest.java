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

package org.jwcarman.clew.autoconfigure.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.autoconfigure.skills.FoundSkill.Entry;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillLocationsTest {

  private static final String SKILL =
      "---\nname: weather\ndescription: Reports the weather.\n---\n\n# Weather\n";

  private final PathMatchingResourcePatternResolver resolver =
      new PathMatchingResourcePatternResolver();

  private final SkillLocations locations = new SkillLocations(resolver, List.of());

  private final Logger logger = (Logger) LoggerFactory.getLogger(SkillLocations.class);

  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @TempDir Path dir;

  @BeforeEach
  void capture_logs() {
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void release_logs() {
    logger.detachAppender(logs);
    logs.stop();
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private static List<String> paths(List<FoundSkill> skills) {
    return skills.stream().map(FoundSkill::path).toList();
  }

  private static List<String> entryPaths(FoundSkill skill) {
    return skill.files().stream().map(Entry::path).toList();
  }

  private static void write(Path file, String content) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, content);
  }

  private String location(Path folder) {
    return "file:" + folder + "/";
  }

  private String rootUrl(Path folder) throws IOException {
    return resolver.getResource(location(folder)).getURL().toString();
  }

  @Nested
  class Normalising {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
      "classpath*:skills, classpath*:skills/",
      "classpath*:/skills/, classpath*:skills/",
      "classpath:/skills, classpath:skills/",
      "file:/opt/skills, file:/opt/skills/",
      "classpath*:skills/, classpath*:skills/"
    })
    void adds_the_trailing_slash_and_drops_a_leading_one(String location, String normalised) {
      assertThat(SkillLocations.normalise(location)).isEqualTo(normalised);
    }

    @ParameterizedTest
    @ValueSource(strings = {"classpath:skills/", "classpath*:skills/"})
    void the_default_is_skills_under_either_classpath_prefix(String location) {
      assertThat(SkillLocations.isDefault(location)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"classpath*:labyrinth-skills/", "file:/skills/", "classpath*:a/skills/"})
    void any_other_location_is_not_the_default(String location) {
      assertThat(SkillLocations.isDefault(location)).isFalse();
    }
  }

  @Nested
  class Application_roots {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
      "file:/app/target/classes/skills/, true",
      "file:/opt/skills/, true",
      "jar:nested:/app.jar/!BOOT-INF/classes/!/skills/, true",
      "jar:file:/app.jar!/BOOT-INF/classes!/skills/, true",
      "jar:nested:/app.war/!WEB-INF/classes/!/skills/, true",
      "jar:file:/app.war!/WEB-INF/classes!/skills/, true",
      "resource:/skills/, true",
      "jar:nested:/app.jar/!BOOT-INF/lib/acme.jar!/skills/, false",
      "jar:nested:/app.war/!WEB-INF/lib/acme.jar!/skills/, false",
      "jar:file:/m2/acme.jar!/skills/, false"
    })
    void are_directories_the_boot_jar_and_war_classes_and_native_resources(
        String rootUrl, boolean application) {
      assertThat(locations.isApplicationRoot(rootUrl)).isEqualTo(application);
    }

    @Test
    void the_application_classes_are_the_spring_boot_configuration_beans() {
      try (var context = new AnnotationConfigApplicationContext(Application.class, Other.class)) {
        assertThat(SkillLocations.applicationClasses(context.getBeanFactory()))
            .containsExactly(Application.class);
      }
    }
  }

  @Nested
  class Classpath_folders {

    @Test
    void finds_nested_skills_and_their_files() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/nested/"));

      assertThat(paths(skills))
          .containsExactly("labyrinth-guide", "labyrinth-guide/expedition-planning");
      assertThat(entryPaths(skills.getFirst()))
          .containsExactly("SKILL.md", "expedition-planning/SKILL.md", "reference/map.md");
      assertThat(entryPaths(skills.getLast())).containsExactly("SKILL.md");
      assertThat(skills.getFirst().files())
          .extracting(Entry::classpathPath)
          .allSatisfy(path -> assertThat(path).startsWith("skill-fixtures/nested/"))
          .contains("skill-fixtures/nested/labyrinth-guide/expedition-planning/SKILL.md");
      assertThat(skills.getLast().origin()).endsWith("/expedition-planning/");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_namespaced_skill_path_keeps_its_folders() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/namespaced/"));

      assertThat(paths(skills)).containsExactly("acme/billing/refunds");
      assertThat(skills.getFirst().files())
          .extracting(Entry::classpathPath)
          .containsExactly("skill-fixtures/namespaced/acme/billing/refunds/SKILL.md");
    }

    @Test
    void a_location_without_a_trailing_slash_is_walked() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/nested"));

      assertThat(paths(skills))
          .containsExactly("labyrinth-guide", "labyrinth-guide/expedition-planning");
    }

    @Test
    void a_classpath_location_also_reads_the_file_through_spring() throws IOException {
      var skills = locations.find(List.of("classpath:/skill-fixtures/namespaced"));

      var resource = skills.getFirst().files().getFirst().resource();
      assertThat(resource.getContentAsString(StandardCharsets.UTF_8)).contains("name: refunds");
    }

    @Test
    void every_location_is_found_in_order() {
      var skills =
          locations.find(
              List.of(
                  "classpath*:skill-fixtures/namespaced/", "classpath*:skill-fixtures/nested/"));

      assertThat(paths(skills))
          .containsExactly(
              "acme/billing/refunds", "labyrinth-guide", "labyrinth-guide/expedition-planning");
    }
  }

  @Nested
  class File_folders {

    @Test
    void file_locations_work_and_skip_dot_entries() throws IOException {
      write(dir.resolve(".DS_Store"), "x");
      write(dir.resolve(".git/x"), "x");
      write(dir.resolve("weather/SKILL.md"), SKILL);
      write(dir.resolve("weather/.hidden"), "x");

      var skills = locations.find(List.of(location(dir)));

      assertThat(paths(skills)).containsExactly("weather");
      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md");
      assertThat(skills.getFirst().files().getFirst().classpathPath()).isNull();
      assertThat(skills.getFirst().origin()).isEqualTo(rootUrl(dir) + "weather/");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void paths_never_hold_a_platform_separator_or_an_encoded_character() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      write(dir.resolve("weather/reference/deep/a+b(1).md"), "x");
      write(dir.resolve("weather/reference/with space.md"), "x");

      var skills = locations.find(List.of(location(dir)));

      assertThat(entryPaths(skills.getFirst()))
          .containsExactly("SKILL.md", "reference/deep/a+b(1).md", "reference/with space.md");
    }

    @Test
    void a_configmap_layout_is_read_once() throws IOException {
      write(dir.resolve("..2026_12_21/weather/SKILL.md"), SKILL);
      Files.createSymbolicLink(dir.resolve("..data"), Path.of("..2026_12_21"));
      Files.createSymbolicLink(dir.resolve("weather"), Path.of("..data/weather"));

      var skills = locations.find(List.of(location(dir)));

      assertThat(paths(skills)).containsExactly("weather");
      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md");
    }

    @Test
    void a_symlink_loop_fails() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      Path loop = dir.resolve("weather/loop");
      Files.createSymbolicLink(loop, dir.resolve("weather"));
      var location = location(dir);
      var list = List.of(location);

      assertThatThrownBy(() -> locations.find(list))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.skills.locations: '"
                  + location
                  + "' has a symbolic link loop at "
                  + loop
                  + "; remove the link");
    }

    @Test
    void a_dangling_symlink_fails() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      Path link = dir.resolve("weather/forecast.md");
      Files.createSymbolicLink(link, dir.resolve("absent.md"));
      var location = location(dir);
      var list = List.of(location);

      assertThatThrownBy(() -> locations.find(list))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.skills.locations: '"
                  + location
                  + "' has a symbolic link at "
                  + link
                  + " whose target does not exist; fix the link or remove it");
    }

    @Test
    void a_dot_named_dangling_symlink_is_skipped() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      Files.createSymbolicLink(dir.resolve("weather/.gone"), dir.resolve("absent.md"));

      var skills = locations.find(List.of(location(dir)));

      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md");
    }

    @Test
    void a_dot_named_link_loop_is_skipped_with_the_rest_of_the_dot_entries() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      Files.createSymbolicLink(dir.resolve("weather/.loop"), dir.resolve("weather"));

      var skills = locations.find(List.of(location(dir)));

      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md");
    }

    @Test
    void a_folder_that_cannot_be_read_fails_as_an_io_error_not_a_loop() throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      Path locked = dir.resolve("weather/locked");
      Files.createDirectories(locked);
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
      try {
        assumeFalse(Files.isReadable(locked), "the file system does not enforce permissions");
        var list = List.of(location(dir));

        assertThatThrownBy(() -> locations.find(list))
            .isExactlyInstanceOf(UncheckedIOException.class)
            .hasCauseInstanceOf(AccessDeniedException.class);
      } finally {
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
      }
    }

    @Test
    void a_skill_at_the_root_of_a_location_has_an_empty_path() throws IOException {
      write(dir.resolve("SKILL.md"), SKILL);

      var skills = locations.find(List.of(location(dir)));

      assertThat(paths(skills)).containsExactly("");
      assertThat(skills.getFirst().origin()).isEqualTo(rootUrl(dir));
    }
  }

  @Nested
  class Case {

    @ParameterizedTest
    @ValueSource(strings = {"skill.md", "Skill.md", "SKILL.MD"})
    void a_folder_holding_skill_md_in_another_case_is_not_a_skill(String name) throws IOException {
      write(dir.resolve("weather/" + name), SKILL);

      var skills = locations.find(List.of(location(dir)));

      assertThat(skills).isEmpty();
      assertThat(warnings())
          .contains(
              rootUrl(dir)
                  + "weather/ holds "
                  + name
                  + ", not SKILL.md; rename it to serve the skill");
      assertThat(warnings()).noneMatch(warning -> warning.contains("belongs to no skill"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"templates/skill.md", "reference/Skill.MD"})
    void skill_md_in_another_case_inside_a_skill_is_an_ordinary_file(String path)
        throws IOException {
      write(dir.resolve("weather/SKILL.md"), SKILL);
      write(dir.resolve("weather/" + path), SKILL);

      var skills = locations.find(List.of(location(dir)));

      assertThat(paths(skills)).containsExactly("weather");
      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md", path);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_classpath_folder_holding_skill_md_in_another_case_is_not_a_skill() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/wrong-case/"));

      assertThat(skills).isEmpty();
      assertThat(warnings())
          .anySatisfy(warning ->
              assertThat(warning)
                  .endsWith(
                      "skill-fixtures/wrong-case/weather/ holds skill.md, not SKILL.md;"
                          + " rename it to serve the skill"));
    }
  }

  @Nested
  class Jars {

    private Path jar;

    @BeforeEach
    void write_the_jar() throws IOException {
      jar = dir.resolve("decoy.jar");
      try (OutputStream out = Files.newOutputStream(jar);
          JarOutputStream entries = new JarOutputStream(out)) {
        for (String name :
            List.of(
                "skills/",
                "skills/decoy/",
                "skills/decoy/SKILL.md",
                "decoy-skills/",
                "decoy-skills/decoy/",
                "decoy-skills/decoy/SKILL.md",
                "decoy-skills/decoy/reference/",
                "decoy-skills/decoy/reference/a+b(1).md",
                "decoy-skills/.git/",
                "decoy-skills/.git/config",
                "decoy-skills/decoy/.DS_Store")) {
          entries.putNextEntry(new JarEntry(name));
          if (!name.endsWith("/")) {
            entries.write(SKILL.getBytes(StandardCharsets.UTF_8));
          }
          entries.closeEntry();
        }
      }
    }

    private <T> T withJar(LocationsCall<T> call) throws IOException {
      try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
        return call.apply(
            new SkillLocations(new PathMatchingResourcePatternResolver(loader), List.of()));
      }
    }

    /**
     * A plain jar holding the application class at its root beside {@code skills/}: the extracted
     * layout ({@code java -Djarmode=tools -jar app.jar extract}) or a shaded jar.
     */
    private Path applicationJar() throws IOException {
      Path app = dir.resolve("app.jar");
      String classFile = Application.class.getName().replace('.', '/') + ".class";
      try (InputStream in = Application.class.getResourceAsStream("/" + classFile);
          OutputStream out = Files.newOutputStream(app);
          JarOutputStream entries = new JarOutputStream(out)) {
        entries.putNextEntry(new JarEntry(classFile));
        in.transferTo(entries);
        entries.closeEntry();
        for (String name : List.of("skills/", "skills/weather/", "skills/weather/SKILL.md")) {
          entries.putNextEntry(new JarEntry(name));
          if (!name.endsWith("/")) {
            entries.write(SKILL.getBytes(StandardCharsets.UTF_8));
          }
          entries.closeEntry();
        }
      }
      return app;
    }

    @Test
    void the_jar_holding_the_application_class_is_served_under_the_default_location()
        throws IOException, ClassNotFoundException {
      URL[] urls = {applicationJar().toUri().toURL(), jar.toUri().toURL()};
      try (URLClassLoader loader = new URLClassLoader(urls, null)) {
        Class<?> application = loader.loadClass(Application.class.getName());
        var found =
            new SkillLocations(
                new PathMatchingResourcePatternResolver(loader), List.of(application));

        var skills = found.find(List.of("classpath*:skills/"));

        assertThat(paths(skills)).containsExactly("weather");
        assertThat(skills.getFirst().origin()).startsWith("jar:" + urls[0] + "!/skills/");
        assertThat(warnings())
            .singleElement()
            .asString()
            .startsWith("Ignoring the skills in " + jar.toUri().toURL() + ":");
      }
    }

    @Test
    void an_application_class_from_a_directory_leaves_every_jar_a_dependency() throws IOException {
      try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
        var found =
            new SkillLocations(
                new PathMatchingResourcePatternResolver(loader), List.of(Application.class));

        assertThat(found.find(List.of("classpath*:skills/"))).isEmpty();
        assertThat(warnings()).singleElement().asString().startsWith("Ignoring the skills in ");
      }
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "classpath*:skills/",
          "classpath*:skills",
          "classpath*:/skills/",
          "classpath:skills/"
        })
    void a_jar_under_the_default_location_is_ignored_with_a_warning(String location)
        throws IOException {
      var skills = withJar(found -> found.find(List.of(location)));

      assertThat(skills).isEmpty();
      assertThat(warnings())
          .containsExactly(
              "Ignoring the skills in "
                  + jar.toUri().toURL()
                  + ": the default location classpath*:skills/ serves only the application's own"
                  + " skills; to serve a library's skills, move them out of skills/ into a folder"
                  + " of the library's own and list that folder in clew.skills.locations");
    }

    @Test
    void a_jar_under_another_location_is_served() throws IOException {
      var skills = withJar(found -> found.find(List.of("classpath*:decoy-skills/")));

      assertThat(paths(skills)).containsExactly("decoy");
      assertThat(entryPaths(skills.getFirst())).containsExactly("SKILL.md", "reference/a+b(1).md");
      assertThat(skills.getFirst().files())
          .extracting(Entry::classpathPath)
          .containsExactly("decoy-skills/decoy/SKILL.md", "decoy-skills/decoy/reference/a+b(1).md");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_jar_entry_reads_through_spring() throws IOException {
      var content =
          withJar(found ->
              found
                  .find(List.of("classpath*:decoy-skills/"))
                  .getFirst()
                  .files()
                  .getLast()
                  .resource()
                  .getContentAsString(StandardCharsets.UTF_8));

      assertThat(content).isEqualTo(SKILL);
    }
  }

  /**
   * A native image lists its resources as paths of its own file system, whose folders have no
   * trailing {@code /}; a zip file system lists them the same way.
   */
  @Nested
  class Resource_file_systems {

    @Test
    void a_folder_listed_without_a_trailing_slash_is_not_a_file() throws IOException {
      Path zip = dir.resolve("resources.zip");
      try (FileSystem written = FileSystems.newFileSystem(zip, Map.of("create", "true"))) {
        write(written.getPath("/skills/weather/SKILL.md"), SKILL);
        write(written.getPath("/skills/weather/reference/forecast.md"), "# Forecast\n");
      }
      try (FileSystem resources = FileSystems.newFileSystem(zip)) {
        String rootUrl = resources.getPath("/skills").toUri() + "/";
        var found = new SkillLocations(new PathListingResolver(resources, rootUrl), List.of());

        var skills = found.find(List.of(rootUrl));

        assertThat(paths(skills)).containsExactly("weather");
        assertThat(entryPaths(skills.getFirst()))
            .containsExactly("SKILL.md", "reference/forecast.md");
        assertThat(warnings()).isEmpty();
      }
    }
  }

  /** A root that is neither a directory nor a jar names no jar, so the warning names its URL. */
  @Nested
  class Foreign_roots {

    @Test
    void a_default_root_that_is_not_a_jar_is_ignored_naming_its_url() {
      var root = new ForeignRoot("https://example.test/skills/");
      var found = new SkillLocations(new FixedResolver(root), List.of());

      var skills = found.find(List.of("classpath*:skills/"));

      assertThat(skills).isEmpty();
      assertThat(warnings())
          .containsExactly(
              "Ignoring the skills in https://example.test/skills/: the default location"
                  + " classpath*:skills/ serves only the application's own skills; to serve a"
                  + " library's skills, move them out of skills/ into a folder of the library's own"
                  + " and list that folder in clew.skills.locations");
    }
  }

  private static final class ForeignRoot extends AbstractResource {

    private final String url;

    private ForeignRoot(String url) {
      this.url = url;
    }

    @Override
    public boolean exists() {
      return true;
    }

    @Override
    public URL getURL() throws IOException {
      return URI.create(url).toURL();
    }

    @Override
    public String getDescription() {
      return url;
    }

    @Override
    public InputStream getInputStream() throws IOException {
      throw new IOException("a root has no content");
    }
  }

  private static final class FixedResolver extends PathMatchingResourcePatternResolver {

    private final Resource root;

    private FixedResolver(Resource root) {
      this.root = root;
    }

    @Override
    public Resource[] getResources(String locationPattern) {
      return new Resource[] {root};
    }
  }

  /** Lists a pattern under a root the way a native image does: every path, folders included. */
  private static final class PathListingResolver extends PathMatchingResourcePatternResolver {

    private final FileSystem fileSystem;

    private final String rootUrl;

    private PathListingResolver(FileSystem fileSystem, String rootUrl) {
      this.fileSystem = fileSystem;
      this.rootUrl = rootUrl;
    }

    @Override
    public Resource[] getResources(String locationPattern) throws IOException {
      if (!locationPattern.equals(rootUrl + "**")) {
        return super.getResources(locationPattern);
      }
      try (Stream<Path> paths = Files.walk(fileSystem.getPath("/skills"))) {
        return paths.skip(1).map(FileSystemResource::new).toArray(Resource[]::new);
      }
    }
  }

  /** The application's main class, as {@code @SpringBootApplication} marks one. */
  @SpringBootConfiguration
  static class Application {}

  /** A configuration that is not the application's. */
  static class Other {}

  @FunctionalInterface
  private interface LocationsCall<T> {
    T apply(SkillLocations locations) throws IOException;
  }

  @Nested
  class Missing_and_empty_locations {

    @Test
    void a_missing_location_fails() {
      var location = location(dir.resolve("absent"));
      var list = List.of(location);

      assertThatThrownBy(() -> locations.find(list))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.skills.locations: '"
                  + location
                  + "' does not exist; create it or remove it from the list");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/opt/skills/", "skills"})
    void a_location_without_a_prefix_fails(String location) {
      var list = List.of(location);

      assertThatThrownBy(() -> locations.find(list))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.skills.locations: '"
                  + location
                  + "' has no prefix; start it with classpath*:, classpath: or file:");
    }

    @Test
    void a_missing_classpath_location_fails_naming_directory_entries() {
      var list = List.of("classpath*:skill-fixtures/absent/");

      assertThatThrownBy(() -> locations.find(list))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "clew.skills.locations: 'classpath*:skill-fixtures/absent/' does not exist;"
                  + " create it or remove it from the list"
                  + " (a jar built without directory entries cannot be found this way)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"classpath*:skills/", "classpath:/skills"})
    void the_missing_default_is_silent(String location) throws IOException {
      try (URLClassLoader loader = new URLClassLoader(new URL[0], null)) {
        var isolated =
            new SkillLocations(new PathMatchingResourcePatternResolver(loader), List.of());

        assertThat(isolated.find(List.of(location))).isEmpty();
      }
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_location_holding_no_skills_warns() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/empty/"));

      assertThat(skills).isEmpty();
      assertThat(warnings())
          .containsExactly(
              "clew.skills.locations: 'classpath*:skill-fixtures/empty/' holds no skills");
    }
  }

  @Nested
  class Orphans {

    @Test
    void a_file_above_every_skill_warns() {
      var skills = locations.find(List.of("classpath*:skill-fixtures/orphans/"));

      assertThat(paths(skills)).containsExactly("weather");
      assertThat(warnings())
          .singleElement()
          .satisfies(warning ->
              assertThat(warning)
                  .endsWith(
                      "skill-fixtures/orphans/README.md belongs to no skill (no SKILL.md"
                          + " above it); move it into a skill folder or remove it"));
    }

    @Test
    void a_file_beside_a_folder_named_like_a_skill_warns() throws IOException {
      write(dir.resolve("notes/todo.md"), "x");
      write(dir.resolve("weather/SKILL.md"), SKILL);

      locations.find(List.of(location(dir)));

      assertThat(warnings())
          .containsExactly(
              rootUrl(dir)
                  + "notes/todo.md belongs to no skill (no SKILL.md above it);"
                  + " move it into a skill folder or remove it");
    }
  }

  @Test
  void no_locations_find_nothing() {
    assertThat(locations.find(List.of())).isEmpty();
  }
}
