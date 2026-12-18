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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.SubmissionPublisher;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.methodical.Named;
import org.jwcarman.specular.TypeRef;
import org.reactivestreams.Publisher;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSignatureTest {

  record Person(String name, int age) {}

  record Item(String sku, int qty) {}

  static class Tools {
    @ClewTool
    public String getWeather(String city) {
      return city;
    }

    @ClewTool(name = "explicit", title = "Explicit Title", description = "Does things")
    public String named() {
      return "";
    }

    @ClewTool
    public String getURLForId() {
      return "";
    }

    @ClewTool
    public String params(
        @ClewParam(name = "fromClewParam") @Named("ignored") String a,
        @Named("notUsed") String b,
        String fromParameterName,
        @ClewParam(name = "", description = "blank name falls through") String d) {
      return a + b + fromParameterName + d;
    }

    @ClewTool
    public String optionals(
        @ClewParam(required = true) Optional<String> opt,
        @ClewParam(required = false, description = "A note") String note,
        @ClewParam(description = "") String plain) {
      return plain;
    }

    @ClewTool
    public List<Item> items() {
      return List.of();
    }

    @ClewTool
    public void nothing() {
      // returns nothing
    }

    @ClewTool
    public Void boxedNothing() {
      return null;
    }

    @ClewTool
    public Optional<String> optional() {
      return Optional.empty();
    }

    @ClewTool
    public Future<String> future() {
      return CompletableFuture.completedFuture("");
    }

    @ClewTool
    public CompletionStage<String> stage() {
      return CompletableFuture.completedFuture("");
    }

    @ClewTool
    public CompletableFuture<String> completable() {
      return CompletableFuture.completedFuture("");
    }

    @ClewTool
    public SubmissionPublisher<String> flowPublisher() {
      return new SubmissionPublisher<>();
    }

    @ClewTool
    public Flux<String> reactivePublisher() {
      return new Flux<>();
    }

    @ClewTool
    public <T> T unresolved() {
      return null;
    }

    @ClewTool
    public List<?> wildcard() {
      return List.of();
    }

    @ClewTool
    public Map<String, ?> wildcardMap() {
      return Map.of();
    }

    @ClewTool
    public List<? extends Item> boundedWildcard() {
      return List.of();
    }

    @ClewTool
    public <T> List<T> nestedUnresolved() {
      return List.of();
    }

    @ClewTool
    public String duplicateNames(
        @ClewParam(name = "x") String a, String b, @ClewParam(name = "x") String c) {
      return a + b + c;
    }

    @ClewTool
    public <T> String unresolvedParameter(T value) {
      return String.valueOf(value);
    }

    @ClewTool
    String packagePrivate() {
      return "";
    }

    @ClewTool
    private String hidden() {
      return "";
    }

    @ClewTool
    public static String shared() {
      return "";
    }

    @ClewTool(name = "bad\nname")
    public String controlCharacterName() {
      return "";
    }

    @ClewTool(name = "caf\u00e9")
    public String nonAsciiName() {
      return "";
    }

    @ClewTool(name = "spaced name")
    public String spacedName() {
      return "";
    }

    @ClewTool(name = " leading")
    public String leadingSpaceName() {
      return "";
    }

    @ClewTool(name = "trailing ")
    public String trailingSpaceName() {
      return "";
    }
  }

  /** A reactive type that implements Publisher through a superinterface. */
  interface Stream<T> extends Publisher<T> {}

  static class Flux<T> implements Stream<T> {
    @Override
    public void subscribe(Object subscriber) {
      // never called
    }
  }

  abstract static class Base<T> {
    @ClewTool
    public String handle(T value) {
      return String.valueOf(value);
    }

    @ClewTool
    public T produce() {
      return null;
    }
  }

  static class PersonTool extends Base<Person> {}

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Method declared(String name) {
    return Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ToolSignature signature(String name) {
    return ToolSignature.of(method(Tools.class, name), Tools.class);
  }

  @Nested
  class Naming {

    @Test
    void default_name_is_kebab_case_of_method_name() {
      assertThat(signature("getWeather").name()).isEqualTo("get-weather");
    }

    @Test
    void acronyms_become_one_kebab_word() {
      assertThat(signature("getURLForId").name()).isEqualTo("get-url-for-id");
    }

    @Test
    void name_title_and_description_come_from_clew_tool() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
    }

    @Test
    void empty_title_and_description_are_null() {
      var sig = signature("getWeather");

      assertThat(sig.title()).isNull();
      assertThat(sig.description()).isNull();
    }

    @Test
    void signature_keeps_method_and_bean_class() {
      var m = method(Tools.class, "getWeather");
      var sig = ToolSignature.of(m, Tools.class);

      assertThat(sig.method()).isEqualTo(m);
      assertThat(sig.beanClass()).isEqualTo(Tools.class);
    }
  }

  @Nested
  class Method_modifiers {

    private void assertRejected(String methodName, String reason) {
      var m = declared(methodName);

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName())
          .hasMessageContaining(methodName)
          .hasMessageContaining(reason);
    }

    @Test
    void a_package_private_tool_method_is_rejected() {
      assertRejected("packagePrivate", "must be public");
    }

    @Test
    void a_private_tool_method_is_rejected() {
      assertRejected("hidden", "must be public");
    }

    @Test
    void a_static_tool_method_is_rejected() {
      assertRejected("shared", "must not be static");
    }
  }

  @Nested
  class Tool_names {

    @Test
    void a_name_with_a_control_character_is_rejected() {
      var m = declared("controlCharacterName");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("controlCharacterName")
          .hasMessageContaining("Mcp-Name");
    }

    @Test
    void a_non_ascii_name_is_rejected() {
      var m = declared("nonAsciiName");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("nonAsciiName")
          .hasMessageContaining("ASCII");
    }

    @ParameterizedTest
    @ValueSource(strings = {"leadingSpaceName", "trailingSpaceName"})
    void a_name_with_leading_or_trailing_whitespace_is_rejected(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(method)
          .hasMessageContaining("whitespace")
          .hasMessageContaining("Mcp-Name");
    }

    @Test
    void a_name_of_printable_ascii_is_accepted() {
      assertThat(signature("spacedName").name()).isEqualTo("spaced name");
    }
  }

  @Nested
  class Parameters {

    @Test
    void param_name_from_clew_param_then_the_parameter_name_and_never_methodicals_named() {
      assertThat(signature("params").parameters())
          .extracting(ToolParameter::name)
          .containsExactly("fromClewParam", "b", "fromParameterName", "d");
    }

    @Test
    void optional_parameter_is_not_required() {
      assertThat(signature("optionals").parameters().getFirst().required()).isFalse();
    }

    @Test
    void required_false_is_honoured() {
      assertThat(signature("optionals").parameters().get(1).required()).isFalse();
    }

    @Test
    void parameters_are_required_by_default() {
      assertThat(signature("getWeather").parameters().getFirst().required()).isTrue();
    }

    @Test
    void description_comes_from_clew_param_and_empty_is_null() {
      assertThat(signature("optionals").parameters())
          .extracting(ToolParameter::description)
          .containsExactly(null, "A note", null);
    }

    @Test
    void type_variable_resolved_against_subclass() {
      var sig = ToolSignature.of(method(PersonTool.class, "handle"), PersonTool.class);

      assertThat(sig.parameters().getFirst().type().type()).isEqualTo(Person.class);
    }

    @Test
    void parameter_list_is_unmodifiable() {
      var params = signature("getWeather").parameters();

      assertThatThrownBy(params::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void unresolved_parameter_type_variable_is_rejected() {
      var m = method(Tools.class, "unresolvedParameter");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName())
          .hasMessageContaining("unresolvedParameter")
          .hasMessageContaining("value");
    }
  }

  @Nested
  class Result_type {

    @Test
    void generic_result_type_is_kept() {
      var type = signature("items").resultType();

      assertThat(type.type().getTypeName())
          .isEqualTo("java.util.List<" + Item.class.getName() + ">");
    }

    @Test
    void result_type_resolved_against_subclass() {
      var sig = ToolSignature.of(method(PersonTool.class, "produce"), PersonTool.class);

      assertThat(sig.resultType().type()).isEqualTo(Person.class);
    }

    @Test
    void void_resolves_to_the_void_marker() {
      var sig = signature("nothing");

      assertThat(sig.resultType()).isEqualTo(ToolSignature.VOID);
      assertThat(sig.returnsVoid()).isTrue();
    }

    @Test
    void boxed_void_resolves_to_the_void_marker() {
      assertThat(signature("boxedNothing").resultType()).isEqualTo(ToolSignature.VOID);
    }

    @Test
    void a_value_result_is_not_void() {
      assertThat(signature("getWeather").returnsVoid()).isFalse();
    }
  }

  @Nested
  class Rejected_result_types {

    private void assertRejected(String methodName, String typeFragment) {
      var m = method(Tools.class, methodName);

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName())
          .hasMessageContaining(methodName)
          .hasMessageContaining(typeFragment);
    }

    @Test
    void optional_is_rejected_without_advising_null() {
      var m = method(Tools.class, "optional");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("java.util.Optional<java.lang.String>")
          .hasMessageContaining("nullable field")
          .hasMessageContaining("ClewToolException")
          .hasMessageNotContaining("or null");
    }

    @Test
    void future_is_rejected_with_advice_to_return_the_value() {
      assertRejected("future", "java.util.concurrent.Future<java.lang.String>");
      assertRejected("future", "return the value directly");
    }

    @Test
    void completion_stage_is_rejected() {
      assertRejected("stage", "java.util.concurrent.CompletionStage<java.lang.String>");
      assertRejected("stage", "return the value directly");
    }

    @Test
    void completable_future_is_rejected() {
      assertRejected("completable", "java.util.concurrent.CompletableFuture<java.lang.String>");
      assertRejected("completable", "virtual thread");
    }

    @Test
    void flow_publisher_is_rejected() {
      assertRejected("flowPublisher", "SubmissionPublisher<java.lang.String>");
    }

    @Test
    void reactive_streams_publisher_is_rejected_by_interface_name() {
      assertRejected("reactivePublisher", "Flux<java.lang.String>");
    }

    @Test
    void unresolved_type_variable_is_rejected() {
      assertRejected("unresolved", "T");
    }

    @Test
    void nested_unresolved_type_variable_is_rejected() {
      assertRejected("nestedUnresolved", "java.util.List<T>");
    }

    @Test
    void bare_top_level_wildcard_is_rejected() throws NoSuchMethodException {
      var listOfAnything = TypeRef.returnType(Tools.class.getMethod("wildcard"), Tools.class);
      var wildcard = listOfAnything.typeArguments().getFirst();

      assertThat(ToolSignature.resultTypeProblem(wildcard))
          .hasValueSatisfying(problem -> assertThat(problem).contains("wildcard"));
    }
  }

  @Nested
  class Accepted_result_types {

    @Test
    void wildcard_inside_a_list_is_accepted() {
      assertThat(signature("wildcard").resultType().type().getTypeName())
          .isEqualTo("java.util.List<?>");
    }

    @Test
    void wildcard_inside_a_map_is_accepted() {
      assertThat(signature("wildcardMap").resultType().type().getTypeName())
          .isEqualTo("java.util.Map<java.lang.String, ?>");
    }

    @Test
    void bounded_wildcard_inside_a_list_is_accepted() {
      assertThat(signature("boundedWildcard").resultType().type().getTypeName())
          .isEqualTo("java.util.List<? extends " + Item.class.getName() + ">");
    }
  }

  @Nested
  class Validation {

    @Test
    void method_must_belong_to_the_bean_class() {
      var m = method(Tools.class, "getWeather");

      assertThatThrownBy(() -> ToolSignature.of(m, PersonTool.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("getWeather");
    }

    @Test
    void duplicate_parameter_names_are_rejected_naming_the_name_and_positions() {
      var m = method(Tools.class, "duplicateNames");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName())
          .hasMessageContaining("duplicateNames")
          .hasMessageContaining("'x'")
          .hasMessageContaining("0")
          .hasMessageContaining("2");
    }

    @Test
    void parameter_without_a_name_is_rejected_when_compiled_without_parameters_flag()
        throws Exception {
      var compiled = WithoutParametersFlag.compile();
      var m = compiled.getMethod("lookup", String.class, int.class);

      assertThat(m.getParameters()[0].isNamePresent()).isFalse();
      assertThatThrownBy(() -> ToolSignature.of(m, compiled))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("NoParameterNames")
          .hasMessageContaining("lookup")
          .hasMessageContaining("parameter 0")
          .hasMessageContaining("-parameters")
          .hasMessageContaining("@ClewParam(name = ...)");
    }

    @Test
    void parameter_names_are_not_needed_when_every_parameter_is_named() throws Exception {
      var compiled = WithoutParametersFlag.compile();
      var m = compiled.getMethod("named", String.class);

      assertThat(ToolSignature.of(m, compiled).parameters())
          .extracting(ToolParameter::name)
          .containsExactly("city");
    }
  }
}
