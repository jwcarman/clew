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

package org.jwcarman.clew.examples.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Drives the running trip-planning server: the skill is served from this app's own classpath. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillsExampleTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SKILLS_EXTENSION = "io.modelcontextprotocol/skills";
  private static final String SKILL = "skill://trip-planning/SKILL.md";
  private static final String PERMITS = "skill://trip-planning/reference/permits.md";
  private static final String FOLDER = "skill://trip-planning";
  private static final String DESCRIPTION =
      "Use when planning a hiking trip with Trailhead, to pick a trail that fits the group and to"
          + " know when to ask about permits.";

  @LocalServerPort private int port;

  private McpTestClient client;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.REPLAY_KEY_PROPERTY, () -> TestKeys.REPLAY_KEY);
  }

  @BeforeEach
  void connect() {
    client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Test
  void discover_declares_skills_and_points_at_the_skill() {
    JsonNode result = client.discover().result();

    assertThat(result.at("/capabilities/extensions").path(SKILLS_EXTENSION))
        .as(result.toString())
        .isEqualTo(JSON.createObjectNode().put("directoryRead", true));
    assertThat(result.path("instructions").asString()).contains(SKILL).contains("find_trails");
  }

  @Test
  void skills_list_has_trip_planning_with_two_files() {
    JsonNode result = client.listSkills().result();

    JsonNode skills = result.path("skills");
    assertThat(skills).as(result.toString()).hasSize(1);
    assertThat(skills.get(0).path("uri").asString()).isEqualTo(SKILL);
    assertThat(uris(skills.get(0).path("resources"))).containsExactly(SKILL, PERMITS);
  }

  @Test
  void both_files_read_back_with_their_digests() throws NoSuchAlgorithmException {
    JsonNode entries = client.listSkills().result().at("/skills/0/resources");
    assertThat(entries).hasSize(2);

    for (JsonNode entry : entries) {
      String uri = entry.path("uri").asString();
      byte[] bytes =
          client
              .readResource(uri)
              .result()
              .at("/contents/0/text")
              .asString()
              .getBytes(StandardCharsets.UTF_8);
      String digest =
          "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
      assertThat(digest).as(uri).isEqualTo(entry.path("digest").asString());
      assertThat((long) bytes.length).as(uri).isEqualTo(entry.path("size").asLong());
    }
  }

  @Test
  void the_frontmatter_is_served_as_written() {
    JsonNode frontmatter = client.getSkill(SKILL).result().at("/skill/frontmatter");

    assertThat(frontmatter)
        .isEqualTo(
            JSON.createObjectNode().put("name", "trip-planning").put("description", DESCRIPTION));
  }

  @Test
  void the_skill_folder_lists_skill_md_and_reference() {
    JsonNode result = client.readDirectory(FOLDER).result();

    assertThat(uris(result.path("resources")))
        .as(result.toString())
        .containsExactly(SKILL, FOLDER + "/reference");
  }

  @Test
  void find_trails_still_works() {
    JsonNode result =
        client.callTool("find_trails", Map.of("query", Map.of("difficulty", "HARD"))).result();

    assertThat(result.path("isError").asBoolean()).isFalse();
    assertThat(result.path("structuredContent").valueStream().map(t -> t.path("id").asString()))
        .as(result.toString())
        .containsExactly("cinder-ridge");
  }

  private static List<String> uris(JsonNode array) {
    List<String> uris = new ArrayList<>();
    array.forEach(entry -> uris.add(entry.path("uri").asString()));
    return uris;
  }
}
