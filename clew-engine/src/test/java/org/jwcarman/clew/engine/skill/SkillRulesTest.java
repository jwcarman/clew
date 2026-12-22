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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.skill.SkillFixtures.file;
import static org.jwcarman.clew.engine.skill.SkillFixtures.frontmatter;
import static org.jwcarman.clew.engine.skill.SkillFixtures.source;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillRulesTest {

  private static final int MIB = 1024 * 1024;
  private static final String WEATHER = "Skill 'weather' (file:/fixtures/weather/): ";

  private final Logger logger = (Logger) LoggerFactory.getLogger(SkillRules.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void attach_log_appender() {
    originalLevel = logger.getLevel();
    originalAdditive = logger.isAdditive();
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(originalLevel);
    logger.setAdditive(originalAdditive);
    logs.stop();
  }

  /** A valid skill at {@code path}: its name is the last segment, and it has a SKILL.md. */
  private static SkillSource skill(String path, SkillFile... extra) {
    return skill(path, frontmatter(lastSegment(path), "Does a thing"), extra);
  }

  private static SkillSource skill(
      String path, Map<String, Object> frontmatter, SkillFile... extra) {
    List<SkillFile> files = new ArrayList<>();
    files.add(file("SKILL.md", "---\nname: x\n---\n"));
    files.addAll(List.of(extra));
    return source(path, frontmatter, files.toArray(SkillFile[]::new));
  }

  private static String lastSegment(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static void passes(SkillSource... sources) {
    List<SkillSource> list = List.of(sources);
    assertThatCode(() -> SkillRules.check(list)).doesNotThrowAnyException();
  }

  private static void fails(String message, SkillSource... sources) {
    List<SkillSource> list = List.of(sources);
    assertThatThrownBy(() -> SkillRules.check(list))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(message);
  }

  private static Map<String, Object> weather(String key, Object value) {
    Map<String, Object> frontmatter = frontmatter("weather", "Writes weather reports");
    frontmatter.put(key, value);
    return frontmatter;
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Nested
  class Skill_md {

    @Test
    void a_source_without_skill_md_is_a_caller_bug() {
      var sources =
          List.of(source("weather", frontmatter("weather", "d"), file("notes.md", "notes")));
      assertThatThrownBy(() -> SkillRules.check(sources))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Skill 'weather' has no SKILL.md among its files");
    }

    @Test
    void a_valid_skill_passes_without_warnings() {
      passes(skill("weather", file("notes.md", "notes")));
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class Required_keys {

    @Test
    void a_missing_name_says_what_to_add() {
      Map<String, Object> frontmatter = new LinkedHashMap<>();
      frontmatter.put("description", "Writes weather reports");
      fails(
          WEATHER + "SKILL.md frontmatter has no name; add name: weather",
          skill("weather", frontmatter));
    }

    @Test
    void a_null_name_is_a_missing_name() {
      fails(
          WEATHER + "SKILL.md frontmatter has no name; add name: weather",
          skill("weather", frontmatter(null, "Writes weather reports")));
    }

    @Test
    void a_missing_description_says_what_to_add() {
      Map<String, Object> frontmatter = new LinkedHashMap<>();
      frontmatter.put("name", "weather");
      fails(
          WEATHER
              + "SKILL.md frontmatter has no description; add one saying what the skill does"
              + " and when to use it",
          skill("weather", frontmatter));
    }
  }

  @Nested
  class String_keys {

    @Test
    void a_name_that_is_not_a_string_says_to_quote_it() {
      Map<String, Object> frontmatter = new LinkedHashMap<>();
      frontmatter.put("name", 123);
      frontmatter.put("description", "d");
      fails(WEATHER + "name must be a string; quote it", skill("weather", frontmatter));
    }

    @ParameterizedTest
    @CsvSource({"description", "compatibility", "allowed-tools"})
    void a_value_that_is_not_a_string_says_to_quote_it(String key) {
      fails(WEATHER + key + " must be a string; quote it", skill("weather", weather(key, true)));
    }

    @Test
    void a_listed_allowed_tools_says_how_to_rewrite_it() {
      fails(
          WEATHER
              + "allowed-tools must be a string; write the tools on one line separated by spaces",
          skill("weather", weather("allowed-tools", List.of("Read", "Write"))));
    }

    @Test
    void a_string_allowed_tools_is_accepted() {
      passes(skill("weather", weather("allowed-tools", "Read Write")));
    }

    @ParameterizedTest
    @CsvSource({"compatibility", "allowed-tools"})
    void a_key_written_with_no_value_says_to_quote_it(String key) {
      fails(WEATHER + key + " must be a string; quote it", skill("weather", weather(key, null)));
    }

    @Test
    void absent_optional_keys_and_a_null_license_are_accepted() {
      passes(skill("weather", weather("license", null)));
    }
  }

  @Nested
  class Name {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Weather",
          "-weather",
          "weather-",
          "wea--ther",
          "weather_reports",
          "weather.reports",
          "wéather",
          "",
          "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        })
    void a_name_outside_the_rule_says_to_rename_it(String name) {
      fails(
          WEATHER
              + "name '"
              + name
              + "' must be 1 to 64 characters of a-z, 0-9 and '-', with no leading, trailing or"
              + " doubled '-'; rename it",
          skill("weather", frontmatter(name, "d")));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "a",
          "weather-reports-2",
          "0",
          "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        })
    void a_name_inside_the_rule_is_accepted(String name) {
      passes(skill(name));
    }

    @Test
    void a_name_must_equal_its_folder_name() {
      fails(
          WEATHER + "name 'forecast' must equal its folder name 'weather'; rename one",
          skill("weather", frontmatter("forecast", "d")));
    }

    @Test
    void a_control_character_in_a_name_is_not_echoed() {
      fails(
          WEATHER
              + "name 'a?b' must be 1 to 64 characters of a-z, 0-9 and '-', with no leading,"
              + " trailing or doubled '-'; rename it",
          skill("weather", frontmatter("a\nb", "d")));
    }
  }

  @Nested
  class Lengths {

    @Test
    void an_empty_description_fails() {
      fails(
          WEATHER + "description must be 1 to 1024 characters",
          skill("weather", frontmatter("weather", "")));
    }

    @Test
    void a_description_of_1024_astral_characters_is_accepted() {
      String description = "😀".repeat(1024);
      assertThat(description).hasSize(2048);
      passes(skill("weather", frontmatter("weather", description)));
    }

    @Test
    void a_description_of_1025_astral_characters_fails() {
      fails(
          WEATHER + "description must be 1 to 1024 characters",
          skill("weather", frontmatter("weather", "😀".repeat(1025))));
    }

    @Test
    void a_compatibility_of_500_characters_is_accepted() {
      passes(skill("weather", weather("compatibility", "x".repeat(500))));
    }

    @Test
    void a_compatibility_of_501_characters_fails() {
      fails(
          WEATHER + "compatibility must be at most 500 characters",
          skill("weather", weather("compatibility", "x".repeat(501))));
    }
  }

  @Nested
  class Metadata {

    @Test
    void metadata_that_is_not_a_mapping_fails() {
      fails(
          WEATHER + "metadata must be a mapping of strings to strings",
          skill("weather", weather("metadata", List.of("a"))));
    }

    @Test
    void metadata_written_with_no_value_fails() {
      fails(
          WEATHER + "metadata must be a mapping of strings to strings",
          skill("weather", weather("metadata", null)));
    }

    @Test
    void metadata_with_a_key_that_is_not_a_string_fails() {
      Map<Object, Object> metadata = new LinkedHashMap<>();
      metadata.put(1, "one");
      fails(
          WEATHER + "metadata must be a mapping of strings to strings",
          skill("weather", weather("metadata", metadata)));
    }

    @Test
    void a_metadata_value_that_is_not_a_string_says_to_quote_it() {
      fails(
          WEATHER + "metadata.version must be a string; quote it",
          skill("weather", weather("metadata", Map.of("version", 1.0))));
    }

    @Test
    void string_metadata_is_accepted() {
      passes(skill("weather", weather("metadata", Map.of("version", "1.0", "author", "acme"))));
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_reserved_metadata_key_warns() {
      passes(skill("weather", weather("metadata", Map.of("io.modelcontextprotocol/ttl", "5m"))));
      assertThat(warnings())
          .containsExactly(
              WEATHER
                  + "metadata key 'io.modelcontextprotocol/ttl' is reserved for MCP extensions,"
                  + " which define none yet");
    }
  }

  @Nested
  class Limits {

    private static final String BIG = "Skill 'big' (file:/fixtures/big/): ";

    /** {@code count} files in all: SKILL.md, then {@code count - 1} files of {@code bytes}. */
    private static SkillSource big(String path, String prefix, int count, int lastBytes) {
      SkillFile[] extra = new SkillFile[count - 1];
      for (int i = 0; i < extra.length - 1; i++) {
        extra[i] = file(prefix + "f" + i + ".txt", new byte[0]);
      }
      extra[extra.length - 1] = file(prefix + "last.bin", new byte[lastBytes]);
      return skill(path, extra);
    }

    private static int skillMdSize() {
      return skill("big").files().getFirst().content().length;
    }

    @Test
    void a_skill_of_512_files_and_16_mib_is_accepted() {
      passes(big("big", "", 512, 16 * MIB - skillMdSize()));
    }

    @Test
    void one_more_file_or_byte_fails() {
      fails(
          BIG
              + "513 files and 0.1 MiB, nested skills' files counted; a host loads at most 512"
              + " files and 16 MiB per skill; split it or remove files",
          big("big", "", 513, 0));
      fails(
          BIG
              + "512 files and 16.1 MiB, nested skills' files counted; a host loads at most 512"
              + " files and 16 MiB per skill; split it or remove files",
          big("big", "", 512, 16 * MIB - skillMdSize() + 1));
    }

    @Test
    void nested_files_count_toward_the_outer_limit() {
      SkillSource inner = big("big/inner", "", 512, 0);
      SkillFile[] outerFiles = new SkillFile[inner.files().size()];
      for (int i = 0; i < outerFiles.length; i++) {
        SkillFile f = inner.files().get(i);
        outerFiles[i] = file("inner/" + f.path(), f.content());
      }
      SkillSource outer = skill("big", outerFiles);
      assertThat(outer.files()).hasSize(513);
      fails(
          BIG
              + "513 files and 0.1 MiB, nested skills' files counted; a host loads at most 512"
              + " files and 16 MiB per skill; split it or remove files",
          outer,
          inner);
    }
  }

  @Nested
  class Namespaces {

    private static String message(String path, String segment) {
      return "Skill '"
          + path
          + "' (file:/fixtures/"
          + path
          + "/): namespace folder '"
          + segment
          + "' must be lowercase letters, digits, '.', '_' and '-', and must not start with '.';"
          + " rename it";
    }

    @Test
    void valid_namespace_folders_are_accepted() {
      passes(skill("acme.co/billing_2/refunds"));
    }

    @Test
    void an_uppercase_namespace_folder_fails() {
      fails(message("Acme/weather", "Acme"), skill("Acme/weather"));
    }

    @ParameterizedTest
    @CsvSource({".hidden/weather, .hidden", "../weather, ..", "acme//weather, ''"})
    void a_namespace_folder_starting_with_a_dot_fails(String path, String segment) {
      fails(message(path, segment), skill(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a b", "a:b", "a@b", "a`b", "a{b", "a(b", "a[b", "aéb"})
    void a_namespace_folder_with_a_character_outside_the_rule_fails(String segment) {
      fails(message(segment + "/weather", segment), skill(segment + "/weather"));
    }

    @Test
    void a_nested_skills_folder_reports_the_namespace_rule() {
      SkillSource outer = skill("outer", file("Inner Dir/inner/SKILL.md", "---\n---\n"));
      SkillSource inner = skill("outer/Inner Dir/inner");
      fails(message("outer/Inner Dir/inner", "Inner Dir"), outer, inner);
    }
  }

  @Nested
  class File_paths {

    private static String message(String path, String c, int index) {
      return WEATHER
          + "file '"
          + path
          + "' has a character a skill URI cannot carry unencoded ('"
          + c
          + "' at index "
          + index
          + "); rename it using letters, digits and - . _ ~ ! $ & ' ( ) * + , ; =";
    }

    @Test
    void notes_v2_and_cafe_fail_with_rename_it() {
      fails(message("notes v2.md", " ", 5), skill("weather", file("notes v2.md", "n")));
      fails(message("café.md", "é", 3), skill("weather", file("café.md", "n")));
    }

    @Test
    void sub_delims_are_allowed() {
      passes(
          skill(
              "weather",
              file("a+b(1).md", "n"),
              file("refs/Az09-._~!$&'()*+,;=.txt", "n"),
              file(".hidden/notes.md", "n")));
    }

    @Test
    void a_segment_that_starts_with_dots_but_is_longer_is_allowed() {
      passes(
          skill(
              "weather",
              file(".x", "n"),
              file("..x", "n"),
              file("a/.y", "n"),
              file("a/..z", "n"),
              file("a/b..", "n")));
    }

    @ParameterizedTest
    @CsvSource({
      "refs/a b.md, ' ', 6",
      "refs//a.md, /, 5",
      "refs/, /, 4",
      "/a.md, /, 0",
      "./a.md, ., 0",
      "refs/../a.md, ., 5",
      "a?.md, ?, 1",
      "a#b.md, #, 1",
      "a%20.md, %, 1",
      "a:b.md, :, 1",
      "a@b.md, @, 1",
      "a\\b.md, \\, 1"
    })
    void a_segment_a_uri_cannot_carry_fails(String path, String c, int index) {
      fails(message(path, c, index), skill("weather", file(path, "n")));
    }

    @Test
    void an_astral_character_counts_as_one_character() {
      fails(message("😀.md", "😀", 0), skill("weather", file("😀.md", "n")));
      fails(message("a😀 .md", "😀", 1), skill("weather", file("a😀 .md", "n")));
    }

    @Test
    void a_control_character_is_named_by_its_code_point() {
      fails(message("a?b.md", "U+000A", 1), skill("weather", file("a\nb.md", "n")));
    }
  }

  @Nested
  class Across_skills {

    @Test
    void a_skill_path_served_twice_fails() {
      fails(
          "Skill path 'weather' is served twice: file:/opt/skills/weather/ and"
              + " jar:file:/app.jar!/skills/weather/; keep one",
          source(
              "file:/opt/skills/weather/",
              "weather",
              frontmatter("weather", "d"),
              file("SKILL.md", "s")),
          source(
              "jar:file:/app.jar!/skills/weather/",
              "weather",
              frontmatter("weather", "d"),
              file("SKILL.md", "s")));
    }

    @Test
    void a_skill_inside_another_must_be_among_its_files() {
      fails(
          "Skill 'acme/refunds' (file:/fixtures/acme/refunds/) lies inside skill 'acme'"
              + " (file:/fixtures/acme/) but is not among its files; keep a skill and the skills"
              + " inside it in one location",
          skill("acme"),
          skill("acme/refunds"));
    }

    @Test
    void a_skill_inside_another_among_its_files_is_accepted() {
      passes(skill("acme", file("refunds/SKILL.md", "s")), skill("acme/refunds"));
    }

    @Test
    void a_sibling_with_a_longer_name_is_not_inside() {
      passes(skill("acme"), skill("acme-refunds"), skill("acme-x/refunds"));
    }

    @Test
    void skills_sharing_a_name_warn() {
      passes(skill("a/weather"), skill("b/weather"), skill("forecast"));
      assertThat(warnings())
          .containsExactly(
              "Skills 'a/weather' and 'b/weather' share the name 'weather'; hosts tell them apart"
                  + " by URI");
    }
  }
}
