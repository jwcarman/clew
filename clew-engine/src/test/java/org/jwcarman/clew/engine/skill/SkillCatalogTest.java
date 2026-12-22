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

package org.jwcarman.clew.engine.skill;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.skill.SkillFixtures.file;
import static org.jwcarman.clew.engine.skill.SkillFixtures.frontmatter;
import static org.jwcarman.clew.engine.skill.SkillFixtures.source;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.skill.Skill;
import org.jwcarman.clew.model.skill.SkillResource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillCatalogTest {

  private static final Duration TTL = Duration.ofMinutes(5);
  private static final String ABC_DIGEST =
      "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
  private static final String EMPTY_DIGEST =
      "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
  private static final String LABYRINTH_DESCRIPTION = "Guides a party through the labyrinth";

  /** A valid skill at {@code path}, named for its last segment. */
  private static SkillSource skill(String path, SkillFile... files) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return source(path, frontmatter(name, "Does " + name), files);
  }

  private static SkillCatalog catalog(SkillSource... sources) {
    return SkillCatalog.of(List.of(sources), TTL);
  }

  /** The labyrinth guide with a nested expedition-planning skill. */
  private static SkillCatalog labyrinth() {
    return catalog(
        source(
            "labyrinth-guide",
            frontmatter("labyrinth-guide", LABYRINTH_DESCRIPTION),
            file("SKILL.md", "---\nname: labyrinth-guide\n---\n"),
            file("reference/rooms.md", "# Rooms\n"),
            file("expedition-planning/SKILL.md", "---\nname: expedition-planning\n---\n")),
        skill(
            "labyrinth-guide/expedition-planning",
            file("SKILL.md", "---\nname: expedition-planning\n---\n")));
  }

  private static List<String> uris(Skill skill) {
    return skill.resources().stream().map(SkillResource::uri).toList();
  }

  private static List<String> children(SkillCatalog catalog, String uri) {
    return catalog.directory(uri).orElseThrow().stream()
        .map(child -> child.uri() + " " + child.mimeType())
        .toList();
  }

  private static Resource child(SkillCatalog catalog, String directory, String uri) {
    return catalog.directory(directory).orElseThrow().stream()
        .filter(resource -> resource.uri().equals(uri))
        .findFirst()
        .orElseThrow();
  }

  private static SkillResource entry(Skill skill, String uri) {
    return skill.resources().stream()
        .filter(resource -> resource.uri().equals(uri))
        .findFirst()
        .orElseThrow();
  }

  private static StaticResource registered(SkillCatalog catalog, String uri) {
    ResourceRegistry registry = new ResourceRegistry();
    catalog.registerFiles(registry);
    return registry.findStatic(uri).orElseThrow();
  }

  @Nested
  class Digests {

    @Test
    void sha256_of_abc_is_the_known_vector() {
      assertThat(SkillCatalog.digest("abc".getBytes(UTF_8))).isEqualTo(ABC_DIGEST);
    }

    @Test
    void an_empty_file_has_size_zero_and_the_empty_digest() {
      SkillCatalog catalog =
          catalog(skill("weather", file("SKILL.md", "x"), file("empty.txt", "")));

      SkillResource empty =
          entry(catalog.get("skill://weather/SKILL.md").orElseThrow(), "skill://weather/empty.txt");
      assertThat(empty.size()).isZero();
      assertThat(empty.digest()).isEqualTo(EMPTY_DIGEST);
      assertThat(registered(catalog, "skill://weather/empty.txt").read().get().contents())
          .containsExactly(
              new TextResourceContents("skill://weather/empty.txt", "text/plain", "", null));
    }
  }

  @Nested
  class Manifests {

    @Test
    void the_manifest_lists_skill_md_and_every_file_with_digest_and_size() {
      SkillCatalog catalog =
          catalog(skill("weather", file("SKILL.md", "abc"), file("notes.txt", "abc")));

      assertThat(catalog.get("skill://weather/SKILL.md").orElseThrow().resources())
          .containsExactly(
              new SkillResource("skill://weather/SKILL.md", ABC_DIGEST, 3),
              new SkillResource("skill://weather/notes.txt", ABC_DIGEST, 3));
    }

    @Test
    void the_skill_carries_its_frontmatter_and_no_meta() {
      Skill skill = labyrinth().get("skill://labyrinth-guide/SKILL.md").orElseThrow();

      assertThat(skill.uri()).isEqualTo("skill://labyrinth-guide/SKILL.md");
      assertThat(skill.frontmatter())
          .containsExactly(
              Map.entry("name", "labyrinth-guide"),
              Map.entry("description", LABYRINTH_DESCRIPTION));
      assertThat(skill.meta()).isNull();
    }

    @Test
    void an_outer_skill_lists_its_nested_skills_files() {
      SkillCatalog skills = labyrinth();

      assertThat(uris(skills.get("skill://labyrinth-guide/SKILL.md").orElseThrow()))
          .containsExactly(
              "skill://labyrinth-guide/SKILL.md",
              "skill://labyrinth-guide/expedition-planning/SKILL.md",
              "skill://labyrinth-guide/reference/rooms.md");
      assertThat(
              uris(
                  skills.get("skill://labyrinth-guide/expedition-planning/SKILL.md").orElseThrow()))
          .containsExactly("skill://labyrinth-guide/expedition-planning/SKILL.md");
    }

    @Test
    void skills_are_listed_in_skill_path_order() {
      SkillCatalog catalog =
          catalog(
              skill("b", file("SKILL.md", "b")),
              skill("a/x", file("SKILL.md", "x")),
              skill("a", file("SKILL.md", "a"), file("x/SKILL.md", "x")));

      assertThat(catalog.list())
          .extracting(Skill::uri)
          .containsExactly("skill://a/SKILL.md", "skill://a/x/SKILL.md", "skill://b/SKILL.md");
      assertThat(catalog.paths()).containsExactly("a", "a/x", "b");
    }

    @Test
    void get_matches_only_a_skill_md_uri_exactly() {
      SkillCatalog catalog = labyrinth();

      assertThat(catalog.get("skill://labyrinth-guide/reference/rooms.md")).isEmpty();
      assertThat(catalog.get("skill://labyrinth-guide")).isEmpty();
      assertThat(catalog.get("skill://nope/SKILL.md")).isEmpty();
    }

    @Test
    void a_shared_file_is_registered_once() {
      ResourceRegistry registry = new ResourceRegistry();

      labyrinth().registerFiles(registry);

      assertThat(registry.statics())
          .extracting(StaticResource::uri)
          .containsExactlyInAnyOrder(
              "skill://labyrinth-guide/SKILL.md",
              "skill://labyrinth-guide/expedition-planning/SKILL.md",
              "skill://labyrinth-guide/reference/rooms.md");
      assertThat(registry.statics()).noneMatch(StaticResource::listed);
      assertThat(registry.statics()).noneMatch(StaticResource::reloads);
    }

    @Test
    void the_rules_run_first() {
      List<SkillSource> sources =
          List.of(source("weather", frontmatter("forecast", "Forecasts"), file("SKILL.md", "x")));

      assertThatThrownBy(() -> SkillCatalog.of(sources, TTL))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "Skill 'weather' (file:/fixtures/weather/): name 'forecast' must equal its folder"
                  + " name 'weather'; rename one");
    }

    @Test
    void none_is_empty() {
      SkillCatalog none = SkillCatalog.none();

      assertThat(none.isEmpty()).isTrue();
      assertThat(none.list()).isEmpty();
      assertThat(none.paths()).isEmpty();
      assertThat(labyrinth().isEmpty()).isFalse();
    }
  }

  @Nested
  class Content {

    @Test
    void a_bom_and_crlf_text_file_is_served_byte_for_byte() {
      byte[] bytes = "﻿line one\r\nline two\r\n".getBytes(UTF_8);
      SkillCatalog catalog = catalog(skill("weather", file("SKILL.md", "x"), file("a.txt", bytes)));

      ReadResourceResult read = registered(catalog, "skill://weather/a.txt").read().get();

      TextResourceContents text = (TextResourceContents) read.contents().getFirst();
      assertThat(text.text()).isEqualTo("﻿line one\r\nline two\r\n");
      assertThat(text.mimeType()).isEqualTo("text/plain");
      assertThat(SkillCatalog.digest(text.text().getBytes(UTF_8)))
          .isEqualTo(
              entry(catalog.get("skill://weather/SKILL.md").orElseThrow(), "skill://weather/a.txt")
                  .digest());
    }

    @Test
    void latin1_bytes_are_a_blob_with_the_same_digest() {
      byte[] bytes = {'c', 'a', 'f', (byte) 0xE9};
      SkillCatalog catalog =
          catalog(skill("weather", file("SKILL.md", "x"), file("menu.txt", bytes)));

      ReadResourceResult read = registered(catalog, "skill://weather/menu.txt").read().get();

      BlobResourceContents blob = (BlobResourceContents) read.contents().getFirst();
      assertThat(blob.uri()).isEqualTo("skill://weather/menu.txt");
      assertThat(blob.mimeType()).isEqualTo("text/plain");
      assertThat(SkillCatalog.digest(Base64.getDecoder().decode(blob.blob())))
          .isEqualTo(
              entry(
                      catalog.get("skill://weather/SKILL.md").orElseThrow(),
                      "skill://weather/menu.txt")
                  .digest());
    }

    @Test
    void an_unknown_binary_extension_is_an_octet_stream_blob() {
      byte[] bytes = {(byte) 0xFF, 0x00};
      SkillCatalog catalog =
          catalog(skill("weather", file("SKILL.md", "x"), file("data.bin", bytes)));

      BlobResourceContents blob =
          (BlobResourceContents)
              registered(catalog, "skill://weather/data.bin").read().get().contents().getFirst();
      assertThat(blob.mimeType()).isEqualTo("application/octet-stream");
      assertThat(Base64.getDecoder().decode(blob.blob())).isEqualTo(bytes);
    }

    @Test
    void reads_are_public_complete_and_carry_the_ttl() {
      SkillCatalog catalog = labyrinth();

      ReadResourceResult read =
          registered(catalog, "skill://labyrinth-guide/SKILL.md").read().get();

      assertThat(catalog.ttlMs()).isEqualTo(300_000L);
      assertThat(read.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(read.cacheScope()).isEqualTo(CacheScope.PUBLIC);
      assertThat(read.ttlMs()).isEqualTo(300_000L);
      assertThat(read.contents())
          .containsExactly(
              new TextResourceContents(
                  "skill://labyrinth-guide/SKILL.md",
                  "text/markdown",
                  "---\nname: labyrinth-guide\n---\n",
                  null));
    }

    @Test
    void the_registered_descriptor_is_the_directory_child() {
      SkillCatalog catalog = labyrinth();

      assertThat(registered(catalog, "skill://labyrinth-guide/reference/rooms.md").descriptor())
          .isEqualTo(
              child(
                  catalog,
                  "skill://labyrinth-guide/reference",
                  "skill://labyrinth-guide/reference/rooms.md"));
    }

    @Test
    void a_text_file_with_an_unknown_extension_is_served_as_plain_text() {
      SkillCatalog catalog =
          catalog(skill("weather", file("SKILL.md", "x"), file("NOTES", "plain words")));

      TextResourceContents text =
          (TextResourceContents)
              registered(catalog, "skill://weather/NOTES").read().get().contents().getFirst();

      assertThat(text.mimeType()).isEqualTo("text/plain");
      assertThat(registered(catalog, "skill://weather/NOTES").descriptor().mimeType())
          .isEqualTo("text/plain");
    }

    @Test
    void a_short_file_name_is_its_own_name_and_has_no_description() {
      SkillCatalog catalog = catalog(skill("a", file("SKILL.md", "x"), file("b", "y")));

      Resource descriptor = registered(catalog, "skill://a/b").descriptor();

      assertThat(descriptor.name()).isEqualTo("b");
      assertThat(descriptor.description()).isNull();
    }

    @Test
    void a_file_that_is_not_a_skill_md_never_takes_a_nested_skills_name() {
      // "skill://outer/inner/12345678" minus a 9-character "/SKILL.md" suffix is the nested
      // skill's path, but the file is not that skill's SKILL.md.
      SkillCatalog catalog =
          catalog(
              skill(
                  "outer",
                  file("SKILL.md", "x"),
                  file("inner/SKILL.md", "y"),
                  file("inner/12345678", "z")),
              skill("outer/inner", file("SKILL.md", "y")));

      Resource descriptor = registered(catalog, "skill://outer/inner/12345678").descriptor();

      assertThat(descriptor.name()).isEqualTo("12345678");
      assertThat(descriptor.description()).isNull();
    }
  }

  @Nested
  class Directories {

    @Test
    void the_skill_root_lists_files_and_folders() {
      assertThat(children(labyrinth(), "skill://labyrinth-guide"))
          .containsExactly(
              "skill://labyrinth-guide/SKILL.md text/markdown",
              "skill://labyrinth-guide/expedition-planning inode/directory",
              "skill://labyrinth-guide/reference inode/directory");
    }

    @Test
    void skill_md_child_carries_the_frontmatter_name_and_description() {
      SkillCatalog catalog = labyrinth();
      Skill skill = catalog.get("skill://labyrinth-guide/SKILL.md").orElseThrow();

      Resource skillMd =
          child(catalog, "skill://labyrinth-guide", "skill://labyrinth-guide/SKILL.md");
      assertThat(skillMd.name()).isEqualTo("labyrinth-guide");
      assertThat(skillMd.description()).isEqualTo(LABYRINTH_DESCRIPTION);
      assertThat(skillMd.size()).isEqualTo(entry(skill, "skill://labyrinth-guide/SKILL.md").size());

      Resource rooms =
          child(
              catalog,
              "skill://labyrinth-guide/reference",
              "skill://labyrinth-guide/reference/rooms.md");
      assertThat(rooms.name()).isEqualTo("rooms.md");
      assertThat(rooms.description()).isNull();
      assertThat(rooms.size()).isEqualTo(8L);

      Resource reference =
          child(catalog, "skill://labyrinth-guide", "skill://labyrinth-guide/reference");
      assertThat(reference)
          .isEqualTo(
              new Resource(
                  "skill://labyrinth-guide/reference",
                  "reference",
                  null,
                  null,
                  "inode/directory",
                  null,
                  null,
                  null,
                  null));
    }

    @Test
    void a_nested_skills_skill_md_carries_its_own_name() {
      Resource skillMd =
          child(
              labyrinth(),
              "skill://labyrinth-guide/expedition-planning",
              "skill://labyrinth-guide/expedition-planning/SKILL.md");

      assertThat(skillMd.name()).isEqualTo("expedition-planning");
      assertThat(skillMd.description()).isEqualTo("Does expedition-planning");
    }

    @Test
    void a_folder_with_twelve_children_lists_all_twelve() {
      List<SkillFile> files = new ArrayList<>();
      files.add(file("SKILL.md", "x"));
      List<String> expected = new ArrayList<>();
      for (int i = 1; i <= 12; i++) {
        String name = "%02d.txt".formatted(i);
        files.add(file("data/" + name, name));
        expected.add("skill://weather/data/" + name + " text/plain");
      }
      SkillCatalog catalog = catalog(skill("weather", files.toArray(SkillFile[]::new)));

      assertThat(children(catalog, "skill://weather/data")).containsExactlyElementsOf(expected);
    }

    @Test
    void a_namespace_folder_lists_the_skills_below_it() {
      SkillCatalog catalog = catalog(skill("acme/billing/refunds", file("SKILL.md", "x")));

      assertThat(children(catalog, "skill://acme"))
          .containsExactly("skill://acme/billing inode/directory");
      assertThat(children(catalog, "skill://acme/billing"))
          .containsExactly("skill://acme/billing/refunds inode/directory");
      assertThat(children(catalog, "skill://acme/billing/refunds"))
          .containsExactly("skill://acme/billing/refunds/SKILL.md text/markdown");
    }

    @Test
    void a_file_or_unknown_uri_is_not_a_directory() {
      SkillCatalog catalog = labyrinth();

      assertThat(catalog.directory("skill://labyrinth-guide/SKILL.md")).isEmpty();
      assertThat(catalog.directory("skill://nope")).isEmpty();
      assertThat(catalog.directory("skill://")).isEmpty();
      assertThat(catalog.directory("skill://labyrinth-guide/")).isEmpty();
    }
  }
}
