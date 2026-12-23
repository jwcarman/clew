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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.skill.SkillsExtension;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewSkillsScannerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final String WEATHER_SKILL_MD = "skill://weather/SKILL.md";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private ApplicationContextRunner serving(String fixture) {
    return runner.withPropertyValues(
        "clew.skills.locations=classpath*:skill-fixtures/" + fixture + "/");
  }

  /** A resource method at the URI of a skill file, which fails startup. */
  public static class SkillUriResource {
    @ClewResource(uri = WEATHER_SKILL_MD, name = "impostor", description = "Impostor")
    public String impostor() {
      return "impostor";
    }
  }

  /** A template that matches every skill's {@code SKILL.md}. */
  public static class SkillUriTemplate {
    @ClewResourceTemplate(uriTemplate = "skill://{name}/SKILL.md", description = "Any skill")
    public String any(@Schema(description = "The skill") String name) {
      return "template for " + name;
    }
  }

  /** Keeps the one response of a request. */
  private static final class OneResponse implements ResponseSink {
    private final List<JsonRpcResponse> responses = new ArrayList<>();

    @Override
    public void notify(JsonRpcNotification n) {
      // no notifications are expected in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      responses.add(r);
    }

    JsonRpcResponse only() {
      assertThat(responses).hasSize(1);
      return responses.getFirst();
    }
  }

  /**
   * Sends {@code method} through the engine, then writes the response with the wire mapper to a
   * JSON string and parses it back, as a client would receive it.
   */
  private static JsonNode send(AssertableApplicationContext context, String method, String params) {
    OneResponse sink = new OneResponse();
    context
        .getBean(ClewEngine.class)
        .handle(
            new JsonRpcRequest(
                JsonNodeFactory.instance.numberNode(1), method, JSON.readTree(params)),
            CTX,
            sink);
    String text = WIRE.writeValueAsString(context.getBean(JsonRpcCodec.class).write(sink.only()));
    return JSON.readTree(text);
  }

  private static JsonNode result(AssertableApplicationContext context, String method, String p) {
    JsonNode response = send(context, method, p);
    assertThat(response.has("result")).as("%s answered %s", method, response).isTrue();
    return response.get("result");
  }

  private static int errorCode(AssertableApplicationContext context, String method, String p) {
    JsonNode response = send(context, method, p);
    assertThat(response.has("error")).as("%s answered %s", method, response).isTrue();
    return response.at("/error/code").asInt();
  }

  private static JsonNode read(AssertableApplicationContext context, String uri) {
    return result(context, "resources/read", "{\"uri\":\"" + uri + "\"}");
  }

  private static JsonNode capabilities(AssertableApplicationContext context) {
    return result(context, "server/discover", "{}").path("capabilities");
  }

  private static JsonNode extensions(AssertableApplicationContext context) {
    return capabilities(context).path("extensions");
  }

  private static String messages(Throwable failure) {
    StringBuilder all = new StringBuilder();
    for (Throwable t = failure; t != null; t = t.getCause()) {
      all.append(t.getMessage()).append('\n');
    }
    return all.toString();
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
    return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Nested
  class Discovery {

    @Test
    void discover_declares_skills_and_resources() {
      serving("weather")
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode capabilities = capabilities(context);
            assertThat(capabilities.path("extensions").path(SkillsExtension.ID))
                .hasToString("{\"directoryRead\":true}");
            assertThat(capabilities.has("resources")).isTrue();
          });
    }

    @Test
    void skills_only_declares_no_apps_entry() {
      serving("weather")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(extensions(context).has(AppsExtension.ID)).isFalse();
          });
    }

    @Test
    void tasks_apps_and_skills_together() {
      serving("weather")
          .withBean(ClewAppsScannerTest.Jobs.class)
          .withBean(ClewAppsScannerTest.WeatherTool.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            List<String> names = new ArrayList<>(extensions(context).propertyNames());
            assertThat(names)
                .containsExactly(TasksExtension.ID, AppsExtension.ID, SkillsExtension.ID);
          });
    }

    @Test
    void no_skills_no_methods_and_no_entry() {
      serving("empty")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(errorCode(context, "skills/list", "{}"))
                .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
            assertThat(errorCode(context, "skills/get", "{\"uri\":\"" + WEATHER_SKILL_MD + "\"}"))
                .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
            assertThat(
                    errorCode(context, "resources/directory/read", "{\"uri\":\"skill://weather\"}"))
                .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
            assertThat(extensions(context).has(SkillsExtension.ID)).isFalse();
          });
    }

    @Test
    void the_default_location_serves_nothing_in_this_module() {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(extensions(context).has(SkillsExtension.ID)).isFalse();
      });
    }
  }

  @Nested
  class Skill_files {

    @Test
    void skill_files_read_but_are_not_listed() {
      serving("weather")
          .run(context -> {
            JsonNode contents = read(context, WEATHER_SKILL_MD).at("/contents/0");
            assertThat(contents.get("uri").asString()).isEqualTo(WEATHER_SKILL_MD);
            assertThat(contents.get("mimeType").asString()).isEqualTo("text/markdown");
            assertThat(contents.get("text").asString()).contains("# Weather");
            JsonNode listed = result(context, "resources/list", "{}").path("resources");
            assertThat(listed.findValuesAsString("uri")).noneMatch(uri -> uri.startsWith("skill:"));
          });
    }

    @Test
    void a_skill_file_is_cached_publicly_for_the_configured_ttl() {
      serving("weather")
          .withPropertyValues("clew.skills.ttl=90s")
          .run(context -> {
            JsonNode read = read(context, WEATHER_SKILL_MD);
            assertThat(read.get("cacheScope").asString()).isEqualTo("public");
            assertThat(read.get("ttlMs").asLong()).isEqualTo(90_000L);
            assertThat(result(context, "skills/list", "{}").get("ttlMs").asLong())
                .isEqualTo(90_000L);
          });
    }

    @Test
    void the_default_ttl_is_five_minutes() {
      serving("weather")
          .run(context ->
              assertThat(read(context, WEATHER_SKILL_MD).get("ttlMs").asLong())
                  .isEqualTo(300_000L));
    }

    @Test
    void an_unserved_skill_file_is_invalid_params() {
      serving("weather")
          .run(context ->
              assertThat(
                      errorCode(
                          context, "resources/read", "{\"uri\":\"skill://weather/missing.md\"}"))
                  .isEqualTo(ErrorCodes.INVALID_PARAMS));
    }

    @Test
    void a_resource_method_at_a_skill_uri_fails_startup() {
      serving("weather")
          .withBean("impostor", SkillUriResource.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("Duplicate resource URI '" + WEATHER_SKILL_MD + "'")
                .contains(SkillUriResource.class.getName() + ".impostor");
          });
    }

    @Test
    void a_template_matching_a_skill_uri_loses_to_the_skill() {
      serving("weather")
          .withBean(SkillUriTemplate.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(read(context, WEATHER_SKILL_MD).at("/contents/0/text").asString())
                .contains("# Weather");
            assertThat(read(context, "skill://other/SKILL.md").at("/contents/0/text").asString())
                .isEqualTo("template for other");
          });
    }

    @Test
    void the_skill_methods_answer() {
      serving("weather")
          .run(context -> {
            JsonNode skill =
                result(context, "skills/get", "{\"uri\":\"" + WEATHER_SKILL_MD + "\"}");
            assertThat(skill.at("/skill/uri").asString()).isEqualTo(WEATHER_SKILL_MD);
            JsonNode directory =
                result(context, "resources/directory/read", "{\"uri\":\"skill://weather\"}");
            assertThat(directory.path("resources").findValuesAsString("uri"))
                .containsExactly(WEATHER_SKILL_MD, "skill://weather/reference");
          });
    }
  }

  @Nested
  class Wire_fidelity {

    @Test
    void served_frontmatter_reparses_to_the_entry() {
      serving("weather")
          .run(context -> {
            String text = read(context, WEATHER_SKILL_MD).at("/contents/0/text").asString();
            String yaml = text.substring(4, text.indexOf("\n---\n") + 1);
            JsonNode reparsed =
                JSON.readTree(JSON.writeValueAsString(new YAMLMapper().readTree(yaml)));
            JsonNode entry = result(context, "skills/list", "{}").at("/skills/0/frontmatter");
            assertThat(entry).isEqualTo(reparsed);
            assertThat(entry.at("/metadata/version").asString()).isEqualTo("1.0");
          });
    }

    @Test
    void every_file_as_sent_matches_its_manifest_entry(@TempDir Path root) throws IOException {
      writeAwkwardSkill(root);
      runner
          .withPropertyValues("clew.skills.locations=" + root.toUri())
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode manifest = result(context, "skills/list", "{}").at("/skills/0/resources");
            assertThat(manifest).hasSize(5);
            List<String> blobs = new ArrayList<>();
            for (JsonNode entry : manifest) {
              String uri = entry.get("uri").asString();
              JsonNode contents = read(context, uri).at("/contents/0");
              byte[] bytes;
              if (contents.has("blob")) {
                blobs.add(uri);
                bytes = Base64.getDecoder().decode(contents.get("blob").asString());
              } else {
                bytes = contents.get("text").asString().getBytes(StandardCharsets.UTF_8);
              }
              assertThat(sha256(bytes)).as(uri).isEqualTo(entry.get("digest").asString());
              assertThat((long) bytes.length).as(uri).isEqualTo(entry.get("size").asLong());
            }
            assertThat(blobs).containsExactly("skill://weather/latin1.txt");
          });
    }

    @Test
    void a_null_frontmatter_value_reaches_the_wire(@TempDir Path root) throws IOException {
      writeAwkwardSkill(root);
      runner
          .withPropertyValues("clew.skills.locations=" + root.toUri())
          .run(context -> {
            assertThat(context).hasNotFailed();
            JsonNode frontmatter = result(context, "skills/list", "{}").at("/skills/0/frontmatter");
            assertThat(frontmatter.has("license")).isTrue();
            assertThat(frontmatter.get("license").isNull()).isTrue();
            assertThat(JSON.writeValueAsString(frontmatter)).contains("\"license\":null");
          });
    }

    /**
     * Writes a skill whose bytes do not survive git: a CRLF {@code SKILL.md} with an empty {@code
     * license:}, a file with a BOM, a CRLF file, a file that is not UTF-8 and an empty file.
     */
    private static void writeAwkwardSkill(Path root) throws IOException {
      Path skill = Files.createDirectories(root.resolve("weather"));
      Files.write(
          skill.resolve("SKILL.md"),
          """
          ---\r
          name: weather\r
          description: Reports the weather.\r
          license:\r
          ---\r
          \r
          # Weather\r
          """
              .getBytes(StandardCharsets.UTF_8));
      Files.write(
          skill.resolve("bom.txt"),
          new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'b', 'o', 'm', '\n'});
      Files.write(skill.resolve("crlf.md"), "one\r\ntwo\r\n".getBytes(StandardCharsets.UTF_8));
      Files.write(skill.resolve("latin1.txt"), new byte[] {'c', 'a', 'f', (byte) 0xE9, '\n'});
      Files.write(skill.resolve("empty.txt"), new byte[0]);
    }
  }

  @Nested
  class Ttl {

    @Test
    void a_negative_ttl_fails() {
      serving("weather")
          .withPropertyValues("clew.skills.ttl=-1s")
          .run(context -> {
            assertThat(context).hasFailed();
            Throwable root = rootCause(context.getStartupFailure());
            assertThat(root)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("clew.skills.ttl is PT-1S; set it to 0 or more");
          });
    }

    @Test
    void ttl_zero_is_allowed() {
      serving("weather")
          .withPropertyValues("clew.skills.ttl=0")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(read(context, WEATHER_SKILL_MD).get("ttlMs").asLong()).isZero();
          });
    }
  }
}
