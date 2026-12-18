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

import java.lang.reflect.Method;
import java.util.Optional;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RegisteredToolTest {

  public static class Tools {
    @ClewTool
    public String greet(String name) {
      return "Hello, " + name;
    }

    @ClewTool
    public String register(
        String name,
        Optional<String> email,
        @ClewParam(header = "Region") String region,
        ClewContext ctx) {
      return name + email + region + ctx;
    }
  }

  /** A schema that agrees with {@code register}, with {@code extra} spliced into its root. */
  private static final String AGREEING =
      """
      {"type": "object",
       "properties": {"name": {"type": "string"}, "email": {"type": "string"},
                      "region": {"type": "string", "x-mcp-header": "Region"}},
       "required": ["name", "region"]%s}\
      """;

  private final ObjectMapper json = JsonMapper.builder().build();

  @Nested
  class Creation {

    @Test
    void of_derives_schemas_and_invoker_from_the_one_signature() throws Exception {
      Method greet = Tools.class.getMethod("greet", String.class);
      ToolSignature sig = ToolSignature.of(greet, Tools.class);
      ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);

      RegisteredTool tool = RegisteredTool.of(sig, schemas, new Tools(), json);

      assertThat(tool.signature()).isSameAs(sig);
      assertThat(tool.inputSchema()).isEqualTo(schemas.inputSchema(sig));
      assertThat(tool.outputSchema()).isEqualTo(schemas.outputSchema(sig).orElse(null));
      assertThat(tool.invoker().invoke(json.readTree("{\"name\":\"Ada\"}"), null))
          .isEqualTo("Hello, Ada");
    }
  }

  @Nested
  class With_input_schema {

    private RegisteredTool register() throws Exception {
      Method method =
          Tools.class.getMethod(
              "register", String.class, Optional.class, String.class, ClewContext.class);
      ToolSignature sig = ToolSignature.of(method, Tools.class);
      return RegisteredTool.of(sig, new ToolSchemaGenerator(json), new Tools(), json);
    }

    private ObjectNode schema(String text) {
      return (ObjectNode) json.readTree(text);
    }

    @Test
    void replaces_the_input_schema_and_keeps_everything_else() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(", \"additionalProperties\": false"));

      RegisteredTool replaced = tool.withInputSchema(supplied);

      assertThat(replaced.inputSchema()).isEqualTo(supplied).isNotSameAs(supplied);
      assertThat(replaced.signature()).isSameAs(tool.signature());
      assertThat(replaced.outputSchema()).isEqualTo(tool.outputSchema());
      assertThat(replaced.invoker()).isSameAs(tool.invoker());
      assertThat(tool.inputSchema()).isNotEqualTo(supplied);
    }

    @Test
    void property_types_are_not_cross_checked() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted("").replace("\"string\"", "\"integer\""));

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @Test
    void an_optional_argument_may_be_required_by_the_schema() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied =
          schema(AGREEING.formatted("").replace("[\"name\", ", "[\"email\", \"name\", "));

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @Test
    void a_root_that_is_not_an_object_schema_fails_naming_the_tool() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted("").replace("\"object\"", "\"array\""));

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining(Tools.class.getName() + ".register")
          .hasMessageContaining("\"type\": \"object\"");
    }

    @Test
    void a_parameter_absent_from_properties_fails_naming_it() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      ((ObjectNode) supplied.get("properties")).remove("email");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'email'")
          .hasMessageContaining("properties");
    }

    @Test
    void a_property_that_is_not_a_parameter_fails_naming_it() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      ((ObjectNode) supplied.get("properties")).putObject("phone").put("type", "string");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'phone'")
          .hasMessageContaining("no parameter");
    }

    @Test
    void missing_properties_fail() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema("{\"type\": \"object\"}");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("properties");
    }

    @Test
    void a_required_parameter_absent_from_required_fails_naming_it() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied =
          schema(AGREEING.formatted("").replace("\"name\", \"region\"", "\"name\""));

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'region'")
          .hasMessageContaining("required");
    }

    @Test
    void a_header_parameter_without_its_x_mcp_header_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      ((ObjectNode) supplied.at("/properties/region")).remove("x-mcp-header");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'region'")
          .hasMessageContaining("\"x-mcp-header\": \"Region\"");
    }

    @Test
    void an_x_mcp_header_without_a_header_parameter_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      ((ObjectNode) supplied.at("/properties/name")).put("x-mcp-header", "Name");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'name'")
          .hasMessageContaining("@ClewParam(header");
    }
  }
}
