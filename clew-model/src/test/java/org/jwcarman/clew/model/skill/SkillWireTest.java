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
package org.jwcarman.clew.model.skill;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.resource.Resource;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillWireTest {

  private static final JsonMapper WIRE = JsonMapper.builder().build();

  private static final String SKILL_MD = "skill://weather-reports/SKILL.md";
  private static final String DIGEST = "sha256:" + "a".repeat(64);

  private static Skill weatherReports() {
    Map<String, Object> frontmatter = new LinkedHashMap<>();
    frontmatter.put("name", "weather-reports");
    frontmatter.put("description", "Writes weather reports");
    frontmatter.put("license", null);
    return new Skill(SKILL_MD, frontmatter, List.of(new SkillResource(SKILL_MD, DIGEST, 42)), null);
  }

  private static final String WEATHER_REPORTS_JSON =
      "{\"uri\":\"skill://weather-reports/SKILL.md\",\"frontmatter\":{\"name\":\"weather-reports\","
          + "\"description\":\"Writes weather reports\",\"license\":null},\"resources\":[{\"uri\":"
          + "\"skill://weather-reports/SKILL.md\",\"digest\":\""
          + DIGEST
          + "\",\"size\":42}]}";

  @Nested
  class Serialization {

    @Test
    void a_skill_writes_spec_names_and_keeps_frontmatter_order_and_nulls() {
      assertThat(WIRE.writeValueAsString(weatherReports())).isEqualTo(WEATHER_REPORTS_JSON);
    }

    @Test
    void a_skill_writes_its_meta_as_underscore_meta() {
      var skill = new Skill(SKILL_MD, Map.of(), List.of(), Map.of("k", "v"));
      assertThat(WIRE.writeValueAsString(skill))
          .isEqualTo(
              "{\"uri\":\"skill://weather-reports/SKILL.md\",\"frontmatter\":{},"
                  + "\"resources\":[],\"_meta\":{\"k\":\"v\"}}");
    }

    @Test
    void list_result_has_cache_fields_and_no_cursor_when_null() {
      var result =
          new ListSkillsResult(
              null,
              ResultType.COMPLETE,
              300_000L,
              CacheScope.PUBLIC,
              List.of(weatherReports()),
              null);
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"ttlMs\":300000,\"cacheScope\":\"public\","
                  + "\"skills\":["
                  + WEATHER_REPORTS_JSON
                  + "]}");
    }

    @Test
    void list_result_writes_a_cursor_when_present() {
      var result =
          new ListSkillsResult(
              null, ResultType.COMPLETE, 300_000L, CacheScope.PUBLIC, List.of(), "next");
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"ttlMs\":300000,\"cacheScope\":\"public\","
                  + "\"skills\":[],\"nextCursor\":\"next\"}");
    }

    @Test
    void get_result_wraps_one_skill() {
      var result =
          new GetSkillResult(
              null, ResultType.COMPLETE, 300_000L, CacheScope.PUBLIC, weatherReports());
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"ttlMs\":300000,\"cacheScope\":\"public\","
                  + "\"skill\":"
                  + WEATHER_REPORTS_JSON
                  + "}");
    }

    @Test
    void directory_result_lists_resources() {
      var directory =
          new Resource(
              "skill://weather-reports/templates/",
              "templates",
              null,
              null,
              "inode/directory",
              null,
              null,
              null,
              null);
      var result =
          new ReadResourceDirectoryResult(
              null, ResultType.COMPLETE, 300_000L, CacheScope.PUBLIC, List.of(directory), null);
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"ttlMs\":300000,\"cacheScope\":\"public\","
                  + "\"resources\":[{\"uri\":\"skill://weather-reports/templates/\","
                  + "\"name\":\"templates\",\"mimeType\":\"inode/directory\"}]}");
    }
  }

  @Nested
  class Deserialization {

    @Test
    void a_skill_reads_back_from_its_wire_form() {
      var skill = WIRE.readValue(WEATHER_REPORTS_JSON, Skill.class);
      assertThat(skill.uri()).isEqualTo(SKILL_MD);
      assertThat(skill.frontmatter())
          .containsOnlyKeys("name", "description", "license")
          .containsEntry("name", "weather-reports")
          .containsEntry("license", null);
      assertThat(skill.resources()).containsExactly(new SkillResource(SKILL_MD, DIGEST, 42));
      assertThat(skill.meta()).isNull();
    }
  }
}
