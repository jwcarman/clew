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

package org.jwcarman.clew.autoconfigure.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URL;
import java.net.URLClassLoader;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewPromptTemplate;
import org.jwcarman.clew.api.ClewPromptTemplates;
import org.jwcarman.clew.engine.internal.NativeImage;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PlaceholderPromptTemplatesTest {

  private static final String NAME = "name";

  private static final String FORGED_MARKER = "\uE0000\uE000";
  private static final String MARKER_THEN_PLACEHOLDER = "\uE000\uE001${x}";

  private final ClewPromptTemplates templates =
      new PlaceholderPromptTemplates(PlaceholderPromptTemplatesTest.class.getClassLoader());

  private String render(String text, Map<String, ?> values) {
    return templates.compile(text).render(values);
  }

  @Nested
  class Rendering {

    private static final int THREADS = 8;
    private static final int RENDERS = 1_000;

    @Test
    void a_placeholder_takes_its_value() {
      assertThat(render("Hello, ${name}!", Map.of(NAME, "Ada"))).isEqualTo("Hello, Ada!");
    }

    @Test
    void a_default_applies_when_the_value_is_absent_or_null() {
      ClewPromptTemplate template = templates.compile("${name:friend}");

      assertThat(template.render(Map.of())).isEqualTo("friend");
      assertThat(template.render(Collections.singletonMap(NAME, null))).isEqualTo("friend");
    }

    @Test
    void a_default_may_be_a_placeholder() {
      assertThat(render("${a:${b}}", Map.of("b", "x"))).isEqualTo("x");
    }

    @Test
    void a_present_value_wins_over_its_default() {
      assertThat(render("${a:${b}}", Map.of("a", "y", "b", "x"))).isEqualTo("y");
    }

    @Test
    void an_escaped_placeholder_is_literal() {
      assertThat(render("\\${name}", Map.of(NAME, "Ada"))).isEqualTo("${name}");
    }

    @Test
    void an_unclosed_placeholder_is_literal() {
      assertThat(render("cost ${5", Map.of())).isEqualTo("cost ${5");
    }

    @Test
    void a_key_built_from_a_value_is_missing() {
      ClewPromptTemplate template = templates.compile("${${key}}");
      Map<String, Object> values = Map.of("key", "target", "target", "Ada");

      assertThatThrownBy(() -> template.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value named by another value is missing")
          .message()
          .doesNotContain("target")
          .doesNotContain("Ada");
    }

    @Test
    void a_key_mixing_template_text_and_a_value_is_missing() {
      ClewPromptTemplate template = templates.compile("${pre${v}}");
      Map<String, Object> values = Map.of("v", "fix", "prefix", "Ada");

      assertThatThrownBy(() -> template.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value named by another value is missing")
          .message()
          .doesNotContain("fix")
          .doesNotContain("Ada");
    }

    @Test
    void a_key_built_from_a_value_takes_its_default() {
      assertThat(render("${${key}:none}", Map.of("key", NAME, NAME, "Ada"))).isEqualTo("none");
    }

    @Test
    void a_missing_value_without_default_fails() {
      ClewPromptTemplate template = templates.compile("Hello, ${name}!");
      Map<String, Object> values = Map.of();

      assertThatThrownBy(() -> template.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value 'name' is missing");
    }

    @Test
    void a_key_built_from_a_value_is_never_echoed() {
      ClewPromptTemplate template = templates.compile("${${key}}");
      String clientText = "secret.from.the.client";
      Map<String, Object> values = Map.of("key", clientText);

      assertThatThrownBy(() -> template.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value named by another value is missing")
          .message()
          .doesNotContain(clientText);
    }

    @Test
    void a_missing_default_placeholder_names_its_own_key() {
      ClewPromptTemplate template = templates.compile("${a:${b}}");
      Map<String, Object> values = Map.of();

      assertThatThrownBy(() -> template.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value 'b' is missing");
    }

    @Test
    void rendering_null_values_fails() {
      ClewPromptTemplate template = templates.compile("${name}");

      assertThatThrownBy(() -> template.render(null))
          .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void compiling_null_text_fails() {
      assertThatThrownBy(() -> templates.compile(null))
          .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void values_render_with_string_value_of() {
      assertThat(render("${n}", Map.of("n", 42))).isEqualTo("42");
      assertThat(render("${d}", Map.of("d", DayOfWeek.MONDAY))).isEqualTo("MONDAY");
    }

    @Test
    void a_template_may_be_rendered_many_times() {
      ClewPromptTemplate template = templates.compile("Hi ${name}");

      assertThat(template.render(Map.of(NAME, "a"))).isEqualTo("Hi a");
      assertThat(template.render(Map.of(NAME, "b"))).isEqualTo("Hi b");
    }

    @Test
    void render_is_thread_safe() throws Exception {
      ClewPromptTemplate template = templates.compile("Hello, ${name}, from ${place:${home}}!");
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Integer>> results = new ArrayList<>();
      try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
        for (int t = 0; t < THREADS; t++) {
          int thread = t;
          results.add(
              pool.submit(() -> {
                start.await();
                int correct = 0;
                for (int i = 0; i < RENDERS; i++) {
                  String name = "n" + thread + "-" + i;
                  String home = "${h" + i + "}";
                  String rendered = template.render(Map.of(NAME, name, "home", home));
                  if (rendered.equals("Hello, " + name + ", from " + home + "!")) {
                    correct++;
                  }
                }
                return correct;
              }));
        }
        start.countDown();
        for (Future<Integer> result : results) {
          assertThat(result.get()).isEqualTo(RENDERS);
        }
      }
    }
  }

  @Nested
  class Safety {

    @Test
    void argument_values_are_never_expanded() {
      String rendered = render("Hello, ${name}!", Map.of(NAME, "${other}", "other", "boom"));

      assertThat(rendered).isEqualTo("Hello, ${other}!").doesNotContain("boom");
    }

    @Test
    void argument_values_keep_their_backslashes() {
      String value = "a\\${b}\\c";

      assertThat(render("${name}", Map.of(NAME, value, "b", "boom"))).isEqualTo(value);
    }

    @Test
    void templates_never_read_the_environment() {
      ClewPromptTemplate home = templates.compile("${user.home}");
      ClewPromptTemplate javaHome = templates.compile("${JAVA_HOME}");
      Map<String, Object> values = Map.of();

      assertThatThrownBy(() -> home.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value 'user.home' is missing");
      assertThatThrownBy(() -> javaHome.render(values))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template value 'JAVA_HOME' is missing");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "${",
          "}",
          "\\",
          "\\${x}",
          "\\\\${x}",
          "${x:${y}}",
          "${${x}}",
          "${x",
          "$}{",
          "a:b",
          "\uE000",
          FORGED_MARKER,
          MARKER_THEN_PLACEHOLDER
        })
    void argument_values_are_inserted_exactly(String value) {
      Map<String, Object> values = Map.of(NAME, value, "x", "boom", "y", "boom");

      assertThat(render("<${name}>", values)).isEqualTo("<" + value + ">");
    }

    @Test
    void the_forged_marker_inputs_hold_private_use_characters() {
      assertThat(FORGED_MARKER.chars())
          .anyMatch(c -> Character.getType(c) == Character.PRIVATE_USE);
      assertThat(MARKER_THEN_PLACEHOLDER.chars())
          .anyMatch(c -> Character.getType(c) == Character.PRIVATE_USE);
      assertThat(Character.getType('\uE000')).isEqualTo(Character.PRIVATE_USE);
    }

    @Test
    void a_value_may_hold_the_template_markers_of_another_value() {
      Map<String, Object> values = Map.of("a", "\uE0001\uE000", "b", "B");

      assertThat(render("${a}${b}", values)).isEqualTo("\uE0001\uE000B");
    }

    @Test
    void a_template_may_hold_private_use_characters() {
      Map<String, Object> values = Map.of(NAME, "Ada");

      assertThat(render("\uE000${name}\uE001", values)).isEqualTo("\uE000Ada\uE001");
    }

    @Test
    void a_template_holding_every_private_use_character_is_refused() {
      StringBuilder text = new StringBuilder();
      for (char c = '\uE000'; c <= '\uF8FF'; c++) {
        text.append(c);
      }
      String all = text.toString();

      assertThatThrownBy(() -> templates.compile(all))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("private-use");
    }
  }

  @Nested
  class Loading {

    private static final String GREETING =
        """
        Grüß dich, Ada!
        Café crème, naïve façade: ¿qué tal?
        日本語でどうぞ ✓
        """;

    @Test
    void a_resource_template_is_read_as_utf8() {
      ClewPromptTemplate template = templates.load("prompts/greeting.txt");

      assertThat(template.render(Map.of(NAME, "Ada"))).isEqualTo(GREETING);
    }

    @Test
    void a_leading_slash_is_optional() {
      ClewPromptTemplate template = templates.load("/prompts/greeting.txt");

      assertThat(template.render(Map.of(NAME, "Ada"))).isEqualTo(GREETING);
    }

    @Test
    void a_resource_that_is_not_utf8_fails_naming_the_path() {
      assertThatThrownBy(() -> templates.load("prompts/malformed.txt"))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template 'prompts/malformed.txt' is not valid UTF-8");
    }

    @Test
    void templates_load_through_the_given_class_loader() throws Exception {
      try (URLClassLoader isolated = new URLClassLoader(new URL[0], null)) {
        ClewPromptTemplates blind = new PlaceholderPromptTemplates(isolated);

        assertThatThrownBy(() -> blind.load("prompts/greeting.txt"))
            .isExactlyInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("prompts/greeting.txt");
      }
    }

    @Test
    void a_missing_resource_fails_naming_the_path() {
      assertThatThrownBy(() -> templates.load("prompts/nope.txt"))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("Prompt template 'prompts/nope.txt' cannot be read from the classpath");
    }

    @Test
    void in_a_native_image_a_missing_resource_says_how_to_register_it() {
      System.setProperty(NativeImage.IMAGE_CODE, "runtime");
      try {
        assertThatThrownBy(() -> templates.load("templates/nope.txt"))
            .isExactlyInstanceOf(IllegalArgumentException.class)
            .hasMessageStartingWith(
                "Prompt template 'templates/nope.txt' cannot be read from the classpath; a native"
                    + " image holds only the resources registered at build time")
            .hasMessageContaining("prompts/**")
            .hasMessageContaining("RuntimeHintsRegistrar");
      } finally {
        System.clearProperty(NativeImage.IMAGE_CODE);
      }
    }
  }
}
