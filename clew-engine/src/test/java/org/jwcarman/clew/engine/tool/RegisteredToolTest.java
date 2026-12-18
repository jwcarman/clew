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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RegisteredToolTest {

  private static final String REGION_HEADER = "\"x-mcp-header\": \"Region\"";
  private static final String PROPERTIES = "properties";
  private static final String OBJECT = "object";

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

    @ClewTool
    public String typed(
        @ClewParam(header = "Region") String region,
        @ClewParam(header = "Sky") Sky sky,
        @ClewParam(header = "Id") UUID id,
        @ClewParam(header = "Count") long count,
        @ClewParam(header = "Limit") Optional<Integer> limit,
        @ClewParam(header = "Big") BigInteger big,
        @ClewParam(header = "Flag") Boolean flag,
        @ClewParam(header = "Quiet") Optional<Boolean> quiet,
        @ClewParam(header = "Size") int size,
        @ClewParam(header = "On") boolean on,
        @ClewParam(header = "Mood") Optional<Sky> mood,
        @ClewParam(header = "Trace") Optional<UUID> trace) {
      return region + sky + id + count + limit + big + flag + quiet + size + on + mood + trace;
    }

    @ClewTool
    public String recordHeader(@ClewParam(header = "Item") Item item) {
      return String.valueOf(item);
    }

    @ClewTool
    public String tagged(@ClewParam(header = "Tags") List<String> tags) {
      return String.valueOf(tags);
    }

    @ClewTool
    public String ratio(@ClewParam(header = "Ratio") double ratio) {
      return String.valueOf(ratio);
    }

    @ClewTool
    @ClewTask(required = true, onTakeover = TakeoverPolicy.FAIL)
    public String longRunning(@ClewParam(header = "Region") String region, ClewContext ctx) {
      return region + ctx;
    }
  }

  record Item(String sku) {}

  /** A record the mapper builds through a factory that leaves a component out. */
  record Partial(String name, int age) {
    @JsonCreator
    static Partial of(@JsonProperty("name") String name) {
      return new Partial(name, 0);
    }
  }

  /** A full factory with boxed types instead of the components' own. */
  record Boxed(String name, int age) {
    @JsonCreator
    static Boxed of(@JsonProperty("name") String name, @JsonProperty("age") Integer age) {
      return new Boxed(name, age);
    }
  }

  /** A compact canonical constructor. */
  record Checked(String name) {
    Checked {
      Objects.requireNonNull(name);
    }
  }

  /** A generic record. */
  record Box<T>(T value) {}

  /** A record that ignores a component. */
  record Ignoring(String name, @JsonIgnore Optional<String> note) {}

  public static class RecordTools {
    @ClewTool
    public String boxed(Boxed who) {
      return String.valueOf(who);
    }

    @ClewTool
    public String checked(Checked who) {
      return String.valueOf(who);
    }

    @ClewTool
    public String generic(Box<String> box) {
      return String.valueOf(box);
    }

    @ClewTool
    public String ignoring(Ignoring who) {
      return String.valueOf(who);
    }

    @ClewTool
    public String notARecord(String label, List<Partial> many) {
      return label + many;
    }

    @ClewTool
    public String plain(Item item) {
      return String.valueOf(item);
    }

    @ClewTool
    public String partial(String label, Partial who) {
      return label + who;
    }

    @ClewTool
    public String maybePartial(Optional<Partial> who) {
      return String.valueOf(who);
    }
  }

  enum Sky {
    CLEAR,
    CLOUDY
  }

  /** Each argument of {@code typed} with the schema type that suits its Java type. */
  private static final Map<String, String> SUITED =
      new LinkedHashMap<>(
          Map.ofEntries(
              Map.entry("region", "string"),
              Map.entry("sky", "string"),
              Map.entry("id", "string"),
              Map.entry("count", "integer"),
              Map.entry("limit", "integer"),
              Map.entry("big", "integer"),
              Map.entry("flag", "boolean"),
              Map.entry("quiet", "boolean"),
              Map.entry("size", "integer"),
              Map.entry("on", "boolean"),
              Map.entry("mood", "string"),
              Map.entry("trace", "string")));

  /** The arguments of {@code typed} that are optional. */
  private static final Set<String> OPTIONAL = Set.of("limit", "quiet", "mood", "trace");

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
  class Record_arguments {

    private RegisteredTool build(String method, Class<?>... types) throws Exception {
      Method m = RecordTools.class.getMethod(method, types);
      ToolSignature sig = ToolSignature.of(m, RecordTools.class);
      return RegisteredTool.of(sig, new ToolSchemaGenerator(json), new RecordTools(), json);
    }

    @Test
    void a_record_built_through_its_canonical_constructor_is_accepted() throws Exception {
      assertThat(build("plain", Item.class).signature().name()).isEqualTo("plain");
    }

    @Test
    void a_record_argument_built_through_a_non_canonical_creator_is_rejected_at_startup() {
      assertThatThrownBy(() -> build("partial", String.class, Partial.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RecordTools.class.getName() + ".partial")
          .hasMessageContaining("'who'")
          .hasMessageContaining("age")
          .hasMessageContaining("make it take every component");
    }

    @Test
    void a_tool_with_a_custom_input_schema_is_not_checked() throws Exception {
      Method m = RecordTools.class.getMethod("partial", String.class, Partial.class);
      ToolSignature sig = ToolSignature.of(m, RecordTools.class);

      RegisteredTool tool =
          RegisteredTool.of(sig, new ToolSchemaGenerator(json), new RecordTools(), json, true);

      assertThat(tool.signature().name()).isEqualTo("partial");
    }

    @Test
    void a_full_creator_with_boxed_types_is_accepted() throws Exception {
      assertThat(build("boxed", Boxed.class).signature().name()).isEqualTo("boxed");
    }

    @Test
    void a_compact_canonical_constructor_is_accepted() throws Exception {
      assertThat(build("checked", Checked.class).signature().name()).isEqualTo("checked");
    }

    @Test
    void a_generic_record_is_accepted() throws Exception {
      assertThat(build("generic", Box.class).signature().name()).isEqualTo("generic");
    }

    @Test
    void an_ignored_component_need_not_be_supplied() throws Exception {
      assertThat(build("ignoring", Ignoring.class).signature().name()).isEqualTo("ignoring");
    }

    @Test
    void arguments_that_are_not_records_are_ignored() throws Exception {
      assertThat(build("notARecord", String.class, List.class).signature().name())
          .isEqualTo("not-a-record");
    }

    @Test
    void an_optional_record_argument_is_held_to_the_same_rule() {
      assertThatThrownBy(() -> build("maybePartial", Optional.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'who'");
    }
  }

  @Nested
  class Task_options {

    private RegisteredTool longRunning() throws Exception {
      Method method = Tools.class.getMethod("longRunning", String.class, ClewContext.class);
      return RegisteredTool.of(
          ToolSignature.of(method, Tools.class), new ToolSchemaGenerator(json), new Tools(), json);
    }

    private ClewTask options() throws Exception {
      return Tools.class
          .getMethod("longRunning", String.class, ClewContext.class)
          .getAnnotation(ClewTask.class);
    }

    @Test
    void a_tool_is_not_a_task_tool_by_default() throws Exception {
      RegisteredTool tool = longRunning();

      assertThat(tool.task()).isNull();
      assertThat(tool.taskOptions()).isEmpty();
    }

    @Test
    void with_task_gives_a_task_tool_and_leaves_the_original_alone() throws Exception {
      RegisteredTool tool = longRunning();
      ClewTask options = options();

      RegisteredTool task = tool.withTask(options);

      assertThat(task.taskOptions()).containsSame(options);
      assertThat(task.signature()).isSameAs(tool.signature());
      assertThat(task.inputSchema()).isSameAs(tool.inputSchema());
      assertThat(task.invoker()).isSameAs(tool.invoker());
      assertThat(tool.taskOptions()).isEmpty();
    }

    @Test
    void with_task_needs_options() throws Exception {
      RegisteredTool tool = longRunning();

      assertThatThrownBy(() -> tool.withTask(null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("options");
    }

    @Test
    void a_supplied_input_schema_keeps_the_task_options() throws Exception {
      RegisteredTool task = longRunning().withTask(options());
      ObjectNode supplied =
          json.readValue(
              "{\"type\":\"object\",\"properties\":{\"region\":"
                  + "{\"type\":\"string\",\"x-mcp-header\":\"Region\"}},"
                  + "\"required\":[\"region\"]}",
              ObjectNode.class);

      assertThat(task.withInputSchema(supplied).taskOptions()).containsSame(options());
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
      return json.readValue(text, ObjectNode.class);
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
    void the_types_of_properties_without_a_header_are_not_cross_checked() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied =
          schema(
              AGREEING
                  .formatted("")
                  .replace(
                      "\"name\": {\"type\": \"string\"}", "\"name\": {\"type\": \"integer\"}"));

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
    void a_root_without_a_type_fails_naming_the_tool() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.remove("type");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("\"type\": \"object\"");
    }

    @Test
    void a_root_type_that_is_not_text_fails_naming_the_tool() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.put("type", 7);

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("\"type\": \"object\"");
    }

    @Test
    void a_required_that_is_not_a_list_lists_nothing() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.put("required", "name");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'name'")
          .hasMessageContaining("\"required\" does not list it");
    }

    @Test
    void an_x_mcp_header_naming_another_header_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/region").put("x-mcp-header", "Zone");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'region'")
          .hasMessageContaining(REGION_HEADER);
    }

    @Test
    void an_x_mcp_header_that_is_not_text_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/region").put("x-mcp-header", 5);

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'region'")
          .hasMessageContaining(REGION_HEADER);
    }

    @Test
    void a_header_property_whose_type_is_not_text_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/region").put("type", 3);

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'region'")
          .hasMessageContaining("string, integer or boolean");
    }

    @Test
    void a_property_that_is_a_boolean_schema_is_accepted() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties").put("email", true);

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @Test
    void an_empty_property_schema_is_accepted() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties").putObject("email");

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @Test
    void definitions_without_an_x_mcp_header_are_accepted() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied =
          schema(AGREEING.formatted(", \"$defs\": {\"d\": {\"type\": \"string\"}}"));
      supplied
          .withObject("/properties/email")
          .putObject(PROPERTIES)
          .putObject("domain")
          .put("type", "string");

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @Test
    void a_header_on_a_parameter_whose_type_is_generic_does_not_suit_any_property_type()
        throws Exception {
      Method method = Tools.class.getMethod("tagged", List.class);
      ToolSignature sig = ToolSignature.of(method, Tools.class);
      RegisteredTool tool =
          new RegisteredTool(
              sig,
              json.createObjectNode().put("type", OBJECT),
              null,
              new HandlerInvoker(sig.handler(), new Tools(), json));
      ObjectNode supplied =
          schema(
              "{\"type\": \"object\", \"required\": [\"tags\"],"
                  + " \"properties\": {\"tags\": {\"type\": \"string\", \"x-mcp-header\": \"Tags\"}}}");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'tagged'")
          .hasMessageContaining("'tags'")
          .hasMessageContaining("does not suit its Java type");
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
      supplied.withObject("/properties").remove("email");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'email'")
          .hasMessageContaining(PROPERTIES);
    }

    @Test
    void a_property_that_is_not_a_parameter_fails_naming_it() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties").putObject("phone").put("type", "string");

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
          .hasMessageContaining(PROPERTIES);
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
      supplied.withObject("/properties/region").remove("x-mcp-header");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'region'")
          .hasMessageContaining(REGION_HEADER);
    }

    @Test
    void an_x_mcp_header_without_a_header_parameter_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/name").put("x-mcp-header", "Name");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'name'")
          .hasMessageContaining("@ClewParam(header");
    }

    @ParameterizedTest
    @ValueSource(strings = {"number", "object", "array", "null"})
    void a_header_property_of_a_non_primitive_type_fails(String type) throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/region").put("type", type);

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("'region'")
          .hasMessageContaining("string, integer or boolean");
    }

    @Test
    void a_header_property_without_a_type_fails() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied.withObject("/properties/region").remove("type");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'region'")
          .hasMessageContaining("string, integer or boolean");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          ", \"x-mcp-header\": \"Root\"",
          ", \"$defs\": {\"d\": {\"type\": \"string\", \"x-mcp-header\": \"D\"}}",
          ", \"allOf\": [{\"properties\": {\"name\": {\"x-mcp-header\": \"N\"}}}]",
        })
    void an_x_mcp_header_outside_the_top_level_properties_fails(String extra) throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(extra));

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'register'")
          .hasMessageContaining("x-mcp-header")
          .hasMessageContaining("top-level");
    }

    @Test
    void an_x_mcp_header_on_a_nested_property_fails_naming_its_place() throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(""));
      supplied
          .withObject("/properties/email")
          .putObject(PROPERTIES)
          .putObject("domain")
          .put("type", "string")
          .put("x-mcp-header", "Domain");

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("/properties/email/properties/domain");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "\"examples\": [{\"x-mcp-header\": \"X\"}]",
          "\"default\": {\"x-mcp-header\": \"X\"}",
          "\"const\": {\"x-mcp-header\": \"X\"}",
          "\"enum\": [{\"x-mcp-header\": \"X\"}]",
        })
    void an_x_mcp_header_key_inside_a_data_keyword_is_a_value_not_a_header(String keyword)
        throws Exception {
      RegisteredTool tool = register();
      ObjectNode supplied = schema(AGREEING.formatted(", " + keyword));
      supplied.withObject("/properties/email").setAll(schema("{" + keyword + "}"));

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }
  }

  @Nested
  class Header_property_types {

    private RegisteredTool tool(String name) {
      Method method =
          Arrays.stream(Tools.class.getMethods())
              .filter(m -> m.getName().equals(name))
              .findFirst()
              .orElseThrow();
      ToolSignature sig = ToolSignature.of(method, Tools.class);
      return new RegisteredTool(
          sig,
          json.createObjectNode().put("type", OBJECT),
          null,
          new HandlerInvoker(sig.handler(), new Tools(), json));
    }

    /** A schema for {@code typed} whose header properties have the types in {@code types}. */
    private ObjectNode schema(Map<String, String> types) {
      ObjectNode schema = json.createObjectNode().put("type", OBJECT);
      ObjectNode properties = schema.putObject(PROPERTIES);
      ArrayNode required = schema.putArray("required");
      types.forEach((name, type) -> {
        String header = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        properties.putObject(name).put("type", type).put("x-mcp-header", header);
        if (!OPTIONAL.contains(name)) {
          required.add(name);
        }
      });
      return schema;
    }

    @Test
    void a_header_property_whose_type_suits_its_parameter_is_accepted() {
      RegisteredTool tool = tool("typed");
      ObjectNode supplied = schema(SUITED);

      assertThat(tool.withInputSchema(supplied).inputSchema()).isEqualTo(supplied);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "region=integer",
          "sky=boolean",
          "id=integer",
          "count=string",
          "limit=boolean",
          "big=string",
          "flag=string",
          "quiet=integer",
          "size=string",
          "on=integer",
          "mood=integer",
          "trace=boolean",
        })
    void a_header_property_whose_type_does_not_suit_its_parameter_fails_naming_it(String change) {
      String name = change.substring(0, change.indexOf('='));
      Map<String, String> types = new LinkedHashMap<>(SUITED);
      types.put(name, change.substring(change.indexOf('=') + 1));
      RegisteredTool tool = tool("typed");
      ObjectNode supplied = schema(types);

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'typed'")
          .hasMessageContaining("'" + name + "'")
          .hasMessageContaining("\"" + types.get(name) + "\"")
          .hasMessageContaining(javaType(tool, name));
    }

    @Test
    void a_string_header_does_not_suit_a_type_not_converted_from_a_string() {
      RegisteredTool tool = tool("recordHeader");
      ObjectNode supplied = schema(Map.of("item", "string"));

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'record-header'")
          .hasMessageContaining("'item'")
          .hasMessageContaining(Item.class.getTypeName());
    }

    /** The Java type of the parameter {@code name}, as the signature resolved it. */
    private static String javaType(RegisteredTool tool, String name) {
      return tool.signature().parameters().stream()
          .filter(parameter -> parameter.name().equals(name))
          .findFirst()
          .orElseThrow()
          .type()
          .type()
          .getTypeName();
    }

    @ParameterizedTest
    @ValueSource(strings = {"string", "integer", "boolean"})
    void no_header_property_type_suits_a_fractional_number(String type) {
      RegisteredTool tool = tool("ratio");
      ObjectNode supplied = schema(Map.of("ratio", type));

      assertThatThrownBy(() -> tool.withInputSchema(supplied))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'ratio'")
          .hasMessageContaining("'ratio'");
    }
  }
}
