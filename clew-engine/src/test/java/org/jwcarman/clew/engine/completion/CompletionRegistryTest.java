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
import static org.jwcarman.clew.api.ClewIdentity.ANONYMOUS;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CompletionRegistryTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  public static class Primitives {
    @ClewPrompt(description = "Greeting")
    public String greeting(
        @Schema(description = "The name") String name,
        @Schema(description = "The tone") Optional<String> tone,
        ClewPromptContext context) {
      return name + tone + context;
    }

    @ClewResourceTemplate(uriTemplate = "files://{bucket}/{+path}", description = "File")
    public String file(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The path") String path) {
      return bucket + path;
    }
  }

  public static class Completers {
    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name, Optional<String> tone, ClewCompletionContext context) {
      return List.of(name + tone + context);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> moreNames(String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", argument = "tone")
    public List<String> tones(String tone) {
      return List.of(tone);
    }

    @ClewCompletion(prompt = "farewell", argument = "name")
    public List<String> unknownPrompt(String name) {
      return List.of(name);
    }

    @ClewCompletion(prompt = "greeting", argument = "nickname")
    public List<String> unknownArgument(String nickname) {
      return List.of(nickname);
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> strayParameter(String name, Optional<String> mood) {
      return List.of(name + mood);
    }

    @ClewCompletion(resourceTemplate = "files://{bucket}/{+path}", argument = "path")
    public List<String> paths(String path, Optional<String> bucket) {
      return List.of(path + bucket);
    }

    @ClewCompletion(resourceTemplate = "files://{other}/{+path}", argument = "path")
    public List<String> unknownTemplate(String path) {
      return List.of(path);
    }

    @ClewCompletion(resourceTemplate = "files://{bucket}/{+path}", argument = "name")
    public List<String> notAVariable(String name) {
      return List.of(name);
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final PromptRegistry prompts = new PromptRegistry();
  private final ResourceRegistry resources = new ResourceRegistry();
  private final CompletionRegistry registry = new CompletionRegistry(prompts, resources);

  private static Method method(Class<?> type, String name) {
    for (Method m : type.getDeclaredMethods()) {
      if (m.getName().equals(name)) {
        return m;
      }
    }
    throw new IllegalArgumentException(name);
  }

  private static RegisteredCompletion completer(String name) {
    return RegisteredCompletion.of(
        CompletionSignature.of(method(Completers.class, name), Completers.class, STRINGS),
        new Completers(),
        STRINGS);
  }

  @BeforeEach
  void register_the_prompt_and_template() {
    prompts.register(
        RegisteredPrompt.of(
            PromptSignature.of(method(Primitives.class, "greeting"), Primitives.class, STRINGS),
            new Primitives(),
            STRINGS));
    resources.register(
        RegisteredResourceTemplate.of(
            ResourceTemplateSignature.of(
                method(Primitives.class, "file"), Primitives.class, STRINGS),
            new Primitives(),
            STRINGS));
  }

  @Nested
  class Registering {

    @Test
    void a_prompt_argument_completer_registers_and_is_found() {
      RegisteredCompletion names = completer("names");

      registry.register(names);

      assertThat(registry.find(CompletionRef.prompt("greeting"), "name")).containsSame(names);
      assertThat(registry.find(CompletionRef.prompt("greeting"), "tone")).isEmpty();
      assertThat(registry.isEmpty()).isFalse();
    }

    @Test
    void template_variable_completer_registers() {
      RegisteredCompletion paths = completer("paths");

      registry.register(paths);

      assertThat(registry.find(CompletionRef.resourceTemplate("files://{bucket}/{+path}"), "path"))
          .containsSame(paths);
    }

    @Test
    void an_empty_registry_is_empty() {
      assertThat(registry.isEmpty()).isTrue();
    }

    @Test
    void all_lists_the_completers_in_registration_order() {
      RegisteredCompletion paths = completer("paths");
      RegisteredCompletion names = completer("names");
      registry.register(paths);
      registry.register(names);

      assertThat(registry.all()).containsExactly(paths, names);
    }

    @Test
    void a_static_resource_uri_is_recognised_but_not_known() {
      assertThat(
              registry.namesStaticResource(
                  CompletionRef.resourceTemplate("files://{bucket}/{+path}"), ANONYMOUS))
          .isFalse();
      assertThat(registry.namesStaticResource(CompletionRef.prompt("greeting"), ANONYMOUS))
          .isFalse();
    }

    @Test
    void a_file_view_is_a_static_resource_to_every_caller() {
      resources.register(
          new StaticResource(
              new Resource("ui://weather", "weather", null, null, null, null, null, null, null),
              () -> ReadResourceResult.of(TextResourceContents.of("ui://weather", "<p>w</p>")),
              false));

      assertThat(
              registry.namesStaticResource(
                  CompletionRef.resourceTemplate("ui://weather"), ANONYMOUS))
          .isTrue();
    }

    @Test
    void registration_after_freeze_is_rejected() {
      registry.freeze();
      RegisteredCompletion names = completer("names");

      assertThatThrownBy(() -> registry.register(names))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("already published");
    }

    @Test
    void freezing_is_what_completion_handlers_do() {
      CompletionHandlers handlers =
          new CompletionHandlers(
              registry,
              new CompletionResultMapper(json),
              new HandlerFailures(new ExceptionTranslators(List.of()), json, json),
              json,
              TestReplays.replay(json));
      handlers.registerWith(new MethodRegistry());
      RegisteredCompletion names = completer("names");

      assertThatThrownBy(() -> registry.register(names)).isInstanceOf(IllegalStateException.class);
    }
  }

  @Nested
  class Failing_startup {

    @Test
    void unknown_prompt_fails_startup() {
      RegisteredCompletion completer = completer("unknownPrompt");

      assertThatThrownBy(() -> registry.register(completer))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.unknownPrompt")
          .hasMessageContaining("prompt 'farewell'")
          .hasMessageContaining("does not exist");
    }

    @Test
    void unknown_template_fails_startup() {
      RegisteredCompletion completer = completer("unknownTemplate");

      assertThatThrownBy(() -> registry.register(completer))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.unknownTemplate")
          .hasMessageContaining("resource template 'files://{other}/{+path}'")
          .hasMessageContaining("does not exist");
    }

    @Test
    void unknown_argument_fails_startup() {
      RegisteredCompletion completer = completer("unknownArgument");

      assertThatThrownBy(() -> registry.register(completer))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.unknownArgument")
          .hasMessageContaining("'nickname'")
          .hasMessageContaining("[name, tone]");
    }

    @Test
    void a_template_completer_for_something_not_a_variable_fails_startup() {
      RegisteredCompletion completer = completer("notAVariable");

      assertThatThrownBy(() -> registry.register(completer))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.notAVariable")
          .hasMessageContaining("'name'")
          .hasMessageContaining("[bucket, path]");
    }

    @Test
    void parameter_outside_the_argument_set_fails() {
      RegisteredCompletion completer = completer("strayParameter");

      assertThatThrownBy(() -> registry.register(completer))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.strayParameter")
          .hasMessageContaining("parameter 'mood'")
          .hasMessageContaining("[name, tone]");
    }

    @Test
    void duplicate_completer_fails() {
      registry.register(completer("names"));
      RegisteredCompletion again = completer("moreNames");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Completers.names")
          .hasMessageContaining("Completers.moreNames")
          .hasMessageContaining("argument 'name' of prompt 'greeting'");
    }
  }

  @Nested
  class Arguments_visible_to_a_caller {

    @Test
    void are_every_argument_of_a_registered_prompt_whether_or_not_it_has_a_completer() {
      registry.register(completer("names"));
      registry.freeze();

      assertThat(registry.argumentsVisibleTo(CompletionRef.prompt("greeting"), ANONYMOUS))
          .contains(List.of("name", "tone"));
    }

    @Test
    void leave_out_a_context_parameter() {
      registry.freeze();

      assertThat(registry.argumentsVisibleTo(CompletionRef.prompt("greeting"), ANONYMOUS))
          .hasValueSatisfying(arguments -> assertThat(arguments).doesNotContain("context"));
    }

    @Test
    void are_the_variables_of_a_template() {
      CompletionRef ref = CompletionRef.resourceTemplate("files://{bucket}/{+path}");
      registry.freeze();

      assertThat(registry.argumentsVisibleTo(ref, ANONYMOUS)).contains(List.of("bucket", "path"));
    }

    @Test
    void are_empty_for_an_unknown_prompt_or_template() {
      registry.freeze();

      assertThat(registry.argumentsVisibleTo(CompletionRef.prompt("farewell"), ANONYMOUS))
          .isEmpty();
      assertThat(
              registry.argumentsVisibleTo(
                  CompletionRef.resourceTemplate("files://{id}"), ANONYMOUS))
          .isEmpty();
    }

    @Test
    void are_empty_for_a_template_written_other_than_as_registered() {
      registry.freeze();

      assertThat(
              registry.argumentsVisibleTo(
                  CompletionRef.resourceTemplate("files://{a}/{+b}"), ANONYMOUS))
          .isEmpty();
    }
  }
}
