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

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PromptRegistryTest {

  public static class Prompts {
    @ClewPrompt(description = "First")
    public String first() {
      return "1";
    }

    @ClewPrompt(description = "Second")
    public String second() {
      return "2";
    }

    @ClewPrompt(name = "first", description = "Also first")
    public String alsoFirst() {
      return "1 again";
    }
  }

  private final ObjectMapper json = JsonMapper.builder().build();
  private final StringConverter strings = new DefaultStringConverter();
  private final PromptRegistry registry = new PromptRegistry();

  private RegisteredPrompt prompt(String method) throws NoSuchMethodException {
    return RegisteredPrompt.of(
        PromptSignature.of(Prompts.class.getMethod(method), Prompts.class, strings),
        new Prompts(),
        strings);
  }

  private void registerHandlers() {
    var translators = new ExceptionTranslators(List.of());
    new PromptHandlers(
            registry,
            new PromptResultMapper(json),
            new HandlerFailures(translators, json, json),
            json,
            TestReplays.replay(json))
        .registerWith(new MethodRegistry());
  }

  @Nested
  class Lookup {

    @Test
    void finds_a_registered_prompt_by_name() throws Exception {
      var first = prompt("first");
      registry.register(first);

      assertThat(registry.find("first")).containsSame(first);
    }

    @Test
    void finds_nothing_for_an_unknown_name() {
      assertThat(registry.find("nope")).isEmpty();
    }
  }

  @Nested
  class Registration {

    @Test
    void lists_prompts_in_registration_order() throws Exception {
      registry.register(prompt("second"));
      registry.register(prompt("first"));

      assertThat(registry.all())
          .extracting(p -> p.signature().name())
          .containsExactly("second", "first");
    }

    @Test
    void a_duplicate_name_is_rejected_naming_both_methods() throws Exception {
      registry.register(prompt("first"));
      var again = prompt("alsoFirst");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate prompt name 'first'")
          .hasMessageContaining("Prompt method " + Prompts.class.getName() + ".first")
          .hasMessageContaining("Prompt method " + Prompts.class.getName() + ".alsoFirst")
          .hasMessageContaining("both declare it");
    }

    @Test
    void a_prompt_registered_after_the_handlers_are_registered_is_rejected() throws Exception {
      registry.register(prompt("first"));
      registerHandlers();
      var late = prompt("second");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("second");
      assertThat(registry.find("second")).isEmpty();
    }

    @Test
    void an_empty_registry_is_frozen_too() throws Exception {
      registerHandlers();
      var late = prompt("first");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("already published");
    }
  }
}
