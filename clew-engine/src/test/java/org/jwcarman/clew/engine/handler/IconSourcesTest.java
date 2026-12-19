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
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.model.Icon;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class IconSourcesTest {

  static class Annotated {
    @ClewIcon(
        src = "https://example.com/a.png",
        mimeType = "image/png",
        sizes = "any",
        theme = "light")
    @ClewIcon(src = "data:image/png;base64,AAAA")
    public void both() {
      // only its annotations are read
    }

    public void none() {
      // only its annotations are read
    }
  }

  private static ClewIcon[] icons(String method) throws NoSuchMethodException {
    Method m = Annotated.class.getMethod(method);
    return m.getAnnotationsByType(ClewIcon.class);
  }

  @Test
  void stated_attributes_are_kept_and_empty_ones_dropped() throws Exception {
    List<Icon> icons = IconSources.of("Tool method x.y", icons("both"));

    assertThat(icons)
        .containsExactly(
            new Icon("https://example.com/a.png", "image/png", List.of("any"), "light"),
            new Icon("data:image/png;base64,AAAA", null, null, null));
  }

  @Test
  void no_annotation_gives_no_icons() throws Exception {
    assertThat(IconSources.of("Tool method x.y", icons("none"))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://a.test/x.png",
        "file:///etc/passwd",
        "javascript:alert(1)",
        "//a.test/x",
        ""
      })
  void a_src_that_is_not_https_or_data_is_rejected(String src) {
    assertThatThrownBy(() -> IconSources.icon("Tool method x.y", src, "", List.of(), ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Tool method x.y")
        .hasMessageContaining("https: or data:");
  }

  @Test
  void a_src_that_is_not_a_uri_is_rejected() {
    assertThatThrownBy(() -> IconSources.icon("Tool method x.y", "not a uri", "", List.of(), ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not a valid URI");
  }

  @Test
  void a_hostile_src_is_cleaned_and_cut_in_the_message() {
    String src = "ftp://a.test/\n" + "x".repeat(200);

    assertThatThrownBy(() -> IconSources.icon("Tool method x.y", src, null, null, null))
        .hasMessageNotContaining("\n" + "x")
        .hasMessageContaining("...");
  }

  @Test
  void a_theme_other_than_light_or_dark_is_rejected() {
    assertThatThrownBy(() ->
            IconSources.icon("Tool method x.y", "https://a.test/i.png", "", List.of(), "sepia"))
        .hasMessageContaining("sepia");
  }

  @Test
  void the_scheme_is_matched_ignoring_case() {
    assertThat(IconSources.icon("s", "HTTPS://a.test/i.png", null, null, null).src())
        .isEqualTo("HTTPS://a.test/i.png");
  }
}
