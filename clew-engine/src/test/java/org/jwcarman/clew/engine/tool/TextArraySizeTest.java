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
package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.tool.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code @Size} on a {@code byte[]} or {@code char[]}, which the mapper writes as one string. */
class TextArraySizeTest {

  record Data(
      @Schema(description = "d") @Size(min = 4, max = 5) byte[] bytes,
      @Schema(description = "d") @Size(min = 4, max = 6) byte[] whole,
      @Schema(description = "d") byte @Size(min = 4, max = 5) [] brackets,
      @Schema(description = "d") Optional<byte @Size(min = 4, max = 5) []> optional,
      @Schema(description = "d") List<byte @Size(min = 4, max = 5) []> list,
      @Schema(description = "d") @NotEmpty byte[] notEmpty,
      @Schema(description = "d") @Size(max = Integer.MAX_VALUE - 1) byte[] huge,
      @Schema(description = "d") @Size(min = 4, max = 5) char[] chars,
      @Schema(description = "d") @NotEmpty char[] notEmptyChars,
      @Schema(description = "d") byte[] plain) {}

  static class Tools {
    @ClewTool(description = "Component")
    public Data component(@Schema(description = "d") Data value) {
      return value;
    }

    @ClewTool(description = "Parameters")
    public String parameters(
        @Schema(description = "d") @Size(min = 4, max = 5) byte[] bytes,
        @Schema(description = "d") @Size(min = 4, max = 6) byte[] whole,
        @Schema(description = "d") byte @Size(min = 4, max = 5) [] brackets,
        @Schema(description = "d") Optional<byte @Size(min = 4, max = 5) []> optional,
        @Schema(description = "d") List<byte @Size(min = 4, max = 5) []> list,
        @Schema(description = "d") @NotEmpty byte[] notEmpty,
        @Schema(description = "d") @Size(max = Integer.MAX_VALUE - 1) byte[] huge,
        @Schema(description = "d") @Size(min = 4, max = 5) char[] chars,
        @Schema(description = "d") @NotEmpty char[] notEmptyChars,
        @Schema(description = "d") byte[] plain) {
      return "";
    }
  }

  private final JsonMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  private static ToolSignature signature(String name) {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class);
  }

  private JsonNode parameter(String name) {
    return generator.inputSchema(signature("parameters")).at("/properties/" + name);
  }

  private JsonNode component(String name) {
    return generator.inputSchema(signature("component")).at("/properties/value/properties/" + name);
  }

  /** Four bytes take 6 characters with no padding, and five take 8 with it. */
  @ParameterizedTest
  @CsvSource({
    "bytes, '', 6, 8",
    "whole, '', 6, 8",
    "brackets, '', 6, 8",
    "optional, '', 6, 8",
    "list, /items, 6, 8",
    "notEmpty, '', 2, ",
    "huge, '', , ",
    "chars, '', 4, 5",
    "notEmptyChars, '', 1, ",
    "plain, '', , ",
  })
  void limits_the_characters_of_the_string(
      String name, String pointer, Integer minimum, Integer maximum) {
    for (JsonNode schema : List.of(parameter(name).at(pointer), component(name).at(pointer))) {
      assertThat(length(schema, "minLength")).as("%s", schema).isEqualTo(minimum);
      assertThat(length(schema, "maxLength")).as("%s", schema).isEqualTo(maximum);
      assertThat(schema.has("minItems")).as("%s", schema).isFalse();
      assertThat(schema.has("maxItems")).as("%s", schema).isFalse();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {4, 5})
  void admits_every_allowed_number_of_bytes(int count) {
    int written = mapper.writeValueAsString(new byte[count]).length() - 2;

    assertThat(written)
        .isBetween(
            length(parameter("bytes"), "minLength"), length(parameter("bytes"), "maxLength"));
  }

  @Test
  void says_the_same_on_a_parameter_a_component_and_a_result() {
    JsonNode result = generator.outputSchema(signature("component")).orElseThrow();

    assertThat(component("bytes")).isEqualTo(parameter("bytes"));
    assertThat(result.at("/properties/bytes")).isEqualTo(parameter("bytes"));
  }

  private static Integer length(JsonNode schema, String keyword) {
    return schema.has(keyword) ? schema.get(keyword).asInt() : null;
  }
}
