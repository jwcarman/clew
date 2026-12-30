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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.methodical.ParameterResolutionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerInvokerTest {

  record Item(String sku, int qty) {}

  record Box<T>(T value) {}

  record Person(String name, int age) {}

  record Weather(@JsonProperty("temp_c") double tempC, @JsonIgnore String secret) {}

  static class Handlers {
    public List<Item> order(List<Item> items) {
      items.forEach(Item.class::cast);
      return items;
    }

    public Item unbox(Box<Item> box) {
      return Item.class.cast(box.value());
    }

    public int stock(@ClewParam(name = "qty") int quantity) {
      return quantity;
    }

    public String greet(Optional<String> name, @Nullable String suffix) {
      return name.orElse("nobody") + (suffix == null ? "" : suffix);
    }

    public double temperature(Weather weather) {
      return weather.tempC();
    }

    public int count(List<? extends Item> items) {
      return items.stream().mapToInt(Item::qty).sum();
    }

    public void nothing() {
      // returns nothing
    }

    public ClewToolContext context(String name, ClewToolContext ctx) {
      return name.isEmpty() ? null : ctx;
    }

    public String fail() {
      throw new IllegalStateException("boom");
    }

    public String failChecked() throws IOException {
      throw new IOException("disk");
    }
  }

  enum Size {
    SMALL,
    LARGE
  }

  static class StringHandlers {
    public String order(long id, Size size, Optional<Integer> count, ClewToolContext ctx) {
      return id + " " + size + " " + count.map(String::valueOf).orElse("none") + " " + ctx;
    }

    public String echo(String text) {
      return text;
    }

    public String echoOptional(@Nullable String text) {
      return String.valueOf(text);
    }
  }

  record StubEventContext(ClewIdentity identity) implements ClewEventContext {}

  static class KindHandlers {
    public Object tool(ClewToolContext ctx) {
      return ctx;
    }

    public Object prompt(ClewPromptContext ctx) {
      return ctx;
    }

    public Object resource(ClewResourceContext ctx) {
      return ctx;
    }

    public Object completion(ClewCompletionContext ctx) {
      return ctx;
    }

    public Object event(ClewEventContext ctx) {
      return ctx;
    }
  }

  static class ContextHandlers {
    public ClewToolContext only(ClewToolContext ctx) {
      return ctx;
    }

    public String none() {
      return "none";
    }
  }

  /** Shouts every value back; "nothing" converts to null and "bad" is not a valid value. */
  static final class ShoutingConverter implements StringConverter {
    @Override
    public boolean canConvert(Type target) {
      return target == String.class;
    }

    @Override
    public Object convert(String value, Type target) {
      return switch (value) {
        case "nothing" -> null;
        case "bad" -> throw new IllegalArgumentException("bad value secret");
        default -> value.toUpperCase(Locale.ROOT);
      };
    }
  }

  abstract static class Base<T> {
    public T echo(T value) {
      return value;
    }
  }

  static class PersonHandler extends Base<Person> {}

  /** A context the tests that do not declare one pass. */
  private static final ClewToolContext NONE = null;

  private final ObjectMapper mapper = JsonMapper.builder().build();

  /** A context a handler can receive: clew's own, over a sink nothing reads. */
  private ClewToolContext stubContext() {
    return new HandlerContext(
        ClewIdentity.ANONYMOUS,
        null,
        new RecordingSink(),
        "Handler 'stub'",
        mapper,
        TestReplays.replay(mapper).ephemeral("tools/call"));
  }

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private HandlerInvoker invoker(String name) {
    return new HandlerInvoker(handler(Handlers.class, name), new Handlers(), mapper);
  }

  private static HandlerMethod handler(Class<?> type, String name) {
    return HandlerMethod.of(method(type, name), type, "Handler method", HandlerKind.TOOL);
  }

  private JsonNode json(String text) {
    return mapper.readTree(text);
  }

  @Nested
  class Binding {

    @Test
    void binds_list_elements_to_declared_type() {
      var result = invoker("order").invoke(json("{\"items\":[{\"sku\":\"a\",\"qty\":1}]}"), NONE);

      assertThat(result)
          .asInstanceOf(InstanceOfAssertFactories.LIST)
          .containsExactly(new Item("a", 1));
    }

    @Test
    void binds_generic_record() {
      var result =
          invoker("unbox").invoke(json("{\"box\":{\"value\":{\"sku\":\"b\",\"qty\":2}}}"), NONE);

      assertThat(result).isEqualTo(new Item("b", 2));
    }

    @Test
    void binds_type_variable_from_subclass() {
      var method = handler(PersonHandler.class, "echo");
      var invoker = new HandlerInvoker(method, new PersonHandler(), mapper);

      var result = invoker.invoke(json("{\"value\":{\"name\":\"Grace\",\"age\":85}}"), NONE);

      assertThat(result).isEqualTo(new Person("Grace", 85));
    }

    @Test
    void binds_by_clew_param_name() {
      assertThat(invoker("stock").invoke(json("{\"qty\":3}"), NONE)).isEqualTo(3);
    }

    @Test
    void advertised_json_property_name_binds_the_value() {
      var result = invoker("temperature").invoke(json("{\"weather\":{\"temp_c\":21.5}}"), NONE);

      assertThat(result).isEqualTo(21.5);
    }

    @Test
    void bounded_wildcard_list_binds_its_bound() {
      var result = invoker("count").invoke(json("{\"items\":[{\"sku\":\"a\",\"qty\":2}]}"), NONE);

      assertThat(result).isEqualTo(2);
    }

    @Test
    void absent_optional_binds_empty() {
      assertThat(invoker("greet").invoke(json("{}"), NONE)).isEqualTo("nobody");
    }

    @Test
    void present_optional_binds_its_value() {
      assertThat(invoker("greet").invoke(json("{\"name\":\"Ada\",\"suffix\":\"!\"}"), NONE))
          .isEqualTo("Ada!");
    }

    @Test
    void null_arguments_mean_no_arguments() {
      assertThat(invoker("greet").invoke(null, NONE)).isEqualTo("nobody");
    }

    @Test
    void context_parameter_is_injected_and_not_bound_from_arguments() {
      ClewToolContext context = stubContext();

      var result =
          invoker("context").invoke(json("{\"name\":\"Ada\",\"ctx\":\"not a context\"}"), context);

      assertThat(result).isSameAs(context);
    }

    @Test
    void void_method_returns_null() {
      assertThat(invoker("nothing").invoke(json("{}"), NONE)).isNull();
    }
  }

  @Nested
  class Argument_errors {

    @Test
    void missing_required_argument_is_an_argument_exception_naming_it() {
      var invoker = invoker("stock");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("No value for argument 'qty'")
          .extracting(e -> ((ParameterResolutionException) e).parameter().orElseThrow().name())
          .isEqualTo("qty");
    }

    @Test
    void explicit_null_for_required_argument_says_it_requires_a_value() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":null}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Argument 'qty' requires a value");
    }

    @Test
    void wrong_json_type_is_an_argument_exception_naming_it() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":\"lots\"}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'qty': expected integer")
          .extracting(e -> ((ParameterResolutionException) e).parameter().orElseThrow().name())
          .isEqualTo("qty");
    }

    @Test
    void wrong_shape_for_a_list_names_the_expected_type() {
      var invoker = invoker("order");
      var args = json("{\"items\":{\"sku\":\"a\"}}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'items': expected array");
    }

    @Test
    void deserialization_failure_keeps_the_jackson_cause() {
      var invoker = invoker("stock");
      var args = json("{\"qty\":\"lots\"}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .hasCauseInstanceOf(RuntimeException.class);
    }
  }

  @Nested
  class Handler_failures {

    @Test
    void runtime_exception_from_the_handler_surfaces_as_itself() {
      var invoker = invoker("fail");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("boom");
    }

    @Test
    void checked_exception_from_the_handler_is_wrapped_with_its_cause() {
      var invoker = invoker("failChecked");
      var args = json("{}");

      assertThatThrownBy(() -> invoker.invoke(args, NONE))
          .isInstanceOf(RuntimeException.class)
          .hasCauseExactlyInstanceOf(IOException.class);
    }
  }

  @Nested
  class String_binding {

    private final StringConverter converter = new DefaultStringConverter();

    private HandlerInvoker invoker(String name, StringConverter with) {
      return new HandlerInvoker(handler(StringHandlers.class, name), new StringHandlers(), with);
    }

    @Test
    void converts_each_string_with_the_converter_and_injects_the_context() {
      var ctx = stubContext();

      Object result =
          invoker("order", converter)
              .invoke(json("{\"id\":\"42\",\"size\":\"LARGE\",\"count\":\"3\"}"), ctx);

      assertThat(result).isEqualTo("42 LARGE 3 " + ctx);
    }

    @Test
    void an_absent_optional_binds_empty() {
      var ctx = stubContext();

      Object result =
          invoker("order", converter).invoke(json("{\"id\":\"7\",\"size\":\"SMALL\"}"), ctx);

      assertThat(result).isEqualTo("7 SMALL none " + ctx);
    }

    @Test
    void a_custom_converter_is_used() {
      Object result =
          invoker("echo", new ShoutingConverter()).invoke(json("{\"text\":\"hi\"}"), NONE);

      assertThat(result).isEqualTo("HI");
    }

    @Test
    void a_value_the_converter_rejects_is_an_argument_exception_naming_it() {
      var invoker = invoker("order", converter);
      var arguments = json("{\"id\":\"forty-two\",\"size\":\"LARGE\"}");

      assertThatThrownBy(() -> invoker.invoke(arguments, NONE))
          .asInstanceOf(InstanceOfAssertFactories.type(ParameterResolutionException.class))
          .satisfies(e -> {
            assertThat(e.parameter().orElseThrow().name()).isEqualTo("id");
            assertThat(e.getMessage())
                .isEqualTo("Invalid value for argument 'id'")
                .doesNotContain("forty-two");
            assertThat(e.getCause()).isInstanceOf(IllegalArgumentException.class);
          });
    }

    @Test
    void a_missing_required_value_is_an_argument_exception_naming_it() {
      var invoker = invoker("order", converter);
      var arguments = json("{\"size\":\"LARGE\"}");

      assertThatThrownBy(() -> invoker.invoke(arguments, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("No value for argument 'id'");
    }

    @Test
    void a_null_conversion_of_a_required_value_is_invalid() {
      var invoker = invoker("echo", new ShoutingConverter());
      var arguments = json("{\"text\":\"nothing\"}");

      assertThatThrownBy(() -> invoker.invoke(arguments, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'text'");
    }

    @Test
    void a_null_conversion_of_an_optional_value_is_absent() {
      Object result =
          invoker("echoOptional", new ShoutingConverter())
              .invoke(json("{\"text\":\"nothing\"}"), NONE);

      assertThat(result).isEqualTo("null");
    }

    @Test
    void the_converters_message_is_kept_only_as_the_cause() {
      var invoker = invoker("echo", new ShoutingConverter());
      var arguments = json("{\"text\":\"bad\"}");

      assertThatThrownBy(() -> invoker.invoke(arguments, NONE))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'text'")
          .hasRootCauseMessage("bad value secret");
    }
  }

  @Nested
  class Context_types {

    @ParameterizedTest
    @EnumSource(HandlerKind.class)
    void each_kind_is_invoked_with_the_context_as_its_own_type(HandlerKind kind) {
      var method =
          HandlerMethod.of(
              method(KindHandlers.class, kind.name().toLowerCase(Locale.ROOT)),
              KindHandlers.class,
              "Handler method",
              kind);
      var invoker = new HandlerInvoker(method, new KindHandlers());
      ClewRequestContext context =
          kind == HandlerKind.EVENT ? new StubEventContext(ClewIdentity.ANONYMOUS) : stubContext();

      assertThat(invoker.invoke(null, context)).isSameAs(context).isInstanceOf(kind.contextType());
    }
  }

  @Nested
  class Without_arguments {

    @Test
    void a_context_parameter_is_injected() {
      var invoker =
          new HandlerInvoker(handler(ContextHandlers.class, "only"), new ContextHandlers());
      ClewToolContext context = stubContext();

      assertThat(invoker.invoke(null, context)).isSameAs(context);
    }

    @Test
    void a_handler_without_parameters_is_invoked() {
      var invoker =
          new HandlerInvoker(handler(ContextHandlers.class, "none"), new ContextHandlers());

      assertThat(invoker.invoke(null, NONE)).isEqualTo("none");
    }

    @Test
    void a_parameter_other_than_a_context_is_rejected() {
      var method = handler(Handlers.class, "stock");
      var bean = new Handlers();

      assertThatThrownBy(() -> new HandlerInvoker(method, bean))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("qty");
    }
  }
}
