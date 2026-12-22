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
package org.jwcarman.clew.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.model.completion.CompleteResult;
import org.jwcarman.clew.model.content.AudioContent;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.EmbeddedResource;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.ResourceLink;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.elicitation.ElicitRequest;
import org.jwcarman.clew.model.elicitation.ElicitRequestFormParams;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.prompt.ListPromptsResult;
import org.jwcarman.clew.model.prompt.Prompt;
import org.jwcarman.clew.model.prompt.PromptArgument;
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ListResourceTemplatesResult;
import org.jwcarman.clew.model.resource.ListResourcesResult;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.ResourceTemplate;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.DiscoverResult;
import org.jwcarman.clew.model.server.Implementation;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.server.ServerCapabilities;
import org.jwcarman.clew.model.tool.CallToolRequestParams;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.jwcarman.clew.model.tool.ListToolsResult;
import org.jwcarman.clew.model.tool.Tool;
import org.jwcarman.clew.model.tool.ToolAnnotations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SchemaConformanceTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static List<Error> validate(String definition, String json) {
    return SpecSchema.definition(definition).validate(json, InputFormat.JSON);
  }

  private static ObjectNode json(String text) {
    return (ObjectNode) MAPPER.readTree(text);
  }

  private static Map<String, Object> requestMeta() {
    return Map.of(
        "io.modelcontextprotocol/protocolVersion",
        ProtocolVersion.CURRENT,
        "io.modelcontextprotocol/clientCapabilities",
        Map.of());
  }

  private static Annotations annotations() {
    return new Annotations(List.of(Role.USER, Role.ASSISTANT), 0.5, "2026-07-28T12:00:00Z");
  }

  private static Icon icon() {
    return new Icon("https://example.com/icon.png", "image/png", List.of("48x48"), "dark");
  }

  private static Tool tool() {
    return new Tool(
        "get_weather",
        "Get weather",
        "Returns the weather",
        json("{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}"),
        json("{\"type\":\"object\"}"),
        new ToolAnnotations("Weather", true, false, true, false),
        List.of(icon()),
        Map.of("vendor/key", "value"));
  }

  private static Prompt prompt() {
    return new Prompt(
        "greet",
        "Greet",
        "Greets someone",
        List.of(new PromptArgument("who", "Who", "Who to greet", true)),
        List.of(icon()),
        Map.of("k", "v"));
  }

  private static Resource resource() {
    return new Resource(
        "file:///README.md",
        "readme",
        "README",
        "The readme",
        "text/markdown",
        annotations(),
        1024L,
        List.of(icon()),
        Map.of("k", "v"));
  }

  private static ResourceTemplate resourceTemplate() {
    return new ResourceTemplate(
        "file:///{path}",
        "files",
        "Files",
        "Any file",
        "text/plain",
        annotations(),
        List.of(icon()),
        Map.of("k", "v"));
  }

  static Stream<Arguments> samples() {
    return Stream.of(
        Arguments.of(new Icon("https://example.com/icon.png", null, null, null)),
        Arguments.of(icon()),
        Arguments.of(new Annotations(null, null, null)),
        Arguments.of(annotations()),
        Arguments.of(new Implementation("clew", null, "0.1.0", null, null, null)),
        Arguments.of(
            new Implementation(
                "clew", "Clew", "0.1.0", "An MCP server", "https://example.com", List.of(icon()))),
        Arguments.of(new ServerCapabilities(null, null, null, null, null, null)),
        Arguments.of(
            new ServerCapabilities(
                Map.of("x", Map.of()),
                ServerCapabilities.Completions.of(),
                new ServerCapabilities.Prompts(true),
                new ServerCapabilities.Resources(true, false),
                new ServerCapabilities.Tools(true),
                Map.of("io.modelcontextprotocol/tasks", Map.of()))),
        Arguments.of(
            new DiscoverResult(
                null,
                "complete",
                0L,
                CacheScope.PUBLIC,
                List.of(ProtocolVersion.CURRENT),
                new ServerCapabilities(
                    null, null, null, null, new ServerCapabilities.Tools(null), null),
                null)),
        Arguments.of(
            new DiscoverResult(
                Map.of(
                    "io.modelcontextprotocol/serverInfo", Map.of("name", "clew", "version", "1")),
                "complete",
                60_000L,
                CacheScope.PRIVATE,
                List.of(ProtocolVersion.CURRENT),
                new ServerCapabilities(
                    null, null, null, null, new ServerCapabilities.Tools(true), null),
                "Use the tools")),
        Arguments.of(new ToolAnnotations(null, null, null, null, null)),
        Arguments.of(new ToolAnnotations("Weather", true, false, true, false)),
        Arguments.of(
            new Tool("ping", null, null, json("{\"type\":\"object\"}"), null, null, null, null)),
        Arguments.of(tool()),
        Arguments.of(new ListToolsResult(null, "complete", 0L, CacheScope.PUBLIC, List.of(), null)),
        Arguments.of(
            new ListToolsResult(
                Map.of(), "complete", 5L, CacheScope.PRIVATE, List.of(tool()), "next")),
        Arguments.of(new CallToolRequestParams(requestMeta(), "ping", null, null, null)),
        Arguments.of(
            new CallToolRequestParams(
                requestMeta(), "get_weather", json("{\"city\":\"Paris\"}"), json("{}"), "state")),
        Arguments.of(
            new ProgressNotificationParams(null, StringNode.valueOf("token"), 0, null, null)),
        Arguments.of(
            new ProgressNotificationParams(Map.of(), IntNode.valueOf(7), 50, 100.0, "Halfway")),
        Arguments.of(new CallToolResult(null, "complete", List.of(), null, null)),
        Arguments.of(
            new CallToolResult(
                Map.of("k", "v"),
                "complete",
                List.of(new TextContent("hi", null, null)),
                Map.of("temp", 21),
                true)),
        Arguments.of(new TextContent("hello", null, null)),
        Arguments.of(new TextContent("hello", annotations(), Map.of("k", "v"))),
        Arguments.of(new ImageContent("aGk=", "image/png", null, null)),
        Arguments.of(new ImageContent("aGk=", "image/png", annotations(), Map.of("k", "v"))),
        Arguments.of(new AudioContent("aGk=", "audio/wav", null, null)),
        Arguments.of(new AudioContent("aGk=", "audio/wav", annotations(), Map.of("k", "v"))),
        Arguments.of(
            new ResourceLink(
                "file:///README.md", "readme", null, null, null, null, null, null, null)),
        Arguments.of(
            new ResourceLink(
                "file:///README.md",
                "readme",
                "README",
                "The readme",
                "text/markdown",
                annotations(),
                1024L,
                List.of(icon()),
                Map.of("k", "v"))),
        Arguments.of(
            new EmbeddedResource(
                new TextResourceContents("file:///a.txt", null, "text", null), null, null)),
        Arguments.of(
            new EmbeddedResource(
                new BlobResourceContents("file:///a.bin", "application/octet-stream", "aGk=", null),
                annotations(),
                Map.of("k", "v"))),
        Arguments.of(new TextResourceContents("file:///a.txt", null, "text", null)),
        Arguments.of(
            new TextResourceContents("file:///a.txt", "text/plain", "text", Map.of("k", "v"))),
        Arguments.of(new BlobResourceContents("file:///a.bin", null, "aGk=", null)),
        Arguments.of(
            new BlobResourceContents(
                "file:///a.bin", "application/octet-stream", "aGk=", Map.of("k", "v"))),
        Arguments.of(new PromptArgument("who", null, null, null)),
        Arguments.of(new PromptArgument("who", "Who", "Who to greet", false)),
        Arguments.of(new Prompt("greet", null, null, null, null, null)),
        Arguments.of(prompt()),
        Arguments.of(new PromptMessage(Role.USER, new TextContent("hi", null, null))),
        Arguments.of(
            new PromptMessage(
                Role.ASSISTANT,
                new EmbeddedResource(
                    new TextResourceContents("file:///a.txt", null, "text", null), null, null))),
        Arguments.of(new GetPromptResult(null, "complete", null, List.of())),
        Arguments.of(
            new GetPromptResult(
                Map.of("k", "v"),
                "complete",
                "A greeting",
                List.of(new PromptMessage(Role.USER, new TextContent("hi", null, null))))),
        Arguments.of(
            new ListPromptsResult(null, "complete", 0L, CacheScope.PUBLIC, List.of(), null)),
        Arguments.of(
            new ListPromptsResult(
                Map.of(), "complete", 5L, CacheScope.PRIVATE, List.of(prompt()), "next")),
        Arguments.of(
            new Resource("file:///README.md", "readme", null, null, null, null, null, null, null)),
        Arguments.of(resource()),
        Arguments.of(
            new ResourceTemplate("file:///{path}", "files", null, null, null, null, null, null)),
        Arguments.of(resourceTemplate()),
        Arguments.of(
            new ListResourcesResult(null, "complete", 0L, CacheScope.PUBLIC, List.of(), null)),
        Arguments.of(
            new ListResourcesResult(
                Map.of(), "complete", 5L, CacheScope.PRIVATE, List.of(resource()), "next")),
        Arguments.of(
            new ListResourceTemplatesResult(
                null, "complete", 0L, CacheScope.PUBLIC, List.of(), null)),
        Arguments.of(
            new ListResourceTemplatesResult(
                Map.of(), "complete", 5L, CacheScope.PRIVATE, List.of(resourceTemplate()), "next")),
        Arguments.of(new ReadResourceResult(null, "complete", 0L, CacheScope.PRIVATE, List.of())),
        Arguments.of(
            new ReadResourceResult(
                Map.of("k", "v"),
                "complete",
                60_000L,
                CacheScope.PUBLIC,
                List.of(
                    new TextResourceContents("file:///a.txt", "text/plain", "text", null),
                    new BlobResourceContents("file:///a.bin", null, "aGk=", null)))),
        Arguments.of(
            new CompleteResult(
                null, "complete", new CompleteResult.Completion(List.of(), null, null))),
        Arguments.of(
            new CompleteResult(
                Map.of("k", "v"),
                "complete",
                new CompleteResult.Completion(List.of("alpha", "beta"), 2, false))));
  }

  static Stream<Arguments> contentBlockSamples() {
    return samples().filter(a -> a.get()[0] instanceof ContentBlock);
  }

  static Stream<Arguments> resourceContentsSamples() {
    return samples().filter(a -> a.get()[0] instanceof ResourceContents);
  }

  @Nested
  class Records {

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.model.SchemaConformanceTest#samples")
    void serializes_to_json_valid_against_the_spec_schema(Object sample) {
      String json = MAPPER.writeValueAsString(sample);

      List<Error> errors = validate(sample.getClass().getSimpleName(), json);

      assertThat(errors).as(json).isEmpty();
    }
  }

  @Nested
  class Input_required {

    private InputRequiredResult result() {
      ObjectNode schema =
          json(
              "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                  + "\"required\":[\"name\"]}");
      ElicitRequest request =
          ElicitRequest.of(ElicitRequestFormParams.of("What is your name?", schema));
      return InputRequiredResult.of(Map.of("user_name", request), "abc");
    }

    @Test
    void input_required_result_validates_against_InputRequiredResult() {
      InputRequiredResult result = result();

      assertThat(validate("InputRequiredResult", MAPPER.writeValueAsString(result))).isEmpty();
    }

    @Test
    void each_input_request_validates_against_ElicitRequest() {
      InputRequiredResult result = result();

      for (ElicitRequest request : result.inputRequests().values()) {
        String json = MAPPER.writeValueAsString(request);
        assertThat(validate("ElicitRequest", json)).as(json).isEmpty();
      }
    }

    @Test
    void serialized_input_required_result_has_result_type_input_required() {
      JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(result()));

      assertThat(json.get("resultType").asString()).isEqualTo("input_required");
      assertThat(json.has("mode")).isFalse();
    }
  }

  @Nested
  class Validator_wiring {

    @Test
    void rejects_text_content_missing_its_required_text() {
      List<Error> errors = validate("TextContent", "{\"type\":\"text\"}");

      assertThat(errors).isNotEmpty();
    }

    @Test
    void accepts_a_well_formed_text_content() {
      List<Error> errors = validate("TextContent", "{\"type\":\"text\",\"text\":\"hi\"}");

      assertThat(errors).isEmpty();
    }
  }

  @Nested
  class Content_block_polymorphism {

    @Test
    void writes_the_spec_type_discriminator_for_each_content_block() {
      List<ContentBlock> blocks =
          List.of(
              new TextContent("t", null, null),
              new ImageContent("aGk=", "image/png", null, null),
              new AudioContent("aGk=", "audio/wav", null, null),
              new ResourceLink("file:///a", "n", null, null, null, null, null, null, null),
              new EmbeddedResource(
                  new TextResourceContents("file:///a", null, "t", null), null, null));

      List<String> types =
          blocks.stream().map(b -> MAPPER.valueToTree(b).get("type").asString()).toList();

      assertThat(types).containsExactly("text", "image", "audio", "resource_link", "resource");
    }

    @Test
    void reads_a_content_block_back_by_its_type_discriminator() {
      ContentBlock block =
          MAPPER.readValue("{\"type\":\"text\",\"text\":\"hi\"}", ContentBlock.class);

      assertThat(block).isEqualTo(new TextContent("hi", null, null));
    }

    @Test
    void reads_resource_contents_back_by_shape() {
      ResourceContents contents =
          MAPPER.readValue("{\"uri\":\"file:///a\",\"blob\":\"aGk=\"}", ResourceContents.class);

      assertThat(contents).isEqualTo(new BlobResourceContents("file:///a", null, "aGk=", null));
    }
  }

  @Nested
  class Round_trip {

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.model.SchemaConformanceTest#samples")
    void reads_back_equal_as_its_concrete_class(Object sample) {
      String json = MAPPER.writeValueAsString(sample);

      Object read = MAPPER.readValue(json, sample.getClass());

      assertThat(read).isEqualTo(sample);
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.model.SchemaConformanceTest#contentBlockSamples")
    void reads_back_equal_as_content_block(ContentBlock sample) {
      String json = MAPPER.writeValueAsString(sample);

      ContentBlock read = MAPPER.readValue(json, ContentBlock.class);

      assertThat(read).isEqualTo(sample).isExactlyInstanceOf(sample.getClass());
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.model.SchemaConformanceTest#resourceContentsSamples")
    void reads_back_equal_as_resource_contents(ResourceContents sample) {
      String json = MAPPER.writeValueAsString(sample);

      ResourceContents read = MAPPER.readValue(json, ResourceContents.class);

      assertThat(read).isEqualTo(sample).isExactlyInstanceOf(sample.getClass());
    }

    @Test
    void reads_call_tool_request_params_from_raw_json() {
      String json =
          """
          {"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
           "io.modelcontextprotocol/clientCapabilities":{}},
           "name":"get_weather","arguments":{"city":"Paris"}}
          """;

      CallToolRequestParams params = MAPPER.readValue(json, CallToolRequestParams.class);

      assertThat(params)
          .isEqualTo(
              new CallToolRequestParams(
                  requestMeta(), "get_weather", json("{\"city\":\"Paris\"}"), null, null));
    }
  }
}
