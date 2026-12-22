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
import static org.assertj.core.api.Assertions.tuple;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.SubmissionPublisher;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewInteractiveContext;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.methodical.Named;
import org.jwcarman.specular.TypeRef;
import org.reactivestreams.Publisher;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerMethodTest {

  private static final String LABEL = "Sample method";

  private static final HandlerKind KIND = HandlerKind.TOOL;

  record Person(String name, int age) {}

  record Item(String sku, int qty) {}

  /** A user type that implements ClewToolContext, which a handler must not ask for. */
  abstract static class OwnContext implements ClewToolContext {}

  /** A generic user type that implements ClewToolContext, declared with a type argument. */
  abstract static class GenericContext<T> implements ClewToolContext {}

  static class Handlers {
    public String getWeather(String city) {
      return city;
    }

    public String params(
        @ClewParam(name = "fromClewParam") @Named("ignored") String a,
        @Named("notUsed") String b,
        String fromParameterName,
        @Schema(description = "blank name falls through") @ClewParam(name = "") String d) {
      return a + b + fromParameterName + d;
    }

    public String optionals(
        Optional<String> opt, @Nullable @Schema(description = "A note") String note, String plain) {
      return opt.orElse(plain) + note;
    }

    public List<Item> items() {
      return List.of();
    }

    public String contextNamedLikeAnArgument(
        @ClewParam(name = "city") String town, ClewToolContext city) {
      return town + city;
    }

    public String withContext(ClewToolContext ctx, String city) {
      return city + ctx;
    }

    public String annotatedContext(String city, @ClewParam(name = "context") ClewToolContext ctx) {
      return city + ctx;
    }

    public String optionalContext(Optional<ClewToolContext> ctx) {
      return String.valueOf(ctx);
    }

    public String contextList(List<? extends ClewToolContext> contexts) {
      return String.valueOf(contexts);
    }

    public String contextArray(ClewToolContext[] contexts) {
      return Arrays.toString(contexts);
    }

    public String contextGenericArray(List<ClewToolContext>[] contexts) {
      return Arrays.toString(contexts);
    }

    public String contextLowerBound(List<? super ClewToolContext> contexts) {
      return String.valueOf(contexts);
    }

    public String stringLowerBound(List<? super String> values) {
      return String.valueOf(values);
    }

    public String contextMap(Map<String, ClewToolContext> contexts) {
      return String.valueOf(contexts);
    }

    public String contextImplementation(OwnContext ctx) {
      return String.valueOf(ctx);
    }

    public String genericContextImplementation(GenericContext<String> ctx) {
      return String.valueOf(ctx);
    }

    public void nothing() {
      // returns nothing
    }

    public Void boxedNothing() {
      return null;
    }

    public Optional<String> optional() {
      return Optional.empty();
    }

    public Future<String> future() {
      return CompletableFuture.completedFuture("");
    }

    public CompletionStage<String> stage() {
      return CompletableFuture.completedFuture("");
    }

    public CompletableFuture<String> completable() {
      return CompletableFuture.completedFuture("");
    }

    public SubmissionPublisher<String> flowPublisher() {
      return new SubmissionPublisher<>();
    }

    public Flux<String> reactivePublisher() {
      return new Flux<>();
    }

    public <T> T unresolved() {
      return null;
    }

    public List<?> wildcard() {
      return List.of();
    }

    public Map<String, ?> wildcardMap() {
      return Map.of();
    }

    public List<? extends Item> boundedWildcard() {
      return List.of();
    }

    public <T> List<T> nestedUnresolved() {
      return List.of();
    }

    public String duplicateNames(
        @ClewParam(name = "x") String a, String b, @ClewParam(name = "x") String c) {
      return a + b + c;
    }

    public <T> String unresolvedParameter(T value) {
      return String.valueOf(value);
    }

    String packagePrivate() {
      return hidden();
    }

    private String hidden() {
      return "";
    }

    public static String shared() {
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
    public String handle(T value) {
      return String.valueOf(value);
    }

    public T produce() {
      return null;
    }
  }

  static class PersonHandler extends Base<Person> {}

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Method declared(String name) {
    return Arrays.stream(Handlers.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static HandlerMethod handler(String name) {
    return HandlerMethod.of(method(Handlers.class, name), Handlers.class, LABEL, KIND);
  }

  @Nested
  class Identity {

    @Test
    void describe_names_the_label_the_bean_class_and_the_method() {
      var m = method(Handlers.class, "getWeather");

      assertThat(HandlerMethod.describe(LABEL, m, PersonHandler.class))
          .isEqualTo(LABEL + " " + PersonHandler.class.getName() + ".getWeather");
    }

    @Test
    void handler_keeps_method_and_bean_class() {
      var m = method(Handlers.class, "getWeather");
      var handler = HandlerMethod.of(m, Handlers.class, LABEL, KIND);

      assertThat(handler.method()).isEqualTo(m);
      assertThat(handler.beanClass()).isEqualTo(Handlers.class);
    }
  }

  @Nested
  class Method_modifiers {

    private void assertRejected(String methodName, String reason) {
      var m = declared(methodName);

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(LABEL + " " + Handlers.class.getName() + "." + methodName)
          .hasMessageContaining(reason);
    }

    @Test
    void a_package_private_method_is_rejected() {
      assertRejected("packagePrivate", "must be public");
    }

    @Test
    void a_private_method_is_rejected() {
      assertRejected("hidden", "must be public");
    }

    @Test
    void a_static_method_is_rejected() {
      assertRejected("shared", "must not be static");
    }
  }

  @Nested
  class Parameters {

    @Test
    void param_name_from_clew_param_then_the_parameter_name_and_never_methodicals_named() {
      assertThat(handler("params").parameters())
          .extracting(HandlerParameter::name)
          .containsExactly("fromClewParam", "b", "fromParameterName", "d");
    }

    @Test
    void optional_parameter_is_not_required() {
      assertThat(handler("optionals").parameters().getFirst().required()).isFalse();
    }

    @Test
    void required_false_is_honoured() {
      assertThat(handler("optionals").parameters().get(1).required()).isFalse();
    }

    @Test
    void parameters_are_required_by_default() {
      assertThat(handler("getWeather").parameters().getFirst().required()).isTrue();
    }

    @Test
    void context_parameter_is_never_required_and_has_no_description() {
      assertThat(handler("withContext").parameters())
          .extracting(
              HandlerParameter::isContext,
              HandlerParameter::required,
              HandlerParameter::description)
          .containsExactly(tuple(true, false, null), tuple(false, true, null));
    }

    @Test
    void a_wildcard_that_does_not_reach_a_context_is_an_ordinary_parameter() {
      assertThat(handler("stringLowerBound").parameters())
          .singleElement()
          .satisfies(parameter -> assertThat(parameter.name()).isEqualTo("values"));
    }

    @Test
    void clew_param_on_a_context_parameter_fails_startup_naming_its_position() {
      var m = method(Handlers.class, "annotatedContext");

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              LABEL
                  + " "
                  + Handlers.class.getName()
                  + ".annotatedContext: parameter 1 is a ClewToolContext and must not carry"
                  + " @ClewParam");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "optionalContext",
          "contextList",
          "contextArray",
          "contextGenericArray",
          "contextLowerBound",
          "contextMap",
          "contextImplementation",
          "genericContextImplementation"
        })
    void a_wrapped_or_implemented_context_fails_startup_naming_its_position(String name) {
      var m = method(Handlers.class, name);

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(LABEL + " " + Handlers.class.getName() + "." + name)
          .hasMessageContaining("parameter 0")
          .hasMessageContaining("wraps or implements ClewToolContext")
          .hasMessageContaining("declare a plain ClewToolContext parameter");
    }

    @Test
    void a_context_parameter_never_clashes_with_an_argument_name() {
      assertThat(handler("contextNamedLikeAnArgument").parameters())
          .extracting(HandlerParameter::name)
          .containsExactly("city", "city");
    }

    @Test
    void description_comes_from_clew_param_and_empty_is_null() {
      assertThat(handler("optionals").parameters())
          .extracting(HandlerParameter::description)
          .containsExactly(null, "A note", null);
    }

    @Test
    void type_variable_resolved_against_subclass() {
      var handler =
          HandlerMethod.of(method(PersonHandler.class, "handle"), PersonHandler.class, LABEL, KIND);

      assertThat(handler.parameters().getFirst().type().type()).isEqualTo(Person.class);
    }

    @Test
    void parameter_list_is_unmodifiable() {
      var params = handler("getWeather").parameters();

      assertThatThrownBy(params::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void unresolved_parameter_type_variable_is_rejected() {
      var m = method(Handlers.class, "unresolvedParameter");

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Handlers.class.getName())
          .hasMessageContaining("unresolvedParameter")
          .hasMessageContaining("value");
    }
  }

  @Nested
  class Result_type {

    @Test
    void generic_result_type_is_kept() {
      var type = handler("items").resultType();

      assertThat(type.type().getTypeName())
          .isEqualTo("java.util.List<" + Item.class.getName() + ">");
    }

    @Test
    void result_type_resolved_against_subclass() {
      var handler =
          HandlerMethod.of(
              method(PersonHandler.class, "produce"), PersonHandler.class, LABEL, KIND);

      assertThat(handler.resultType().type()).isEqualTo(Person.class);
    }

    @Test
    void void_resolves_to_the_void_marker() {
      var handler = handler("nothing");

      assertThat(handler.resultType()).isEqualTo(HandlerMethod.VOID);
      assertThat(handler.returnsVoid()).isTrue();
    }

    @Test
    void boxed_void_resolves_to_the_void_marker() {
      assertThat(handler("boxedNothing").resultType()).isEqualTo(HandlerMethod.VOID);
    }

    @Test
    void a_value_result_is_not_void() {
      assertThat(handler("getWeather").returnsVoid()).isFalse();
    }
  }

  @Nested
  class Rejected_result_types {

    private void assertRejected(String methodName, String typeFragment) {
      var m = method(Handlers.class, methodName);

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(LABEL + " " + Handlers.class.getName() + "." + methodName)
          .hasMessageContaining(typeFragment);
    }

    @Test
    void optional_is_rejected_without_advising_null_or_a_tool_exception() {
      var m = method(Handlers.class, "optional");

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("java.util.Optional<java.lang.String>")
          .hasMessageContaining("return the value instead of an Optional")
          .hasMessageNotContaining("ClewToolException")
          .hasMessageNotContaining("or null");
    }

    @Test
    void optional_advice_is_worded_for_every_primitive() {
      var m = method(Handlers.class, "optional");

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining("nullable field")
          .hasMessageNotContaining("schema");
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
      var listOfAnything = TypeRef.returnType(Handlers.class.getMethod("wildcard"), Handlers.class);
      var wildcard = listOfAnything.typeArguments().getFirst();

      assertThat(HandlerMethod.resultTypeProblem(wildcard))
          .hasValueSatisfying(
              problem -> assertThat(problem).contains("wildcard").doesNotContain("schema"));
    }
  }

  @Nested
  class Accepted_result_types {

    @Test
    void wildcard_inside_a_list_is_accepted() {
      assertThat(handler("wildcard").resultType().type().getTypeName())
          .isEqualTo("java.util.List<?>");
    }

    @Test
    void wildcard_inside_a_map_is_accepted() {
      assertThat(handler("wildcardMap").resultType().type().getTypeName())
          .isEqualTo("java.util.Map<java.lang.String, ?>");
    }

    @Test
    void bounded_wildcard_inside_a_list_is_accepted() {
      assertThat(handler("boundedWildcard").resultType().type().getTypeName())
          .isEqualTo("java.util.List<? extends " + Item.class.getName() + ">");
    }
  }

  @Nested
  class Validation {

    @Test
    void method_must_belong_to_the_bean_class() {
      var m = method(Handlers.class, "getWeather");

      assertThatThrownBy(() -> HandlerMethod.of(m, PersonHandler.class, LABEL, KIND))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("getWeather");
    }

    @Test
    void duplicate_parameter_names_are_rejected_naming_the_name_and_positions() {
      var m = method(Handlers.class, "duplicateNames");

      assertThatThrownBy(() -> HandlerMethod.of(m, Handlers.class, LABEL, KIND))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(LABEL + " " + Handlers.class.getName() + ".duplicateNames")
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
      assertThatThrownBy(() -> HandlerMethod.of(m, compiled, LABEL, KIND))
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

      assertThat(HandlerMethod.of(m, compiled, LABEL, KIND).parameters())
          .extracting(HandlerParameter::name)
          .containsExactly("city");
    }

    @Test
    void a_context_parameter_needs_no_name() throws Exception {
      var compiled = WithoutParametersFlag.compile();
      var m = compiled.getMethod("withContext", String.class, ClewToolContext.class);

      assertThat(m.getParameters()[1].isNamePresent()).isFalse();
      assertThat(HandlerMethod.of(m, compiled, LABEL, KIND).parameters())
          .extracting(HandlerParameter::isContext)
          .containsExactly(false, true);
    }
  }

  /** A user type that extends a context base, which a handler must not ask for. */
  interface OwnRequestContext extends ClewRequestContext {}

  /** A record that holds a context, which a handler must not ask for. */
  record ToolContextHolder(String city, ClewToolContext ctx) {}

  /** A record that refers to itself, which the wrapped-context check must not loop on. */
  record Tree(String name, List<Tree> children) {}

  static class ContextKinds {
    public String tool(ClewToolContext ctx) {
      return String.valueOf(ctx);
    }

    public String prompt(ClewPromptContext ctx) {
      return String.valueOf(ctx);
    }

    public String resource(ClewResourceContext ctx) {
      return String.valueOf(ctx);
    }

    public String completion(ClewCompletionContext ctx) {
      return String.valueOf(ctx);
    }

    public String event(ClewEventContext ctx) {
      return String.valueOf(ctx);
    }

    public String eventRead(ClewEventReadContext ctx) {
      return String.valueOf(ctx);
    }

    public String request(ClewRequestContext ctx) {
      return String.valueOf(ctx);
    }

    public String interactive(ClewInteractiveContext ctx) {
      return String.valueOf(ctx);
    }

    public String optionalPrompt(Optional<ClewPromptContext> ctx) {
      return String.valueOf(ctx);
    }

    public String completionList(List<ClewCompletionContext> contexts) {
      return String.valueOf(contexts);
    }

    public String resourceArray(ClewResourceContext[] contexts) {
      return Arrays.toString(contexts);
    }

    public String ownRequest(OwnRequestContext ctx) {
      return String.valueOf(ctx);
    }

    public String holder(ToolContextHolder holder) {
      return String.valueOf(holder);
    }

    public String tree(Tree tree) {
      return String.valueOf(tree);
    }
  }

  private static final List<String> CONTEXT_METHODS =
      List.of("tool", "prompt", "resource", "completion", "event", "request", "interactive");

  private static final Map<String, String> CONTEXT_TYPES =
      Map.of(
          "tool", "ClewToolContext",
          "prompt", "ClewPromptContext",
          "resource", "ClewResourceContext",
          "completion", "ClewCompletionContext",
          "event", "ClewEventContext",
          "request", "ClewRequestContext",
          "interactive", "ClewInteractiveContext");

  static List<Arguments> wrongContexts() {
    return Arrays.stream(HandlerKind.values())
        .flatMap(kind ->
            CONTEXT_METHODS.stream()
                .filter(name -> !name.equals(kindWord(kind)))
                .map(name -> Arguments.of(kind, name)))
        .toList();
  }

  private static String kindWord(HandlerKind kind) {
    return kind.name().toLowerCase(Locale.ROOT);
  }

  private static String subject(String name) {
    return LABEL + " " + ContextKinds.class.getName() + "." + name;
  }

  @Nested
  class Context_types {

    @ParameterizedTest
    @EnumSource(HandlerKind.class)
    void each_kind_takes_its_own_context(HandlerKind kind) {
      String name = kindWord(kind);
      var m = method(ContextKinds.class, name);

      assertThat(HandlerMethod.of(m, ContextKinds.class, LABEL, kind).parameters())
          .singleElement()
          .satisfies(parameter -> {
            assertThat(parameter.isContext()).isTrue();
            assertThat(parameter.required()).isFalse();
            assertThat(parameter.type().erasure()).isEqualTo(kind.contextType());
          });
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.engine.handler.HandlerMethodTest#wrongContexts")
    void another_context_type_fails_startup_naming_the_one_to_declare(
        HandlerKind kind, String name) {
      var m = method(ContextKinds.class, name);

      assertThatThrownBy(() -> HandlerMethod.of(m, ContextKinds.class, LABEL, kind))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "%s: parameter 0 is a %s; %s takes a %s"
                  .formatted(
                      subject(name),
                      CONTEXT_TYPES.get(name),
                      kind.noun(),
                      CONTEXT_TYPES.get(kindWord(kind))));
    }

    @Test
    void a_prompt_declaring_a_tool_context_is_told_to_declare_a_prompt_context() {
      var m = method(ContextKinds.class, "tool");

      assertThatThrownBy(() -> HandlerMethod.of(m, ContextKinds.class, LABEL, HandlerKind.PROMPT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              subject("tool")
                  + ": parameter 0 is a ClewToolContext; a prompt takes a"
                  + " ClewPromptContext");
    }

    @ParameterizedTest
    @CsvSource({
      "optionalPrompt, ClewPromptContext",
      "completionList, ClewCompletionContext",
      "resourceArray, ClewResourceContext",
      "ownRequest, ClewRequestContext",
      "holder, ClewToolContext"
    })
    void a_wrapped_or_subtyped_context_fails_startup_naming_the_type_found(
        String name, String found) {
      var m = method(ContextKinds.class, name);

      assertThatThrownBy(() -> HandlerMethod.of(m, ContextKinds.class, LABEL, HandlerKind.PROMPT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(name) + ": parameter 0 has type ")
          .hasMessageEndingWith(
              ", which wraps or implements %s; declare a plain ClewPromptContext parameter"
                  .formatted(found));
    }

    @Test
    void an_event_method_declaring_a_sources_read_context_is_told_to_declare_the_event_context() {
      var m = method(ContextKinds.class, "eventRead");

      assertThatThrownBy(() -> HandlerMethod.of(m, ContextKinds.class, LABEL, HandlerKind.EVENT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              subject("eventRead")
                  + ": parameter 0 has type "
                  + ClewEventReadContext.class.getName()
                  + ", which wraps or implements ClewEventContext; declare a plain"
                  + " ClewEventContext parameter");
    }

    @Test
    void a_record_that_refers_to_itself_is_an_ordinary_parameter() {
      var m = method(ContextKinds.class, "tree");

      assertThat(HandlerMethod.of(m, ContextKinds.class, LABEL, KIND).parameters())
          .singleElement()
          .satisfies(parameter -> assertThat(parameter.isContext()).isFalse());
    }
  }
}
