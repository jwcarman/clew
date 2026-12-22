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

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;

/** Every parameter of a prompt or resource template but the context needs a description. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DescriptionsEdgesTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  public static class Handlers {
    @ClewPrompt(description = "Undescribed")
    public String undescribedPrompt(String topic) {
      return topic;
    }

    @ClewPrompt(description = "Blank")
    public String blankPrompt(@Schema(description = " ") String topic) {
      return topic;
    }

    @ClewPrompt(description = "Context")
    public String contextPrompt(
        ClewPromptContext ctx, @Schema(description = "The topic") String topic) {
      return topic;
    }

    @ClewResourceTemplate(uriTemplate = "x://{id}", description = "Undescribed")
    public String undescribedTemplate(String id) {
      return id;
    }
  }

  private static Method method(String name) {
    return Arrays.stream(Handlers.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  @Nested
  class Prompts {

    @Test
    void a_parameter_without_a_description_is_refused() {
      Method undescribed = method("undescribedPrompt");

      assertThatThrownBy(() -> PromptSignature.of(undescribed, Handlers.class, STRINGS))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("add @Schema(description");
    }

    @Test
    void a_blank_description_is_refused() {
      Method blank = method("blankPrompt");

      assertThatThrownBy(() -> PromptSignature.of(blank, Handlers.class, STRINGS))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Handlers.blankPrompt");
    }

    @Test
    void the_context_needs_no_description() {
      assertThat(PromptSignature.of(method("contextPrompt"), Handlers.class, STRINGS).arguments())
          .hasSize(1);
    }
  }

  @Nested
  class Resource_templates {

    @Test
    void a_parameter_without_a_description_is_refused() {
      Method undescribed = method("undescribedTemplate");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(undescribed, Handlers.class, STRINGS))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Handlers.undescribedTemplate");
    }
  }
}
