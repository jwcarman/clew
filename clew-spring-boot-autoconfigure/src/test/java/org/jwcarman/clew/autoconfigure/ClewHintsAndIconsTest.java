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
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import io.swagger.v3.oas.annotations.media.Schema;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.Theme;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHintsAndIconsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final String PNG = "data:image/png;base64,iVBORw0KGgo=";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** Tools with every combination of stated hints. */
  public static class Hinted {
    @ClewTool(
        readOnly = Hint.TRUE,
        destructive = Hint.FALSE,
        idempotent = Hint.TRUE,
        description = "Lookup")
    public String lookup() {
      return "";
    }

    @ClewTool(title = "Wipe", openWorld = Hint.TRUE, description = "Wipe")
    public String wipe() {
      return "";
    }

    @ClewTool(description = "Plain")
    public String plain() {
      return "";
    }
  }

  /** One handler of each kind, each with icons. */
  public static class Iconic {
    @ClewTool(description = "Tool")
    @ClewIcon(
        src = PNG,
        mimeType = "image/png",
        sizes = {"48x48", "any"},
        theme = Theme.DARK)
    @ClewIcon(src = "https://example.com/tool.svg")
    public String tool() {
      return "";
    }

    @ClewPrompt(description = "Prompt")
    @ClewIcon(src = "https://example.com/prompt.png")
    public String prompt() {
      return "";
    }

    @ClewResource(uri = "docs://readme", description = "Resource")
    @ClewIcon(src = "https://example.com/resource.png")
    public String resource() {
      return "";
    }

    @ClewResourceTemplate(uriTemplate = "docs://{page}", description = "Template")
    @ClewIcon(src = "https://example.com/template.png")
    public String template(@Schema(description = "The page") String page) {
      return page;
    }
  }

  /** A tool whose icon is not from the web. */
  public static class HttpIcon {
    @ClewTool(description = "Insecure")
    @ClewIcon(src = "http://example.com/plain.png")
    public String insecure() {
      return "";
    }
  }

  /** A tool with a script icon. */
  public static class ScriptIcon {
    @ClewTool(description = "Script")
    @ClewIcon(src = "javascript:alert(1)")
    public String script() {
      return "";
    }
  }

  /** A prompt with an icon that is not a URI. */
  public static class BrokenIcon {
    @ClewPrompt(description = "Broken")
    @ClewIcon(src = "not a uri")
    public String broken() {
      return "";
    }
  }

  /** A resource with an unsafe icon. */
  public static class FileIcon {
    @ClewResource(uri = "docs://file", description = "File")
    @ClewIcon(src = "file:///etc/passwd")
    public String file() {
      return "";
    }
  }

  /** A resource template with an unsafe icon. */
  public static class FtpIcon {
    @ClewResourceTemplate(uriTemplate = "docs://{page}", description = "Ftp")
    @ClewIcon(src = "ftp://example.com/a.png")
    public String ftp(@Schema(description = "The page") String page) {
      return page;
    }
  }

  /** A tool with one icon more than the most allowed. */
  public static class NineIcons {
    @ClewTool(description = "Crowded")
    @ClewIcon(src = "https://example.com/1.png")
    @ClewIcon(src = "https://example.com/2.png")
    @ClewIcon(src = "https://example.com/3.png")
    @ClewIcon(src = "https://example.com/4.png")
    @ClewIcon(src = "https://example.com/5.png")
    @ClewIcon(src = "https://example.com/6.png")
    @ClewIcon(src = "https://example.com/7.png")
    @ClewIcon(src = "https://example.com/8.png")
    @ClewIcon(src = "https://example.com/9.png")
    public String crowded() {
      return "";
    }
  }

  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  private static final class CapturingSink implements ResponseSink {
    private JsonRpcResponse response;

    @Override
    public void notify(JsonRpcNotification n) {
      // only the final response is looked at
    }

    @Override
    public void respond(JsonRpcResponse r) {
      response = r;
    }
  }

  private static JsonNode call(AssertableApplicationContext context, String method) {
    return asReceived(
        context
            .getBean(MethodRegistry.class)
            .find(method)
            .orElseThrow(() -> new AssertionError("No handler for " + method))
            .handle(JSON.readTree("{}"), CTX, new NoSink()));
  }

  private static JsonNode tool(AssertableApplicationContext context, String name) {
    for (JsonNode tool : call(context, "tools/list").get("tools")) {
      if (tool.get("name").asString().equals(name)) {
        return tool;
      }
    }
    throw new AssertionError("No tool " + name);
  }

  private static String startupFailure(ApplicationContextRunner configured) {
    StringBuilder messages = new StringBuilder();
    configured.run(context -> {
      assertThat(context).hasFailed();
      for (Throwable t = context.getStartupFailure(); t != null; t = t.getCause()) {
        messages.append(t.getMessage()).append('\n');
      }
    });
    return messages.toString();
  }

  @Nested
  class Hints {

    @Test
    void stated_hints_are_sent() {
      runner
          .withBean(Hinted.class)
          .run(context -> {
            JsonNode lookup = tool(context, "lookup").get("annotations");
            assertThat(lookup.get("readOnlyHint").asBoolean()).isTrue();
            assertThat(lookup.get("destructiveHint").asBoolean()).isFalse();
            assertThat(lookup.get("idempotentHint").asBoolean()).isTrue();
            assertThat(lookup.has("openWorldHint")).isFalse();
            assertThat(lookup.has("title")).isFalse();
            JsonNode wipe = tool(context, "wipe");
            assertThat(wipe.get("title").asString()).isEqualTo("Wipe");
            assertThat(wipe.get("annotations").get("openWorldHint").asBoolean()).isTrue();
            assertThat(wipe.get("annotations").has("readOnlyHint")).isFalse();
          });
    }

    @Test
    void no_hints_omits_annotations() {
      runner
          .withBean(Hinted.class)
          .run(context -> assertThat(tool(context, "plain").has("annotations")).isFalse());
    }
  }

  @Nested
  class Icons {

    @Test
    void icons_are_sent_on_every_primitive() {
      runner
          .withBean(Iconic.class)
          .run(context -> {
            JsonNode icons = tool(context, "tool").get("icons");
            assertThat(icons).hasSize(2);
            assertThat(icons.get(0).get("src").asString()).isEqualTo(PNG);
            assertThat(icons.get(0).get("mimeType").asString()).isEqualTo("image/png");
            assertThat(icons.get(0).get("sizes").get(1).asString()).isEqualTo("any");
            assertThat(icons.get(0).get("theme").asString()).isEqualTo("dark");
            assertThat(icons.get(1).get("src").asString())
                .isEqualTo("https://example.com/tool.svg");
            assertThat(icons.get(1).has("mimeType")).isFalse();
            assertThat(icons.get(1).has("sizes")).isFalse();
            assertThat(icons.get(1).has("theme")).isFalse();
            assertThat(
                    call(context, "prompts/list")
                        .get("prompts")
                        .get(0)
                        .get("icons")
                        .get(0)
                        .get("src")
                        .asString())
                .isEqualTo("https://example.com/prompt.png");
            assertThat(
                    call(context, "resources/list")
                        .get("resources")
                        .get(0)
                        .get("icons")
                        .get(0)
                        .get("src")
                        .asString())
                .isEqualTo("https://example.com/resource.png");
            assertThat(
                    call(context, "resources/templates/list")
                        .get("resourceTemplates")
                        .get(0)
                        .get("icons")
                        .get(0)
                        .get("src")
                        .asString())
                .isEqualTo("https://example.com/template.png");
          });
    }

    @Test
    void no_icons_omits_the_field() {
      runner
          .withBean(Hinted.class)
          .run(context -> assertThat(tool(context, "plain").has("icons")).isFalse());
    }

    @Test
    void server_icons_are_sent_in_discover() {
      runner
          .withPropertyValues(
              "clew.server.icons[0].src=" + PNG,
              "clew.server.icons[0].mime-type=image/png",
              "clew.server.icons[0].sizes[0]=32x32",
              "clew.server.icons[0].theme=light",
              "clew.server.icons[1].src=https://example.com/server.svg")
          .run(context -> {
            JsonNode icons =
                call(context, "server/discover")
                    .get("_meta")
                    .get("io.modelcontextprotocol/serverInfo")
                    .get("icons");
            assertThat(icons).hasSize(2);
            assertThat(icons.get(0).get("src").asString()).isEqualTo(PNG);
            assertThat(icons.get(0).get("mimeType").asString()).isEqualTo("image/png");
            assertThat(icons.get(0).get("sizes").get(0).asString()).isEqualTo("32x32");
            assertThat(icons.get(0).get("theme").asString()).isEqualTo("light");
            assertThat(icons.get(1).get("src").asString())
                .isEqualTo("https://example.com/server.svg");
          });
    }

    @Test
    void server_icons_are_not_stamped_on_other_responses() {
      runner
          .withBean(Hinted.class)
          .withPropertyValues("clew.server.name=orders", "clew.server.icons[0].src=" + PNG)
          .run(context -> {
            CapturingSink sink = new CapturingSink();
            context
                .getBean(ClewEngine.class)
                .handle(
                    new JsonRpcRequest(
                        JsonNodeFactory.instance.numberNode(1), "tools/list", JSON.readTree("{}")),
                    CTX,
                    sink);
            JsonNode info =
                ((JsonRpcResult) sink.response)
                    .result()
                    .get("_meta")
                    .get("io.modelcontextprotocol/serverInfo");
            assertThat(info.get("name").asString()).isEqualTo("orders");
            assertThat(info.has("icons")).isFalse();
          });
    }

    @Test
    void no_server_icons_omits_the_field() {
      runner.run(context ->
          assertThat(
                  call(context, "server/discover")
                      .get("_meta")
                      .get("io.modelcontextprotocol/serverInfo")
                      .has("icons"))
              .isFalse());
    }

    @Test
    void an_unsafe_icon_src_fails_startup() {
      assertThat(startupFailure(runner.withBean(HttpIcon.class)))
          .contains(HttpIcon.class.getName() + ".insecure")
          .doesNotContain("http://example.com/plain.png");
      assertThat(startupFailure(runner.withBean(ScriptIcon.class)))
          .contains(ScriptIcon.class.getName() + ".script");
      assertThat(startupFailure(runner.withBean(BrokenIcon.class)))
          .contains(BrokenIcon.class.getName() + ".broken");
      assertThat(startupFailure(runner.withBean(FileIcon.class)))
          .contains(FileIcon.class.getName() + ".file");
      assertThat(startupFailure(runner.withBean(FtpIcon.class)))
          .contains(FtpIcon.class.getName() + ".ftp");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "http://example.com/a.png",
          "javascript:alert(1)",
          "file:///etc/passwd",
          "/a.png",
          ""
        })
    void an_unsafe_server_icon_src_fails_startup(String src) {
      assertThat(startupFailure(runner.withPropertyValues("clew.server.icons[0].src=" + src)))
          .contains("clew.server.icons[0].src");
    }

    @Test
    void data_and_https_icons_are_accepted() {
      runner
          .withBean(Iconic.class)
          .withPropertyValues(
              "clew.server.icons[0].src=" + PNG,
              "clew.server.icons[1].src=HTTPS://example.com/a.png")
          .run(context -> assertThat(context).hasNotFailed());
    }
  }

  @Nested
  class Server_icon_properties {

    @Test
    void a_server_icon_theme_other_than_light_or_dark_fails_startup() {
      assertThat(
              startupFailure(
                  runner.withPropertyValues(
                      "clew.server.icons[0].src=" + PNG, "clew.server.icons[0].theme=sepia")))
          .contains("clew.server.icons[0]")
          .contains("sepia");
    }

    @Test
    void a_server_icon_theme_binds_to_the_theme_enum_in_any_case() {
      runner
          .withPropertyValues(
              "clew.server.icons[0].src=" + PNG,
              "clew.server.icons[0].theme=DARK",
              "clew.server.icons[1].src=" + PNG,
              "clew.server.icons[1].theme=default")
          .run(context -> {
            assertThat(context.getBean(ClewProperties.class).server().icons().get(0).theme())
                .isEqualTo(Theme.DARK);
            JsonNode icons =
                call(context, "server/discover")
                    .get("_meta")
                    .get("io.modelcontextprotocol/serverInfo")
                    .get("icons");
            assertThat(icons.get(0).get("theme").asString()).isEqualTo("dark");
            assertThat(icons.get(1).has("theme")).isFalse();
          });
    }

    @Test
    void a_server_icon_without_a_src_says_the_src_is_missing() {
      assertThat(
              startupFailure(runner.withPropertyValues("clew.server.icons[0].mime-type=image/png")))
          .contains("clew.server.icons[0].src is missing")
          .doesNotContain("not an https: or data: URI");
    }
  }

  @Nested
  class Icon_count {

    @Test
    void more_than_eight_icons_on_a_handler_fail_startup() {
      assertThat(startupFailure(runner.withBean(NineIcons.class)))
          .contains(NineIcons.class.getName() + ".crowded")
          .contains("9 icons")
          .contains("at most 8");
    }

    @Test
    void more_than_eight_server_icons_fail_startup_and_eight_start() {
      String[] eight = new String[8];
      for (int i = 0; i < eight.length; i++) {
        eight[i] = "clew.server.icons[%d].src=https://example.com/%d.png".formatted(i, i);
      }
      runner.withPropertyValues(eight).run(context -> assertThat(context).hasNotFailed());
      assertThat(
              startupFailure(
                  runner
                      .withPropertyValues(eight)
                      .withPropertyValues("clew.server.icons[8].src=https://example.com/8.png")))
          .contains("clew.server.icons")
          .contains("9 icons")
          .contains("at most 8");
    }
  }
}
