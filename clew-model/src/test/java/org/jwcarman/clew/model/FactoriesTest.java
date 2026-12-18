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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class FactoriesTest {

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
      TextResourceContents contents = TextResourceContents.of("test://a", "text/plain", "body");

      EmbeddedResource resource = EmbeddedResource.of(contents);

      assertThat(contents)
          .isEqualTo(new TextResourceContents("test://a", "text/plain", "body", null));
      assertThat(resource).isEqualTo(new EmbeddedResource(contents, null, null));
      assertValid(resource);
    }

    @Test
    void embedded_resource_of_blob_contents() {
      BlobResourceContents contents = BlobResourceContents.of("test://b", "image/png", "aGk=");

      assertThat(contents)
          .isEqualTo(new BlobResourceContents("test://b", "image/png", "aGk=", null));
      assertValid(EmbeddedResource.of(contents));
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
    void error_of_a_list_is_flagged_as_an_error() {
      List<ContentBlock> content = List.of(TextContent.of("failed"));

      assertThat(CallToolResult.error(content).isError()).isTrue();
    }
  }
}
