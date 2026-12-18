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

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class FactoriesTest {

  private static final Annotations ANNOTATIONS = new Annotations(List.of(Role.USER), 0.5, null);
  private static final Map<String, Object> META = Map.of("example.com/k", "v");
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private static void assertValid(Object value) {
    String definition = value.getClass().getSimpleName();
    Schema schema =
        REGISTRY.getSchema(SchemaLocation.of("classpath:mcp/schema.json#/$defs/" + definition));
    String json = MAPPER.writeValueAsString(value);
    assertThat(schema.validate(json, InputFormat.JSON)).as(json).isEmpty();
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
}
