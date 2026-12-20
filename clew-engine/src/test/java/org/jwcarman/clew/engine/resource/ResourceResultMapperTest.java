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
package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceResultMapperTest {

  private static final String URI = "test://doc";

  private final JsonMapper json = JsonMapper.builder().build();
  private final ResourceResultMapper mapper = new ResourceResultMapper(json);

  private JsonNode tree(Object value) {
    return json.valueToTree(value);
  }

  @Nested
  class A_read_resource_result {

    @Test
    void passes_through_with_the_same_json() {
      ReadResourceResult result =
          ReadResourceResult.of(TextResourceContents.of("test://other", "own"))
              .withTtlMs(500)
              .withMeta(Map.of("k", "v"));

      assertThat(tree(mapper.map(result, URI, "text/plain"))).isEqualTo(tree(result));
    }

    @Test
    void with_a_null_result_type_becomes_complete() {
      List<ResourceContents> contents = List.of(TextResourceContents.of(URI, "own"));
      ReadResourceResult result =
          new ReadResourceResult(null, null, 10L, CacheScope.PUBLIC, contents);

      assertThat(mapper.map(result, URI, null))
          .isEqualTo(
              new ReadResourceResult(null, ResultType.COMPLETE, 10L, CacheScope.PUBLIC, contents));
    }
  }

  @Nested
  class Contents {

    @Test
    void one_contents_is_wrapped() {
      ResourceContents contents = BlobResourceContents.of(URI, "AAE=");

      assertThat(mapper.map(contents, URI, "text/plain"))
          .isEqualTo(ReadResourceResult.of(contents));
    }

    @Test
    void a_list_of_contents_is_wrapped() {
      List<ResourceContents> contents =
          List.of(TextResourceContents.of(URI, "a"), TextResourceContents.of(URI + "/b", "b"));

      assertThat(mapper.map(contents, URI, null)).isEqualTo(ReadResourceResult.of(contents));
    }
  }

  @Nested
  class Text {

    @Test
    void a_string_is_text_contents_with_the_mime_type() {
      assertThat(mapper.map("hello", URI, "text/plain"))
          .isEqualTo(
              ReadResourceResult.of(
                  TextResourceContents.of(URI, "hello").withMimeType("text/plain")));
    }

    @Test
    void a_string_without_a_mime_type_has_none() {
      assertThat(mapper.map("hello", URI, null))
          .isEqualTo(ReadResourceResult.of(TextResourceContents.of(URI, "hello")));
    }
  }

  @Nested
  class Bytes {

    @Test
    void bytes_are_a_base64_blob_with_the_mime_type() {
      byte[] bytes = "\u0000ÿpng".getBytes(StandardCharsets.ISO_8859_1);

      assertThat(mapper.map(bytes, URI, "image/png"))
          .isEqualTo(
              ReadResourceResult.of(
                  BlobResourceContents.of(URI, Base64.getEncoder().encodeToString(bytes))
                      .withMimeType("image/png")));
    }

    @Test
    void bytes_without_a_mime_type_have_none() {
      assertThat(mapper.map(new byte[] {1, 2}, URI, null))
          .isEqualTo(ReadResourceResult.of(BlobResourceContents.of(URI, "AQI=")));
    }
  }

  @Test
  void a_list_holding_a_value_that_is_not_contents_is_rejected() {
    List<String> notContents = List.of("not contents");

    assertThatThrownBy(() -> mapper.map(notContents, URI, null))
        .isInstanceOf(ClassCastException.class);
  }

  @Test
  void an_unsupported_value_is_rejected_naming_its_type() {
    TextContent content = TextContent.of("x");

    assertThatThrownBy(() -> mapper.map(content, URI, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(TextContent.class.getName());
  }

  /** A user value with a camelCase component. */
  record Origin(String sourceSystem) {}

  @Nested
  class User_values {

    private final JsonMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    @Test
    void meta_in_the_result_and_its_contents_is_written_by_the_binding_mapper() {
      var result =
          ReadResourceResult.of(
                  BlobResourceContents.of("files://a", "AAAA")
                      .withMeta(Map.of("origin", new Origin("disk"))))
              .withMeta(Map.of("origin", new Origin("store")));

      JsonNode wire = tree(new ResourceResultMapper(snakeCase).map(result, "files://a", null));

      assertThat(wire.at("/_meta/origin/source_system").asString()).isEqualTo("store");
      assertThat(wire.at("/contents/0/_meta/origin/source_system").asString()).isEqualTo("disk");
      assertThat(wire.has("cacheScope")).isTrue();
    }
  }

  @Nested
  class A_result_with_absent_contents {

    @Test
    void keeps_them_absent_for_the_result_check_to_reject() {
      ReadResourceResult result = new ReadResourceResult(null, null, 10L, CacheScope.PUBLIC, null);

      assertThat(mapper.map(result, URI, "text/plain").contents()).isNull();
    }
  }
}
