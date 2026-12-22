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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.skill.SkillFixtures.file;
import static org.jwcarman.clew.engine.skill.SkillFixtures.frontmatter;
import static org.jwcarman.clew.engine.skill.SkillFixtures.source;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillHandlersTest {

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final String DIRECTORY_READ = "resources/directory/read";
  private static final String SKILLS_GET = "skills/get";
  private static final String SKILLS_LIST = "skills/list";

  private final JsonMapper wire = JsonMapper.builder().build();
  private final MethodRegistry methods = new MethodRegistry();

  /**
   * Skill {@code a} with a reference folder and nested skill {@code a/b}, and skill {@code c} under
   * the {@code acme} namespace.
   */
  private static SkillCatalog catalog() {
    return SkillCatalog.of(
        List.of(
            source(
                "a",
                frontmatter("a", "Does a"),
                file("SKILL.md", "---\nname: a\n---\n"),
                file("reference/rooms.md", "# Rooms\n"),
                file("b/SKILL.md", "---\nname: b\n---\n")),
            source("a/b", frontmatter("b", "Does b"), file("SKILL.md", "---\nname: b\n---\n")),
            source("acme/c", frontmatter("c", "Does c"), file("SKILL.md", "---\nname: c\n---\n"))),
        Duration.ofMinutes(5));
  }

  private MethodHandler handler(String method) {
    if (methods.find(method).isEmpty()) {
      new SkillHandlers(catalog(), wire).registerWith(methods);
    }
    return methods.find(method).orElseThrow();
  }

  private JsonNode call(String method, String params) {
    MethodHandler handler = handler(method);
    JsonNode node = params == null ? null : wire.readTree(params);
    return handler.handle(node, CTX, new RecordingSink());
  }

  private JsonNode call(String method, JsonNode params) {
    MethodHandler handler = handler(method);
    return handler.handle(params, CTX, new RecordingSink());
  }

  private static ObjectNode uriParams(String uri) {
    ObjectNode params = JsonNodeFactory.instance.objectNode();
    params.put("uri", uri);
    return params;
  }

  private static void assertCacheFields(JsonNode result) {
    assertThat(result.at("/resultType").asString()).isEqualTo("complete");
    assertThat(result.at("/cacheScope").asString()).isEqualTo("public");
    assertThat(result.at("/ttlMs").asLong()).isEqualTo(300_000);
    assertThat(result.has("nextCursor")).isFalse();
  }

  private static List<String> uris(JsonNode array) {
    List<String> uris = new ArrayList<>();
    array.forEach(node -> uris.add(node.get("uri").asString()));
    return uris;
  }

  @Nested
  class List_ {

    @Test
    void lists_every_skill_with_cache_fields() {
      JsonNode result = call(SKILLS_LIST, "{}");
      assertCacheFields(result);
      assertThat(uris(result.get("skills")))
          .containsExactly("skill://a/SKILL.md", "skill://a/b/SKILL.md", "skill://acme/c/SKILL.md");
    }

    @Test
    void absent_params_list_every_skill() {
      JsonNode result = call(SKILLS_LIST, (String) null);
      assertThat(result.get("skills")).hasSize(3);
    }

    @Test
    void every_request_gets_the_same_result() {
      JsonNode first = call(SKILLS_LIST, "{}");
      JsonNode second = call(SKILLS_LIST, "{}");
      assertThat(second).isSameAs(first);
    }

    @Test
    void a_cursor_is_refused() {
      assertThatThrownBy(() -> call(SKILLS_LIST, "{\"cursor\":\"x\"}"))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid cursor");
    }
  }

  @Nested
  class Get {

    @Test
    void gets_a_skill_with_cache_fields() {
      JsonNode result = call(SKILLS_GET, uriParams("skill://acme/c/SKILL.md"));
      assertCacheFields(result);
      assertThat(result.at("/skill/uri").asString()).isEqualTo("skill://acme/c/SKILL.md");
      assertThat(result.at("/skill/frontmatter/name").asString()).isEqualTo("c");
    }

    @Test
    void gets_a_nested_skill_that_is_also_listed() {
      JsonNode result = call(SKILLS_GET, uriParams("skill://a/b/SKILL.md"));
      assertThat(result.at("/skill/uri").asString()).isEqualTo("skill://a/b/SKILL.md");
      assertThat(result.at("/skill/frontmatter/name").asString()).isEqualTo("b");
      assertThat(uris(call(SKILLS_LIST, "{}").get("skills"))).contains("skill://a/b/SKILL.md");
    }

    @Test
    void an_unknown_uri_names_it() {
      ObjectNode params = uriParams("skill://nope/SKILL.md");
      assertThatThrownBy(() -> call(SKILLS_GET, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("No skill is served at skill://nope/SKILL.md");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "skill://a/./SKILL.md",
          "skill://A/SKILL.md",
          "skill://a/%53KILL.md",
          "skill://a/SKILL.md/",
          "skill://a/SKILL.md?x",
          "skill://a/../a/SKILL.md"
        })
    void uri_variants_do_not_match(String uri) {
      ObjectNode params = uriParams(uri);
      assertThatThrownBy(() -> call(SKILLS_GET, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("No skill is served at " + LogSafe.clientString(uri));
    }

    @Test
    void a_newline_in_the_uri_is_stripped_from_the_message() {
      ObjectNode params = uriParams("skill://nope\n/SKILL.md");
      assertThatThrownBy(() -> call(SKILLS_GET, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("No skill is served at skill://nope/SKILL.md");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"uri\":42}", "{\"uri\":null}", "[]", "\"skill://a/SKILL.md\""})
    void a_missing_or_numeric_uri_is_invalid_params(String params) {
      assertThatThrownBy(() -> call(SKILLS_GET, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("skills/get requires a skill uri");
    }

    @Test
    void absent_params_are_invalid_params() {
      assertThatThrownBy(() -> call(SKILLS_GET, (String) null))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("skills/get requires a skill uri");
    }
  }

  @Nested
  class Directory {

    @Test
    void reads_a_skill_root_an_inner_folder_and_a_namespace() {
      JsonNode root = call(DIRECTORY_READ, uriParams("skill://a"));
      JsonNode inner = call(DIRECTORY_READ, uriParams("skill://a/reference"));
      JsonNode namespace = call(DIRECTORY_READ, uriParams("skill://acme"));
      assertCacheFields(root);
      assertCacheFields(inner);
      assertCacheFields(namespace);
      assertThat(uris(root.get("resources")))
          .containsExactly("skill://a/SKILL.md", "skill://a/b", "skill://a/reference");
      assertThat(uris(inner.get("resources"))).containsExactly("skill://a/reference/rooms.md");
      assertThat(uris(namespace.get("resources"))).containsExactly("skill://acme/c");
      assertThat(namespace.at("/resources/0/mimeType").asString()).isEqualTo("inode/directory");
    }

    @Test
    void the_children_are_those_the_catalog_gives() {
      SkillCatalog catalog = catalog();
      JsonNode result = call(DIRECTORY_READ, uriParams("skill://a"));
      JsonNode expected = wire.valueToTree(catalog.directory("skill://a").orElseThrow());
      assertThat(result.get("resources")).isEqualTo(expected);
    }

    @Test
    void a_file_is_not_a_directory() {
      ObjectNode params = uriParams("skill://a/SKILL.md");
      assertThatThrownBy(() -> call(DIRECTORY_READ, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("skill://a/SKILL.md is not a directory resource");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "skill://a/",
          "skill://a/./reference",
          "skill://A",
          "skill://a/%72eference",
          "skill://a/reference?x"
        })
    void uri_variants_are_not_directories(String uri) {
      ObjectNode params = uriParams(uri);
      assertThatThrownBy(() -> call(DIRECTORY_READ, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage(LogSafe.clientString(uri) + " is not a directory resource");
    }

    @Test
    void a_newline_in_the_uri_is_stripped_from_the_message() {
      ObjectNode params = uriParams("skill://no\npe");
      assertThatThrownBy(() -> call(DIRECTORY_READ, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("skill://nope is not a directory resource");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"uri\":42}", "{\"uri\":null}", "[]", "\"skill://a\""})
    void a_missing_or_numeric_uri_is_invalid_params(String params) {
      assertThatThrownBy(() -> call(DIRECTORY_READ, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("resources/directory/read requires a directory uri");
    }

    @Test
    void absent_params_are_invalid_params() {
      assertThatThrownBy(() -> call(DIRECTORY_READ, (String) null))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("resources/directory/read requires a directory uri");
    }

    @Test
    void a_cursor_is_refused() {
      assertThatThrownBy(() -> call(DIRECTORY_READ, "{\"uri\":\"skill://a\",\"cursor\":\"x\"}"))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid cursor");
    }
  }

  @Nested
  class Absent {

    @Test
    void no_skills_registers_no_method() {
      new SkillHandlers(SkillCatalog.none(), wire).registerWith(methods);
      assertThat(methods.find(SKILLS_LIST)).isEmpty();
      assertThat(methods.find(SKILLS_GET)).isEmpty();
      assertThat(methods.find(DIRECTORY_READ)).isEmpty();
    }
  }
}
