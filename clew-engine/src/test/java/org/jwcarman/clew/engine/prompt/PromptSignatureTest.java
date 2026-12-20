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
package org.jwcarman.clew.engine.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.prompt.PromptArgument;
import org.jwcarman.clew.model.prompt.PromptMessage;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PromptSignatureTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  enum Tone {
    FORMAL,
    CASUAL
  }

  record Person(String name) {}

  static class Prompts {
    @ClewPrompt
    public String codeReview(String code) {
      return code;
    }

    @ClewPrompt(name = "explicit", title = "Explicit Title", description = "Does things")
    public String named() {
      return "";
    }

    @ClewPrompt
    public String arguments(
        @Schema(description = "The language") @ClewParam(name = "lang") String language,
        @Nullable String style,
        Optional<Tone> tone,
        int count) {
      return language + style + tone + count;
    }

    @ClewPrompt
    public String withContext(ClewContext arg0, String topic) {
      return topic;
    }

    @ClewPrompt
    public String withRecord(Person person) {
      return person.name();
    }

    @ClewPrompt
    public String identified(UUID id, Optional<LocalDate> since) {
      return id + " " + since;
    }

    @ClewPrompt
    public Integer number() {
      return 1;
    }

    @ClewPrompt
    public void nothing() {
      // returns nothing
    }

    @ClewPrompt
    public List<String> strings() {
      return List.of();
    }

    @ClewPrompt
    public TextContent text() {
      return TextContent.of("");
    }

    @ClewPrompt
    public ImageContent image() {
      return ImageContent.of("", "image/png");
    }

    @ClewPrompt
    public ContentBlock block() {
      return TextContent.of("");
    }

    @ClewPrompt
    public PromptMessage message() {
      return null;
    }

    @ClewPrompt
    public List<PromptMessage> messages() {
      return List.of();
    }

    @ClewPrompt
    public ArrayList<PromptMessage> arrayList() {
      return new ArrayList<>();
    }

    @ClewPrompt
    public List<? extends PromptMessage> wildcardMessages() {
      return List.of();
    }

    @ClewPrompt
    public List<? extends Object> wildcardObjects() {
      return List.of();
    }

    @ClewPrompt
    public GetPromptResult result() {
      return null;
    }

    @ClewPrompt(name = "caf\u00e9")
    public String nonAsciiName() {
      return "";
    }

    @ClewPrompt(name = "bad\nname")
    public String controlCharacterName() {
      return "";
    }

    @ClewPrompt
    public String headed(@ClewParam(header = "Tone") String tone) {
      return tone;
    }
  }

  private static Method declared(String name) {
    return Arrays.stream(Prompts.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static PromptSignature signature(String name) {
    return PromptSignature.of(declared(name), Prompts.class, STRINGS);
  }

  private static String subject(String method) {
    return "Prompt method " + Prompts.class.getName() + "." + method;
  }

  @Nested
  class Naming {

    @Test
    void default_name_is_kebab_case() {
      assertThat(signature("codeReview").name()).isEqualTo("code-review");
    }

    @Test
    void name_title_and_description_come_from_clew_prompt() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
    }

    @Test
    void empty_title_and_description_are_null() {
      var sig = signature("codeReview");

      assertThat(sig.title()).isNull();
      assertThat(sig.description()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"nonAsciiName", "controlCharacterName"})
    void header_unsafe_name_fails_startup(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> PromptSignature.of(m, Prompts.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method))
          .hasMessageContaining("Mcp-Name")
          .hasMessageContaining("so Mcp-Name values need no encoding")
          .hasMessageNotContaining("could never")
          .hasMessageNotContaining("\n");
    }
  }

  @Nested
  class Arguments {

    @Test
    void arguments_follow_parameters_and_clew_param() {
      assertThat(signature("arguments").arguments())
          .containsExactly(
              new PromptArgument("lang", null, "The language", true),
              new PromptArgument("style", null, null, false),
              new PromptArgument("tone", null, null, false),
              new PromptArgument("count", null, null, true));
    }

    @Test
    void context_parameter_is_not_an_argument() {
      assertThat(signature("withContext").arguments())
          .containsExactly(new PromptArgument("topic", null, null, true));
    }

    @Test
    void a_header_parameter_fails_startup() {
      var m = declared("headed");

      assertThatThrownBy(() -> PromptSignature.of(m, Prompts.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("headed"))
          .hasMessageContaining("'tone'")
          .hasMessageContaining("@ClewParam(header");
    }

    @Test
    void record_parameter_fails_startup() {
      var m = declared("withRecord");

      assertThatThrownBy(() -> PromptSignature.of(m, Prompts.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("withRecord"))
          .hasMessageContaining("'person'");
    }

    @Test
    void any_type_the_converter_converts_is_an_argument() {
      assertThat(signature("identified").arguments())
          .containsExactly(
              new PromptArgument("id", null, null, true),
              new PromptArgument("since", null, null, false));
    }

    @Test
    void the_converter_in_use_decides_which_types_are_arguments() {
      var m = declared("withRecord");
      StringConverter people =
          new StringConverter() {
            @Override
            public boolean canConvert(Type target) {
              return target == Person.class;
            }

            @Override
            public Object convert(String value, Type target) {
              return new Person(value);
            }
          };

      assertThat(PromptSignature.of(m, Prompts.class, people).arguments())
          .containsExactly(new PromptArgument("person", null, null, true));
    }
  }

  @Nested
  class Return_types {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "codeReview",
          "text",
          "image",
          "block",
          "message",
          "messages",
          "arrayList",
          "wildcardMessages",
          "result"
        })
    void supported_return_types_are_accepted(String method) {
      assertThat(signature(method).handler().method()).isEqualTo(declared(method));
    }

    @ParameterizedTest
    @ValueSource(strings = {"number", "nothing", "strings", "wildcardObjects"})
    void unsupported_return_type_fails_startup(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> PromptSignature.of(m, Prompts.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method))
          .hasMessageContaining("GetPromptResult");
    }
  }
}
