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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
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
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ServerCapabilities;
import org.jwcarman.clew.model.tool.CallToolResult;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class FactoriesTest {

  private static final Annotations ANNOTATIONS = new Annotations(List.of(Role.USER), 0.5, null);
  private static final Map<String, Object> META = Map.of("example.com/k", "v");
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static void assertValid(Object value) {
    String definition = value.getClass().getSimpleName();
    String json = MAPPER.writeValueAsString(value);
    assertThat(SpecSchema.definition(definition).validate(json, InputFormat.JSON))
        .as(json)
        .isEmpty();
  }

  @Nested
  class Content_blocks {

    @Test
    void text_content_of_text_has_only_the_text() {
      TextContent text = TextContent.of("hello");

      assertThat(text).isEqualTo(new TextContent("hello", null, null));
      assertValid(text);
    }

    @Test
    void image_content_of_data_and_mime_type() {
      ImageContent image = ImageContent.of("aGk=", "image/png");

      assertThat(image).isEqualTo(new ImageContent("aGk=", "image/png", null, null));
      assertValid(image);
    }

    @Test
    void audio_content_of_data_and_mime_type() {
      AudioContent audio = AudioContent.of("aGk=", "audio/wav");

      assertThat(audio).isEqualTo(new AudioContent("aGk=", "audio/wav", null, null));
      assertValid(audio);
    }

    @Test
    void embedded_resource_of_text_contents() {
      TextResourceContents contents = TextResourceContents.of("test://a", "body");

      EmbeddedResource resource = EmbeddedResource.of(contents);

      assertThat(resource).isEqualTo(new EmbeddedResource(contents, null, null));
      assertValid(resource);
    }

    @Test
    void embedded_resource_of_blob_contents() {
      BlobResourceContents contents = BlobResourceContents.of("test://b", "aGk=");

      assertValid(EmbeddedResource.of(contents));
    }

    @Test
    void with_annotations_and_with_meta_return_copies() {
      TextContent plain = TextContent.of("hello");

      TextContent decorated = plain.withAnnotations(ANNOTATIONS).withMeta(META);

      assertThat(decorated).isEqualTo(new TextContent("hello", ANNOTATIONS, META));
      assertThat(plain).isEqualTo(new TextContent("hello", null, null));
      assertValid(decorated);
    }

    @Test
    void image_withers_keep_the_data_and_mime_type() {
      ImageContent image = ImageContent.of("aGk=", "image/png").withAnnotations(ANNOTATIONS);

      assertThat(image.withMeta(META))
          .isEqualTo(new ImageContent("aGk=", "image/png", ANNOTATIONS, META));
      assertValid(image.withMeta(META));
    }

    @Test
    void audio_withers_keep_the_data_and_mime_type() {
      AudioContent audio = AudioContent.of("aGk=", "audio/wav").withAnnotations(ANNOTATIONS);

      assertThat(audio.withMeta(META))
          .isEqualTo(new AudioContent("aGk=", "audio/wav", ANNOTATIONS, META));
      assertValid(audio.withMeta(META));
    }

    @Test
    void embedded_resource_withers_keep_the_resource() {
      TextResourceContents contents = TextResourceContents.of("test://a", "body");

      EmbeddedResource resource =
          EmbeddedResource.of(contents).withAnnotations(ANNOTATIONS).withMeta(META);

      assertThat(resource).isEqualTo(new EmbeddedResource(contents, ANNOTATIONS, META));
      assertValid(resource);
    }
  }

  @Nested
  class Resource_contents {

    @Test
    void text_contents_of_uri_and_text_has_no_mime_type() {
      TextResourceContents contents = TextResourceContents.of("test://a", "body");

      assertThat(contents).isEqualTo(new TextResourceContents("test://a", null, "body", null));
    }

    @Test
    void text_contents_with_mime_type_and_meta_return_copies() {
      TextResourceContents plain = TextResourceContents.of("test://a", "body");

      TextResourceContents typed = plain.withMimeType("text/plain").withMeta(META);

      assertThat(typed).isEqualTo(new TextResourceContents("test://a", "text/plain", "body", META));
      assertThat(plain.mimeType()).isNull();
      assertValid(typed);
    }

    @Test
    void blob_contents_of_uri_and_blob_has_no_mime_type() {
      BlobResourceContents contents = BlobResourceContents.of("test://b", "aGk=");

      assertThat(contents).isEqualTo(new BlobResourceContents("test://b", null, "aGk=", null));
    }

    @Test
    void blob_contents_with_mime_type_and_meta_return_copies() {
      BlobResourceContents plain = BlobResourceContents.of("test://b", "aGk=");

      BlobResourceContents typed = plain.withMimeType("image/png").withMeta(META);

      assertThat(typed).isEqualTo(new BlobResourceContents("test://b", "image/png", "aGk=", META));
      assertThat(plain.mimeType()).isNull();
      assertValid(typed);
    }
  }

  @Nested
  class Call_tool_results {

    @Test
    void of_varargs_is_a_complete_result_with_that_content() {
      CallToolResult result = CallToolResult.of(TextContent.of("a"), TextContent.of("b"));

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.content()).containsExactly(TextContent.of("a"), TextContent.of("b"));
      assertThat(result.isError()).isNull();
      assertThat(result.structuredContent()).isNull();
      assertValid(result);
    }

    @Test
    void of_a_list_is_a_complete_result_with_that_content() {
      List<ContentBlock> content = List.of(TextContent.of("a"));

      CallToolResult result = CallToolResult.of(content);

      assertThat(result.resultType()).isEqualTo("complete");
      assertThat(result.content()).isEqualTo(content);
      assertValid(result);
    }

    @Test
    void error_is_a_complete_result_flagged_as_an_error() {
      CallToolResult result = CallToolResult.error(TextContent.of("failed"));

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.isError()).isTrue();
      assertThat(result.content()).containsExactly(TextContent.of("failed"));
      assertValid(result);
    }

    @Test
    void with_structured_content_and_with_meta_return_complete_copies() {
      Map<String, Object> structured = Map.of("total", 3);
      CallToolResult plain = CallToolResult.of(TextContent.of("{\"total\":3}"));

      CallToolResult result = plain.withStructuredContent(structured).withMeta(META);

      assertThat(result)
          .isEqualTo(
              new CallToolResult(META, ResultType.COMPLETE, plain.content(), structured, null));
      assertThat(plain.structuredContent()).isNull();
      assertValid(result);
    }

    @Test
    void withers_keep_the_error_flag() {
      CallToolResult result =
          CallToolResult.error(TextContent.of("failed")).withStructuredContent(Map.of("x", 1));

      assertThat(result.isError()).isTrue();
      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
    }

    @Test
    void error_of_a_list_is_flagged_as_an_error() {
      List<ContentBlock> content = List.of(TextContent.of("failed"));

      assertThat(CallToolResult.error(content).isError()).isTrue();
    }
  }

  @Nested
  class Prompt_messages {

    @Test
    void prompt_message_of_role_and_content() {
      PromptMessage message = PromptMessage.of(Role.USER, TextContent.of("hi"));

      assertThat(message).isEqualTo(new PromptMessage(Role.USER, TextContent.of("hi")));
      assertValid(message);
    }
  }

  @Nested
  class Get_prompt_results {

    private static final PromptMessage HI = PromptMessage.of(Role.USER, TextContent.of("hi"));
    private static final PromptMessage HELLO =
        PromptMessage.of(Role.ASSISTANT, TextContent.of("hello"));

    @Test
    void get_prompt_result_of_sets_result_type_complete() {
      GetPromptResult result = GetPromptResult.of(HI, HELLO);

      assertThat(result)
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, null, List.of(HI, HELLO)));
      assertValid(result);
    }

    @Test
    void get_prompt_result_of_a_list_sets_result_type_complete() {
      GetPromptResult result = GetPromptResult.of(List.of(HI));

      assertThat(result)
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, null, List.of(HI)));
      assertValid(result);
    }

    @Test
    void with_description_returns_a_copy() {
      GetPromptResult plain = GetPromptResult.of(HI);

      GetPromptResult described = plain.withDescription("A greeting");

      assertThat(described)
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, "A greeting", List.of(HI)));
      assertThat(plain.description()).isNull();
      assertValid(described);
    }

    @Test
    void with_meta_returns_a_copy() {
      GetPromptResult plain = GetPromptResult.of(HI).withDescription("A greeting");

      GetPromptResult result = plain.withMeta(META);

      assertThat(result)
          .isEqualTo(new GetPromptResult(META, ResultType.COMPLETE, "A greeting", List.of(HI)));
      assertThat(plain.meta()).isNull();
      assertValid(result);
    }
  }

  @Nested
  class Read_resource_results {

    private static final TextResourceContents TEXT = TextResourceContents.of("test://a", "body");
    private static final BlobResourceContents BLOB = BlobResourceContents.of("test://b", "aGk=");

    @Test
    void read_resource_result_defaults() {
      ReadResourceResult result = ReadResourceResult.of(TEXT, BLOB);

      assertThat(result)
          .isEqualTo(
              new ReadResourceResult(
                  null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, List.of(TEXT, BLOB)));
      assertValid(result);
    }

    @Test
    void read_resource_result_of_a_list_has_the_same_defaults() {
      List<TextResourceContents> contents = List.of(TEXT);

      ReadResourceResult result = ReadResourceResult.of(contents);

      assertThat(result)
          .isEqualTo(
              new ReadResourceResult(
                  null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, List.of(TEXT)));
      assertValid(result);
    }

    @Test
    void with_ttl_ms_returns_a_copy() {
      ReadResourceResult plain = ReadResourceResult.of(TEXT);

      ReadResourceResult result = plain.withTtlMs(60_000L);

      assertThat(result.ttlMs()).isEqualTo(60_000L);
      assertThat(plain.ttlMs()).isZero();
      assertValid(result);
    }

    @Test
    void with_cache_scope_returns_a_copy() {
      ReadResourceResult plain = ReadResourceResult.of(TEXT);

      ReadResourceResult result = plain.withCacheScope(CacheScope.PUBLIC);

      assertThat(result.cacheScope()).isEqualTo(CacheScope.PUBLIC);
      assertThat(plain.cacheScope()).isEqualTo(CacheScope.PRIVATE);
      assertValid(result);
    }

    @Test
    void with_meta_returns_a_copy_keeping_the_other_fields() {
      ReadResourceResult plain =
          ReadResourceResult.of(TEXT).withTtlMs(5L).withCacheScope(CacheScope.PUBLIC);

      ReadResourceResult result = plain.withMeta(META);

      assertThat(result)
          .isEqualTo(
              new ReadResourceResult(
                  META, ResultType.COMPLETE, 5L, CacheScope.PUBLIC, List.of(TEXT)));
      assertThat(plain.meta()).isNull();
      assertValid(result);
    }
  }

  @Nested
  class Complete_results {

    @Test
    void complete_result_of_values_sets_result_type_complete() {
      CompleteResult result = CompleteResult.of(List.of("alpha", "beta"));

      assertThat(result)
          .isEqualTo(
              new CompleteResult(
                  null,
                  ResultType.COMPLETE,
                  new CompleteResult.Completion(List.of("alpha", "beta"), null, null)));
      assertValid(result);
    }

    @Test
    void complete_result_withers_return_copies() {
      CompleteResult plain = CompleteResult.of(List.of("alpha"));

      CompleteResult result = plain.withTotal(150).withHasMore(true).withMeta(META);

      assertThat(result)
          .isEqualTo(
              new CompleteResult(
                  META,
                  ResultType.COMPLETE,
                  new CompleteResult.Completion(List.of("alpha"), 150, true)));
      assertThat(plain)
          .isEqualTo(
              new CompleteResult(
                  null,
                  ResultType.COMPLETE,
                  new CompleteResult.Completion(List.of("alpha"), null, null)));
      assertValid(plain.withTotal(1));
      assertValid(plain.withHasMore(false));
      assertValid(result);
    }
  }

  @Nested
  class Resource_links {

    private static final Icon ICON = new Icon("https://example.com/icon.png", null, null, null);

    @Test
    void resource_link_of_takes_uri_then_name() {
      ResourceLink link = ResourceLink.of("file:///README.md", "readme");

      assertThat(link)
          .isEqualTo(
              new ResourceLink(
                  "file:///README.md", "readme", null, null, null, null, null, null, null));
      assertValid(link);
    }

    @Test
    void each_wither_validates_and_leaves_the_original_alone() {
      ResourceLink plain = ResourceLink.of("file:///README.md", "readme");

      assertValid(plain.withTitle("README"));
      assertValid(plain.withDescription("The readme"));
      assertValid(plain.withMimeType("text/markdown"));
      assertValid(plain.withAnnotations(ANNOTATIONS));
      assertValid(plain.withSize(1024L));
      assertValid(plain.withIcons(List.of(ICON)));
      assertValid(plain.withMeta(META));
      assertThat(plain)
          .isEqualTo(
              new ResourceLink(
                  "file:///README.md", "readme", null, null, null, null, null, null, null));
    }

    @Test
    void withers_set_every_optional_field() {
      ResourceLink link =
          ResourceLink.of("file:///README.md", "readme")
              .withTitle("README")
              .withDescription("The readme")
              .withMimeType("text/markdown")
              .withAnnotations(ANNOTATIONS)
              .withSize(1024L)
              .withIcons(List.of(ICON))
              .withMeta(META);

      assertThat(link)
          .isEqualTo(
              new ResourceLink(
                  "file:///README.md",
                  "readme",
                  "README",
                  "The readme",
                  "text/markdown",
                  ANNOTATIONS,
                  1024L,
                  List.of(ICON),
                  META));
      assertValid(link);
    }
  }

  @Nested
  class Server_capabilities {

    @Test
    void completions_of_is_an_empty_object() {
      ServerCapabilities capabilities =
          new ServerCapabilities(null, ServerCapabilities.Completions.of(), null, null, null, null);

      assertThat(MAPPER.writeValueAsString(capabilities)).isEqualTo("{\"completions\":{}}");
      assertValid(capabilities);
    }
  }

  @Nested
  class Input_required {

    private final ElicitRequest request =
        ElicitRequest.of(
            ElicitRequestFormParams.of("Name?", Map.of("type", "object", "properties", Map.of())));

    @Test
    void input_required_result_rejects_neither_requests_nor_state() {
      assertThatThrownBy(() -> new InputRequiredResult(null, ResultType.INPUT_REQUIRED, null, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("inputRequests");
    }

    @Test
    void input_required_result_keeps_request_order() {
      Map<String, ElicitRequest> requests = new LinkedHashMap<>();
      requests.put("z", request);
      requests.put("a", request);
      requests.put("m", request);

      InputRequiredResult result = InputRequiredResult.of(requests, "state");

      assertThat(result.inputRequests().keySet()).containsExactly("z", "a", "m");
      assertThat(result.resultType()).isEqualTo(ResultType.INPUT_REQUIRED);
      assertValid(result);
    }

    @Test
    void input_required_result_of_requires_the_requests() {
      assertThatThrownBy(() -> InputRequiredResult.of(null, "state"))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("inputRequests");
    }

    @Test
    void input_required_result_of_requires_the_state() {
      Map<String, ElicitRequest> requests = Map.of("k", request);

      assertThatThrownBy(() -> InputRequiredResult.of(requests, null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("requestState");
    }

    @Test
    void input_required_result_with_meta_keeps_the_rest() {
      InputRequiredResult result = InputRequiredResult.of(Map.of("k", request), "s").withMeta(META);

      assertThat(result.meta()).isEqualTo(META);
      assertThat(result.requestState()).isEqualTo("s");
      assertValid(result);
    }

    @Test
    void elicit_request_of_sets_the_method() {
      assertThat(request.method()).isEqualTo("elicitation/create");
      assertValid(request);
    }

    @Test
    void elicit_request_form_params_with_meta_sets_only_the_meta() {
      ElicitRequestFormParams params =
          ElicitRequestFormParams.of("Name?", Map.of("type", "object")).withMeta(META);

      assertThat(params.meta()).isEqualTo(META);
      assertThat(params.message()).isEqualTo("Name?");
    }
  }
}
