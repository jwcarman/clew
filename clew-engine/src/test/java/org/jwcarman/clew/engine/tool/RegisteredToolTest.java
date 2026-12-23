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
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RegisteredToolTest {

  public static class Tools {
    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }

    @ClewTool(description = "Long running")
    @ClewTask(required = true, onTakeover = TakeoverPolicy.FAIL)
    public String longRunning(
        @Schema(description = "The region") @ClewParam(header = "Region") String region,
        ClewToolContext ctx) {
      return region + ctx;
    }
  }

  record Item(@Schema(description = "The sku") String sku) {}

  /** A record the mapper builds through a factory that leaves a component out. */
  record Partial(
      @Schema(description = "The name") String name, @Schema(description = "The age") int age) {
    @JsonCreator
    static Partial of(@JsonProperty("name") String name) {
      return new Partial(name, 0);
    }
  }

  /** A full factory with boxed types instead of the components' own. */
  record Boxed(
      @Schema(description = "The name") String name, @Schema(description = "The age") int age) {
    @JsonCreator
    static Boxed of(@JsonProperty("name") String name, @JsonProperty("age") Integer age) {
      return new Boxed(name, age);
    }
  }

  /** A compact canonical constructor. */
  record Checked(@Schema(description = "The name") String name) {
    Checked {
      Objects.requireNonNull(name);
    }
  }

  /** A generic record. */
  record Box<T>(@Schema(description = "The value") T value) {}

  /** A record that ignores a component. */
  record Ignoring(
      @Schema(description = "The name") String name,
      @Schema(description = "The note") @JsonIgnore Optional<String> note) {}

  public static class RecordTools {
    @ClewTool(description = "Boxed")
    public String boxed(@Schema(description = "The who") Boxed who) {
      return String.valueOf(who);
    }

    @ClewTool(description = "Checked")
    public String checked(@Schema(description = "The who") Checked who) {
      return String.valueOf(who);
    }

    @ClewTool(description = "Generic")
    public String generic(@Schema(description = "The box") Box<String> box) {
      return String.valueOf(box);
    }

    @ClewTool(description = "Ignoring")
    public String ignoring(@Schema(description = "The who") Ignoring who) {
      return String.valueOf(who);
    }

    @ClewTool(description = "Not a record")
    public String notARecord(
        @Schema(description = "The label") String label,
        @Schema(description = "The many") List<Partial> many) {
      return label + many;
    }

    @ClewTool(description = "Plain")
    public String plain(@Schema(description = "The item") Item item) {
      return String.valueOf(item);
    }

    @ClewTool(description = "Partial")
    public String partial(
        @Schema(description = "The label") String label,
        @Schema(description = "The who") Partial who) {
      return label + who;
    }

    @ClewTool(description = "Maybe partial")
    public String maybePartial(@Schema(description = "The who") Optional<Partial> who) {
      return String.valueOf(who);
    }
  }

  record Sum(int total) {}

  record OddSum(@Nullable int total) {}

  /** One tool per kind of declared result, for {@code withOutputSchema}. */
  public static class OutputTools {
    @ClewTool(description = "Sum")
    public Sum sum() {
      return new Sum(1);
    }

    @ClewTool(description = "Raw")
    public CallToolResult raw() {
      return CallToolResult.of();
    }

    @ClewTool(description = "Anything")
    public Object anything() {
      return null;
    }

    @ClewTool(description = "Typed")
    public ToolResult<Sum> typed() {
      return ToolResult.of(new Sum(1));
    }

    @ClewTool(description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewTool(description = "Text")
    public String text() {
      return "";
    }

    @ClewTool(description = "Block")
    public TextContent block() {
      return TextContent.of("");
    }

    @ClewTool(description = "Blocks")
    public List<ContentBlock> blocks() {
      return List.of();
    }

    @ClewTool(description = "Streamed blocks")
    public Stream<ImageContent> streamedBlocks() {
      return Stream.empty();
    }

    @ClewTool(description = "Odd")
    public OddSum odd() {
      return new OddSum(1);
    }

    @ClewTool(description = "Doubled")
    public ToolResult<ToolResult<Sum>> doubled() {
      return null;
    }
  }

  private final ObjectMapper json = JsonMapper.builder().build();

  private RegisteredTool outputTool(String method) {
    return RegisteredTool.of(
        outputSignature(method), new ToolSchemaGenerator(json), new OutputTools(), json, false);
  }

  private static ToolSignature outputSignature(String method) {
    Method m =
        Arrays.stream(OutputTools.class.getMethods())
            .filter(candidate -> candidate.getName().equals(method))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(m, OutputTools.class);
  }

  /** Builds the tool as the scanner does for {@code @ClewTool(outputSchema)}. */
  private RegisteredTool customOutputTool(String method) {
    return RegisteredTool.of(
        outputSignature(method),
        new ToolSchemaGenerator(json),
        new OutputTools(),
        json,
        false,
        true);
  }

  @Nested
  class Custom_output_schema {

    private final ObjectNode schema =
        (ObjectNode) json.readTree("{\"type\":\"array\",\"items\":{\"type\":\"integer\"}}");

    @ParameterizedTest
    @ValueSource(strings = {"sum", "raw", "anything", "typed"})
    void it_replaces_the_generated_schema_of_a_result_with_structured_content(String method) {
      RegisteredTool tool = outputTool(method).withOutputSchema(schema);

      assertThat(tool.outputSchema()).isEqualTo(schema).isNotSameAs(schema);
    }

    @Test
    void it_rescues_a_result_type_the_generator_refuses() {
      assertThatThrownBy(() -> outputTool("odd"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("@Nullable");

      RegisteredTool tool = customOutputTool("odd").withOutputSchema(schema);

      assertThat(tool.outputSchema()).isEqualTo(schema);
    }

    @Test
    void the_tool_result_rules_still_apply() {
      assertThatThrownBy(() -> customOutputTool("doubled"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("cannot hold another ToolResult");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nothing", "text", "block", "blocks", "streamedBlocks"})
    void it_is_refused_for_a_result_without_structured_content(String method) {
      RegisteredTool tool = outputTool(method);

      assertThatThrownBy(() -> tool.withOutputSchema(schema))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(OutputTools.class.getName() + "." + method)
          .hasMessageContaining("outputSchema")
          .hasMessageContaining("no structured content");
    }
  }

  @Nested
  class Creation {

    @Test
    void of_derives_schemas_and_invoker_from_the_one_signature() throws Exception {
      Method greet = Tools.class.getMethod("greet", String.class);
      ToolSignature sig = ToolSignature.of(greet, Tools.class);
      ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);

      RegisteredTool tool = RegisteredTool.of(sig, schemas, new Tools(), json, false);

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
      return RegisteredTool.of(sig, new ToolSchemaGenerator(json), new RecordTools(), json, false);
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
          .isEqualTo("not_a_record");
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
      Method method = Tools.class.getMethod("longRunning", String.class, ClewToolContext.class);
      return RegisteredTool.of(
          ToolSignature.of(method, Tools.class),
          new ToolSchemaGenerator(json),
          new Tools(),
          json,
          false);
    }

    private ClewTask options() throws Exception {
      return Tools.class
          .getMethod("longRunning", String.class, ClewToolContext.class)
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
}
