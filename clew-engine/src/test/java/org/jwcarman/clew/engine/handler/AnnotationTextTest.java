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

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewCompletion;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.tool.ToolSignature;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AnnotationTextTest {

  private static final AnnotationText UPPER_CASE = text -> text.toUpperCase(Locale.ROOT);
  private static final StringConverter STRINGS = new DefaultStringConverter();

  public static class Handlers {
    @ClewTool(name = "my-tool", title = "a title", description = "a description")
    public String tool(@ClewParam(description = "a city") String city) {
      return city;
    }

    @ClewPrompt(name = "my-prompt", title = "a title", description = "a description")
    public String prompt(@ClewParam(description = "a topic") String topic) {
      return topic;
    }

    @ClewResource(
        uri = "file:///readme",
        name = "my-resource",
        title = "a title",
        description = "a description")
    public String resource() {
      return "";
    }

    @ClewResourceTemplate(
        uriTemplate = "files://{id}",
        name = "my-template",
        title = "a title",
        description = "a description")
    public String template(@ClewParam(description = "an id") String id) {
      return id;
    }

    @ClewCompletion(prompt = "my-prompt", argument = "topic")
    public List<String> complete(
        String topic, @ClewParam(description = "a tone") Optional<String> tone) {
      return List.of(topic + tone);
    }

    @ClewTool
    public String bare() {
      return "";
    }
  }

  private static Method declared(String name) {
    return Arrays.stream(Handlers.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  @Nested
  class Resolving_each_signature_kind {

    @Test
    void a_tool_resolves_title_description_and_parameter_but_not_name() {
      ToolSignature signature = ToolSignature.of(declared("tool"), Handlers.class, UPPER_CASE);

      assertThat(signature.name()).isEqualTo("my-tool");
      assertThat(signature.title()).isEqualTo("A TITLE");
      assertThat(signature.description()).isEqualTo("A DESCRIPTION");
      assertThat(signature.parameters().getFirst().description()).isEqualTo("A CITY");
    }

    @Test
    void a_prompt_resolves_title_description_and_parameter_but_not_name() {
      PromptSignature signature =
          PromptSignature.of(declared("prompt"), Handlers.class, STRINGS, UPPER_CASE);

      assertThat(signature.name()).isEqualTo("my-prompt");
      assertThat(signature.title()).isEqualTo("A TITLE");
      assertThat(signature.description()).isEqualTo("A DESCRIPTION");
      assertThat(signature.handler().parameters().getFirst().description()).isEqualTo("A TOPIC");
    }

    @Test
    void a_resource_resolves_title_and_description_but_not_name_or_uri() {
      ResourceSignature signature =
          ResourceSignature.of(declared("resource"), Handlers.class, UPPER_CASE);

      assertThat(signature.name()).isEqualTo("my-resource");
      assertThat(signature.uri()).isEqualTo("file:///readme");
      assertThat(signature.title()).isEqualTo("A TITLE");
      assertThat(signature.description()).isEqualTo("A DESCRIPTION");
    }

    @Test
    void a_resource_template_resolves_title_description_and_parameter_but_not_name_or_template() {
      ResourceTemplateSignature signature =
          ResourceTemplateSignature.of(declared("template"), Handlers.class, STRINGS, UPPER_CASE);

      assertThat(signature.name()).isEqualTo("my-template");
      assertThat(signature.uriTemplate()).isEqualTo("files://{id}");
      assertThat(signature.title()).isEqualTo("A TITLE");
      assertThat(signature.description()).isEqualTo("A DESCRIPTION");
      assertThat(signature.handler().parameters().getFirst().description()).isEqualTo("AN ID");
    }

    @Test
    void a_completion_resolves_a_parameter_description() {
      CompletionSignature signature =
          CompletionSignature.of(declared("complete"), Handlers.class, STRINGS, UPPER_CASE);

      assertThat(signature.handler().parameters().get(1).description()).isEqualTo("A TONE");
    }
  }

  @Nested
  class Keeping_the_existing_behaviour {

    @Test
    void the_plain_factories_leave_text_verbatim() {
      assertThat(ToolSignature.of(declared("tool"), Handlers.class).title()).isEqualTo("a title");
    }

    @Test
    void an_empty_title_stays_null() {
      ToolSignature signature = ToolSignature.of(declared("bare"), Handlers.class, UPPER_CASE);

      assertThat(signature.title()).isNull();
      assertThat(signature.description()).isNull();
    }
  }

  @Nested
  class Failing {

    @Test
    void an_unresolvable_description_names_the_handler_and_the_attribute() {
      AnnotationText failing =
          text -> {
            throw new IllegalArgumentException("Could not resolve placeholder 'x'");
          };
      Method tool = declared("tool");

      assertThatThrownBy(() -> ToolSignature.of(tool, Handlers.class, failing))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tool method " + Handlers.class.getName() + ".tool")
          .hasMessageContaining("@ClewParam description of parameter 'city'")
          .hasMessageContaining("has a placeholder that cannot be resolved")
          .hasMessageContaining("Could not resolve placeholder 'x'");
    }
  }
}
