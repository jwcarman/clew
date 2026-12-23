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
package org.jwcarman.clew.engine.completion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.model.completion.CompleteResult;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CompletionSignatureTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  record Point(int x, int y) {}

  public static class Completers {
    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name, ClewCompletionContext context, Optional<String> tone) {
      return List.of(name + tone + context);
    }

    @ClewCompletion(resourceTemplate = "files://{bucket}/{+path}", argument = "path")
    public CompleteResult paths(@ClewParam(name = "path") String partial) {
      return CompleteResult.of(List.of(partial));
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<? extends String> wildcard(String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", resourceTemplate = "files://{id}", argument = "name")
    public List<String> both(String name) {
      return List.of(name);
    }

    @ClewCompletion(argument = "name")
    public List<String> neither(String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", argument = "")
    public List<String> noArgument(String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public String string(String name) {
      return name;
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<Integer> integers(String name) {
      return List.of(name.length());
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public void nothing(String name) {
      // returns nothing
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> unconvertible(Point name) {
      return List.of(name.toString());
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> unconvertibleContext(String name, Point other) {
      return List.of(name + other);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> requiredContext(String name, String tone) {
      return List.of(name + tone);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> primitiveContext(String name, int count) {
      return List.of(name + count);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> optionalContext(
        String name, Optional<String> tone, @Nullable Integer count) {
      return List.of(name + tone + count);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> headed(@ClewParam(header = "Name") String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", argument = "count")
    public List<String> requiredPrimitiveArgument(int count) {
      return List.of(String.valueOf(count));
    }

    public List<String> notAnnotated(String name) {
      return List.of(name);
    }
  }

  private static Method method(String name) {
    for (Method m : Completers.class.getDeclaredMethods()) {
      if (m.getName().equals(name)) {
        return m;
      }
    }
    throw new IllegalArgumentException(name);
  }

  private static CompletionSignature of(String name) {
    return CompletionSignature.of(method(name), Completers.class, STRINGS);
  }

  @Nested
  class Deriving {

    @Test
    void a_prompt_completer_names_its_prompt_and_argument() {
      CompletionSignature signature = of("names");

      assertThat(signature.ref()).isEqualTo(CompletionRef.prompt("greeting"));
      assertThat(signature.argument()).isEqualTo("name");
      assertThat(signature.handler().parameters())
          .extracting(HandlerParameter::name)
          .containsExactly("name", "context", "tone");
    }

    @Test
    void a_template_completer_names_its_template_and_variable() {
      CompletionSignature signature = of("paths");

      assertThat(signature.ref())
          .isEqualTo(CompletionRef.resourceTemplate("files://{bucket}/{+path}"));
      assertThat(signature.argument()).isEqualTo("path");
    }

    @Test
    void a_list_of_a_wildcard_bounded_by_string_is_accepted() {
      assertThat(of("wildcard").argument()).isEqualTo("name");
    }

    @Test
    void optional_and_not_required_context_parameters_are_accepted() {
      CompletionSignature signature = of("optionalContext");

      assertThat(signature.handler().parameters())
          .extracting(HandlerParameter::name)
          .containsExactly("name", "tone", "count");
    }

    @Test
    void a_required_completed_argument_is_accepted_even_when_primitive() {
      assertThat(of("requiredPrimitiveArgument").argument()).isEqualTo("count");
    }

    @Test
    void a_method_without_the_annotation_is_rejected() {
      Method m = method("notAnnotated");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("@ClewCompletion");
    }
  }

  @Nested
  class Rejecting {

    @Test
    void both_refs_fail() {
      Method m = method("both");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.both")
          .hasMessageContaining("exactly one of prompt and resourceTemplate");
    }

    @Test
    void no_ref_fails() {
      Method m = method("neither");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.neither")
          .hasMessageContaining("exactly one of prompt and resourceTemplate");
    }

    @Test
    void an_empty_argument_fails() {
      Method m = method("noArgument");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.noArgument")
          .hasMessageContaining("argument");
    }

    @ParameterizedTest
    @ValueSource(strings = {"string", "integers", "nothing"})
    void unsupported_return_type_fails(String name) {
      Method m = method(name);

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers." + name)
          .hasMessageContaining("List<String> or CompleteResult");
    }

    @Test
    void a_required_context_parameter_fails() {
      Method m = method("requiredContext");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.requiredContext")
          .hasMessageContaining("parameter 'tone'")
          .hasMessageContaining(
              "declare it Optional or @Nullable; clients need not send context.arguments");
    }

    @Test
    void a_primitive_context_parameter_fails() {
      Method m = method("primitiveContext");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.primitiveContext")
          .hasMessageContaining("parameter 'count'")
          .hasMessageContaining("primitive");
    }

    @Test
    void a_required_primitive_error_names_optional_or_nullable() {
      Method m = method("primitiveContext");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("declare it Optional or @Nullable");
    }

    @Test
    void a_header_parameter_fails() {
      Method m = method("headed");

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.headed")
          .hasMessageContaining("'name'")
          .hasMessageContaining("@ClewParam(header");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unconvertible", "unconvertibleContext"})
    void an_unconvertible_parameter_fails(String name) {
      Method m = method(name);

      assertThatThrownBy(() -> CompletionSignature.of(m, Completers.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers." + name)
          .hasMessageContaining("Point");
    }
  }
}
