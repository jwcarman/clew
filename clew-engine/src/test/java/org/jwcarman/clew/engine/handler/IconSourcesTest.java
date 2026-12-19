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
        "",
        "https:foo",
        "https:///x",
        "https:/x",
        "data:foo",
        "data:text/plain,hi",
        "data:image/png;base64",
        "data:image/,x"
      })
  void a_src_that_is_not_a_https_with_host_or_an_image_data_uri_is_rejected(String src) {
    assertThatThrownBy(() -> IconSources.icon("Tool method x.y", src, "", List.of(), ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Tool method x.y")
        .hasMessageContaining(" src")
        .hasMessageNotContaining("'" + src + "'")
        .hasNoCause();
  }

  @Test
  void a_src_that_is_not_a_uri_is_rejected_without_echoing_it_or_a_cause() {
    assertThatThrownBy(
            () -> IconSources.icon("Tool method x.y", "not a secret-token", "", List.of(), ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not a valid URI")
        .hasMessageNotContaining("secret-token")
        .hasNoCause();
  }

  @Test
  void a_rejected_src_is_never_in_the_message() {
    assertThatThrownBy(
            () -> IconSources.icon("Tool method x.y", "ftp://a.test/\nsecret", null, null, null))
        .hasMessageNotContaining("secret")
        .hasMessageNotContaining("ftp");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://a.test/i.png",
        "HTTPS://a.test/i.png",
        "Data:image/png;base64,AAAA",
        "data:image/svg+xml,%3Csvg%2F%3E",
        "data:image/svg+xml;charset=utf-8;base64,AAAA"
      })
  void https_with_a_host_and_image_data_uris_are_accepted(String src) {
    assertThat(IconSources.icon("s", src, null, null, null).src()).isEqualTo(src);
  }

  @Test
  void a_data_uri_over_64_kib_is_rejected_and_one_at_the_limit_is_not() {
    String prefix = "data:image/png;base64,";
    String atLimit = prefix + "A".repeat(64 * 1024 - prefix.length());

    assertThat(IconSources.icon("s", atLimit, null, null, null).src()).isEqualTo(atLimit);
    assertThatThrownBy(() -> IconSources.icon("s", atLimit + "A", null, null, null))
        .hasMessageContaining("64 KiB");
  }

  @ParameterizedTest
  @ValueSource(strings = {"48x48", "any", "1x1", "512x256"})
  void well_formed_sizes_are_accepted(String size) {
    assertThat(IconSources.icon("s", "https://a.test/i", null, List.of(size), null).sizes())
        .containsExactly(size);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0x10", "10x0", "10", "axb", "48X48", "48x48x48", "-1x4", "ANY", ""})
  void malformed_sizes_are_rejected(String size) {
    assertThatThrownBy(() ->
            IconSources.icon("Tool method x.y", "https://a.test/i", null, List.of(size), null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Tool method x.y")
        .hasMessageContaining("<width>x<height>");
  }

  @Test
  void a_theme_is_cleaned_in_the_message() {
    assertThatThrownBy(() -> IconSources.icon("s", "https://a.test/i", null, null, "bad\ntheme"))
        .hasMessageNotContaining("\n");
  }

  @Test
  void a_theme_other_than_light_or_dark_is_rejected() {
    assertThatThrownBy(() ->
            IconSources.icon("Tool method x.y", "https://a.test/i.png", "", List.of(), "sepia"))
        .hasMessageContaining("sepia");
  }
}
