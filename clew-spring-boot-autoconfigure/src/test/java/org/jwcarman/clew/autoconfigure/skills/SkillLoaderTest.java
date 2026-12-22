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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.engine.skill.SkillCatalog;
import org.jwcarman.clew.model.skill.Skill;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillLoaderTest {

  private static final String SKILL =
      "---\nname: weather\ndescription: Reports the weather.\n---\n\n# Weather\n";

  private static final Duration TTL = Duration.ofMinutes(5);

  private static final String ROOT = "https://example.test/x/";

  private final PathMatchingResourcePatternResolver resolver =
      new PathMatchingResourcePatternResolver();

  @TempDir Path dir;

  /** A file whose content names how many times it has been read. */
  private static final class ChangingResource extends AbstractResource {

    private final String url;
    private final String name;
    private int reads;

    private ChangingResource(String url, String name) {
      this.url = url;
      this.name = name;
    }

    int reads() {
      return reads;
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
    public InputStream getInputStream() {
      reads++;
      String skillMd =
          "---\nname: " + name + "\ndescription: Read " + reads + " of " + name + ".\n---\n";
      return new ByteArrayInputStream(skillMd.getBytes(StandardCharsets.UTF_8));
    }
  }

  /** Resolves a location to one root, and the root's {@code **} to the given files. */
  private static final class ListingResolver extends PathMatchingResourcePatternResolver {

    private final Resource root;
    private final Resource[] files;

    private ListingResolver(Resource root, Resource... files) {
      this.root = root;
      this.files = files;
    }

    @Override
    public Resource[] getResources(String locationPattern) {
      return locationPattern.endsWith("**") ? files : new Resource[] {root};
    }
  }

  /**
   * Loads with the package's logs captured (so the finder's warnings stay off the console), keeping
   * the loader's INFO messages.
   */
  private static SkillCatalog load(SkillLoader loader, List<String> infos) {
    AtomicReference<SkillCatalog> catalog = new AtomicReference<>();
    LogCapture.capture(
            SkillLoader.class.getPackageName(), Level.INFO, () -> catalog.set(loader.load()))
        .stream()
        .filter(event -> event.getLoggerName().equals(SkillLoader.class.getName()))
        .filter(event -> event.getLevel() == Level.INFO)
        .map(ILoggingEvent::getFormattedMessage)
        .forEach(infos::add);
    return catalog.get();
  }

  private SkillLoader loader(String... locations) {
    return new SkillLoader(List.of(locations), TTL, resolver, List.of());
  }

  private static void write(Path file, byte[] content) throws IOException {
    Files.createDirectories(file.getParent());
    Files.write(file, content);
  }

  private static void write(Path file, String content) throws IOException {
    write(file, content.getBytes(StandardCharsets.UTF_8));
  }

  private static String location(Path folder) {
    return "file:" + folder + "/";
  }

  private String rootUrl(Path folder) throws IOException {
    return resolver.getResource(location(folder)).getURL().toString();
  }

  @Nested
  class Loading {

    @Test
    void loads_the_fixture_into_skills() throws IOException {
      List<String> infos = new ArrayList<>();
      SkillCatalog catalog = load(loader("classpath*:skill-fixtures/nested/"), infos);

      assertThat(catalog.paths())
          .containsExactly("labyrinth-guide", "labyrinth-guide/expedition-planning");
      Skill first = catalog.list().getFirst();
      assertThat(first.frontmatter())
          .containsExactly(
              Map.entry("name", "labyrinth-guide"),
              Map.entry("description", "Guides an expedition through the labyrinth."));
      String root = resolver.getResource("classpath:skill-fixtures/nested/").getURL().toString();
      assertThat(infos)
          .containsExactly(
              "Skill 'labyrinth-guide' from " + root + "labyrinth-guide/",
              "Skill 'labyrinth-guide/expedition-planning' from "
                  + root
                  + "labyrinth-guide/expedition-planning/");
    }

    @Test
    void a_nested_skill_md_is_read_once_and_parsed_from_the_bytes_the_outer_skill_serves() {
      var outer = new ChangingResource(ROOT + "outer/SKILL.md", "outer");
      var inner = new ChangingResource(ROOT + "outer/inner/SKILL.md", "inner");
      var listing = new ListingResolver(new ChangingResource(ROOT, "root"), outer, inner);

      SkillCatalog catalog =
          load(
              new SkillLoader(List.of("classpath:x/"), TTL, listing, List.of()), new ArrayList<>());

      assertThat(inner.reads()).isEqualTo(1);
      assertThat(outer.reads()).isEqualTo(1);
      assertThat(catalog.get("skill://outer/inner/SKILL.md").orElseThrow().frontmatter())
          .containsEntry("description", "Read 1 of inner.");
    }

    @Test
    void no_skills_gives_an_empty_catalog() {
      List<String> infos = new ArrayList<>();
      SkillCatalog catalog = load(loader("classpath*:skill-fixtures/empty/"), infos);

      assertThat(catalog.isEmpty()).isTrue();
      assertThat(infos).isEmpty();
    }
  }

  @Nested
  class Failing {

    @Test
    void invalid_utf8_skill_md_fails() throws IOException {
      byte[] head = "---\nname: weather\ndescription: Bad ".getBytes(StandardCharsets.UTF_8);
      byte[] content = new byte[head.length + 1];
      System.arraycopy(head, 0, content, 0, head.length);
      content[head.length] = (byte) 0xFF;
      write(dir.resolve("weather/SKILL.md"), content);
      SkillLoader loader = loader(location(dir));
      String origin = rootUrl(dir) + "weather/";

      assertThatThrownBy(loader::load)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(origin + "SKILL.md is not valid UTF-8; save it as UTF-8");
    }

    @Test
    void a_frontmatter_error_names_the_origin() throws IOException {
      write(
          dir.resolve("weather/SKILL.md"),
          "---\nname: weather\ndescription: Reports the weather.\nkey: yes\n---\n");
      SkillLoader loader = loader(location(dir));
      String origin = rootUrl(dir) + "weather/";

      assertThatThrownBy(loader::load)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(origin + "SKILL.md: line");
    }

    @Test
    void two_locations_serving_one_path_fail() throws IOException {
      Path first = dir.resolve("first");
      Path second = dir.resolve("second");
      write(first.resolve("weather/SKILL.md"), SKILL);
      write(second.resolve("weather/SKILL.md"), SKILL);
      SkillLoader loader = loader(location(first), location(second));
      String firstOrigin = rootUrl(first) + "weather/";
      String secondOrigin = rootUrl(second) + "weather/";

      assertThatThrownBy(loader::load)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining(firstOrigin)
          .hasMessageContaining(secondOrigin);
    }

    @Test
    void a_skill_md_at_a_location_root_fails() throws IOException {
      write(dir.resolve("SKILL.md"), SKILL);
      SkillLoader loader = loader(location(dir));
      String root = rootUrl(dir);

      assertThatThrownBy(loader::load)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              root + " holds SKILL.md at its root; put the skill in a folder named after it");
    }
  }
}
