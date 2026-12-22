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
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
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
    @ClewPrompt(description = "Code review")
    public String codeReview(@Schema(description = "The code") String code) {
      return code;
    }

    @ClewPrompt(name = "explicit", title = "Explicit Title", description = "Does things")
    public String named() {
      return "";
    }

    @ClewPrompt(description = "Arguments")
    public String arguments(
        @Schema(description = "The language") @ClewParam(name = "lang") String language,
        @Schema(description = "The style") @Nullable String style,
        @Schema(description = "The tone") Optional<Tone> tone,
        @Schema(description = "The count") int count) {
      return language + style + tone + count;
    }

    @ClewPrompt(description = "With context")
    public String withContext(
        ClewPromptContext arg0, @Schema(description = "The topic") String topic) {
      return topic;
    }

    @ClewPrompt(description = "With record")
    public String withRecord(@Schema(description = "The person") Person person) {
      return person.name();
    }

    @ClewPrompt(description = "Identified")
    public String identified(
        @Schema(description = "The id") UUID id,
        @Schema(description = "The since") Optional<LocalDate> since) {
      return id + " " + since;
    }

    @ClewPrompt(description = "Number")
    public Integer number() {
      return 1;
    }

    @ClewPrompt(description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewPrompt(description = "Strings")
    public List<String> strings() {
      return List.of();
    }

    @ClewPrompt(description = "Text")
    public TextContent text() {
      return TextContent.of("");
    }

    @ClewPrompt(description = "Image")
    public ImageContent image() {
      return ImageContent.of("", "image/png");
    }

    @ClewPrompt(description = "Block")
    public ContentBlock block() {
      return TextContent.of("");
    }

    @ClewPrompt(description = "Message")
    public PromptMessage message() {
      return null;
    }

    @ClewPrompt(description = "Messages")
    public List<PromptMessage> messages() {
      return List.of();
    }

    @ClewPrompt(description = "Array list")
    public ArrayList<PromptMessage> arrayList() {
      return new ArrayList<>();
    }

    @ClewPrompt(description = "Wildcard messages")
    public List<? extends PromptMessage> wildcardMessages() {
      return List.of();
    }

    @ClewPrompt(description = "Wildcard objects")
    public List<? extends Object> wildcardObjects() {
      return List.of();
    }

    @ClewPrompt(description = "Result")
    public GetPromptResult result() {
      return null;
    }

    @ClewPrompt(name = "caf\u00e9", description = "Non ascii name")
    public String nonAsciiName() {
      return "";
    }

    @ClewPrompt(name = "bad\nname", description = "Control character name")
    public String controlCharacterName() {
      return "";
    }

    @ClewPrompt(description = "Headed")
    public String headed(
        @Schema(description = "The tone") @ClewParam(header = "Tone") String tone) {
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
    void the_default_name_is_snake_case() {
      assertThat(signature("codeReview").name()).isEqualTo("code_review");
    }

    @Test
    void name_title_and_description_come_from_clew_prompt() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
    }

    @Test
    void an_empty_title_is_null() {
      assertThat(signature("codeReview").title()).isNull();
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
              new PromptArgument("style", null, "The style", false),
              new PromptArgument("tone", null, "The tone", false),
              new PromptArgument("count", null, "The count", true));
    }

    @Test
    void context_parameter_is_not_an_argument() {
      assertThat(signature("withContext").arguments())
          .containsExactly(new PromptArgument("topic", null, "The topic", true));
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
              new PromptArgument("id", null, "The id", true),
              new PromptArgument("since", null, "The since", false));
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
          .containsExactly(new PromptArgument("person", null, "The person", true));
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
