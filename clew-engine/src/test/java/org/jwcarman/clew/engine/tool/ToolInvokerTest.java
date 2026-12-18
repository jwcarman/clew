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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolInvokerTest {

  record Item(String sku, int qty) {}

  record Box<T>(T value) {}

  record Person(String name, int age) {}

  record Weather(@JsonProperty("temp_c") double tempC, @JsonIgnore String secret) {}

  static class Tools {
    @ClewTool
    public List<Item> order(List<Item> items) {
      items.forEach(Item.class::cast);
      return items;
    }

    @ClewTool
    public Item unbox(Box<Item> box) {
      return Item.class.cast(box.value());
    }

    @ClewTool
    public int stock(@ClewParam(name = "qty") int quantity) {
      return quantity;
    }

    @ClewTool
    public String greet(Optional<String> name, @ClewParam(required = false) String suffix) {
      return name.orElse("nobody") + (suffix == null ? "" : suffix);
    }

    @ClewTool
    public double temperature(Weather weather) {
      return weather.tempC();
    }

    @ClewTool
    public int count(List<? extends Item> items) {
      return items.stream().mapToInt(Item::qty).sum();
    }

    @ClewTool
    public void nothing() {
      // returns nothing
    }

    @ClewTool
    public String fail() {
      throw new IllegalStateException("boom");
    }

    @ClewTool
    public String failChecked() throws IOException {
      throw new IOException("disk");
    }
  }

  abstract static class Base<T> {
    @ClewTool
    public T echo(T value) {
      return value;
    }
  }

  static class PersonTool extends Base<Person> {}

  private final ObjectMapper mapper = JsonMapper.builder().build();

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private ToolInvoker invoker(String name) {
    return new ToolInvoker(
        ToolSignature.of(method(Tools.class, name), Tools.class), new Tools(), mapper);
  }

  private JsonNode json(String text) {
    return mapper.readTree(text);
  }

  @Nested
  class Binding {

    @Test
    void binds_list_elements_to_declared_type() {
      var result = invoker("order").invoke(json("{\"items\":[{\"sku\":\"a\",\"qty\":1}]}"));

      assertThat(result)
          .asInstanceOf(InstanceOfAssertFactories.LIST)
          .containsExactly(new Item("a", 1));
    }

    @Test
    void binds_generic_record() {
      var result = invoker("unbox").invoke(json("{\"box\":{\"value\":{\"sku\":\"b\",\"qty\":2}}}"));

      assertThat(result).isEqualTo(new Item("b", 2));
    }

    @Test
    void binds_type_variable_from_subclass() {
      var sig = ToolSignature.of(method(PersonTool.class, "echo"), PersonTool.class);
      var invoker = new ToolInvoker(sig, new PersonTool(), mapper);

      var result = invoker.invoke(json("{\"value\":{\"name\":\"Grace\",\"age\":85}}"));

      assertThat(result).isEqualTo(new Person("Grace", 85));
    }

    @Test
    void binds_by_clew_param_name() {
      assertThat(invoker("stock").invoke(json("{\"qty\":3}"))).isEqualTo(3);
    }

    @Test
    void advertised_json_property_name_binds_the_value() {
      var result = invoker("temperature").invoke(json("{\"weather\":{\"temp_c\":21.5}}"));

      assertThat(result).isEqualTo(21.5);
    }

    @Test
    void bounded_wildcard_list_binds_its_bound() {
      var result = invoker("count").invoke(json("{\"items\":[{\"sku\":\"a\",\"qty\":2}]}"));

      assertThat(result).isEqualTo(2);
    }

    @Test
    void absent_optional_binds_empty() {
      assertThat(invoker("greet").invoke(json("{}"))).isEqualTo("nobody");
    }

    @Test
    void present_optional_binds_its_value() {
      assertThat(invoker("greet").invoke(json("{\"name\":\"Ada\",\"suffix\":\"!\"}")))
          .isEqualTo("Ada!");
    }

    @Test
    void null_arguments_mean_no_arguments() {
      assertThat(invoker("greet").invoke(null)).isEqualTo("nobody");
    }

    @Test
    void void_method_returns_null() {
      assertThat(invoker("nothing").invoke(json("{}"))).isNull();
    }
  }

  @Nested
  class Argument_errors {

    @Test
    void missing_required_argument_is_a_tool_argument_exception_naming_it() {
      var invoker = invoker("stock");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isInstanceOf(ToolArgumentException.class)
          .hasMessage("Missing required argument 'qty'")
          .extracting("parameterName")
          .isEqualTo("qty");
    }

    @Test
    void explicit_null_for_required_argument_is_missing() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":null}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isInstanceOf(ToolArgumentException.class)
          .hasMessage("Missing required argument 'qty'");
    }

    @Test
    void wrong_json_type_is_a_tool_argument_exception_naming_it() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":\"lots\"}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isInstanceOf(ToolArgumentException.class)
          .hasMessage("Invalid value for argument 'qty': expected integer")
          .extracting("parameterName")
          .isEqualTo("qty");
    }

    @Test
    void wrong_shape_for_a_list_names_the_expected_type() {
      var invoker = invoker("order");
      var args = json("{\"items\":{\"sku\":\"a\"}}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isInstanceOf(ToolArgumentException.class)
          .hasMessage("Invalid value for argument 'items': expected array");
    }

    @Test
    void deserialization_failure_keeps_the_jackson_cause() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":\"lots\"}");

      assertThatThrownBy(() -> invoker.invoke(args)).hasCauseInstanceOf(RuntimeException.class);
    }
  }

  @Nested
  class Tool_failures {

    @Test
    void runtime_exception_from_the_tool_surfaces_as_itself() {
      var invoker = invoker("fail");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("boom");
    }

    @Test
    void checked_exception_from_the_tool_is_wrapped_with_its_cause() {
      var invoker = invoker("failChecked");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args))
          .isInstanceOf(RuntimeException.class)
          .hasCauseExactlyInstanceOf(IOException.class);
    }
  }

  @Nested
  class Construction {

    @Test
    void bean_must_be_an_instance_of_the_bean_class() {
      var sig = ToolSignature.of(method(Tools.class, "stock"), Tools.class);
      var bean = new PersonTool();

      assertThatThrownBy(() -> new ToolInvoker(sig, bean, mapper))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Tools.class.getName());
    }
  }
}
