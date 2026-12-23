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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs in its own surefire execution with {@code jakarta.validation-api} off the class path: the
 * annotated types still load (the JVM skips an annotation it cannot find), and their schemas get
 * what {@code @Schema} says but no Jakarta keywords.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WithoutJakartaValidationTest {

  record Annotated(
      @NotBlank @Size(min = 2, max = 9) @Schema(description = "A name", example = "Ann")
          String name,
      @Schema(description = "An age") int age) {}

  static class Tools {
    @ClewTool(description = "Annotated")
    public Annotated annotated(@Schema(description = "The value") Annotated value) {
      return value;
    }

    @ClewTool(description = "Direct")
    public String direct(
        @NotBlank @Size(max = 4) @Schema(description = "A name", example = "Ann") String name) {
      return name;
    }

    @ClewTool(description = "Listed")
    public String listed(@Schema(description = "Names") List<@Size(max = 4) String> names) {
      return "";
    }
  }

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  private static ToolSignature signature() {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals("annotated"))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class);
  }

  @Test
  void the_jakarta_validation_jar_is_really_absent() {
    assertThatThrownBy(() -> Class.forName("jakarta.validation.constraints.NotBlank"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void without_jakarta_validation_only_schema_keywords_are_written() {
    ObjectNode input = generator.inputSchema(signature());
    ObjectNode output = generator.outputSchema(signature()).orElseThrow();
    JsonNode annotated = input.at("/properties/value");

    assertThat(annotated.get("properties"))
        .hasToString(
            "{\"age\":{\"type\":\"integer\",\"description\":\"An age\"},"
                + "\"name\":{\"type\":\"string\",\"description\":\"A name\","
                + "\"examples\":[\"Ann\"]}}");
    assertThat(annotated.get("required")).hasToString("[\"age\",\"name\"]");
    assertThat(output.at("/properties/name/minLength")).isEmpty();
  }

  @Test
  void annotated_tool_parameters_get_no_jakarta_keywords_either() {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals("direct"))
            .findFirst()
            .orElseThrow();
    ObjectNode input = generator.inputSchema(ToolSignature.of(method, Tools.class));

    assertThat(input.at("/properties/name"))
        .hasToString("{\"type\":\"string\",\"description\":\"A name\",\"examples\":[\"Ann\"]}");
  }

  @Test
  void a_constraint_on_a_type_argument_gets_no_keyword_either() {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals("listed"))
            .findFirst()
            .orElseThrow();
    ObjectNode input = generator.inputSchema(ToolSignature.of(method, Tools.class));

    assertThat(input.at("/properties/names/items")).hasToString("{\"type\":\"string\"}");
  }
}
