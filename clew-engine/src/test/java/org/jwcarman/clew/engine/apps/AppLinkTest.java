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

package org.jwcarman.clew.engine.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.tool.ClewTool;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppLinkTest {

  static class Plain {
    @ClewTool(description = "d")
    public String weather() {
      return "";
    }

    @ClewApp
    @ClewTool(description = "d")
    public String bare() {
      return "";
    }

    @ClewApp("ui://forecast/week")
    @ClewTool(description = "d")
    public String named() {
      return "";
    }

    @ClewApp(visibility = AppVisibility.APP)
    @ClewTool(description = "d")
    public String appOnly() {
      return "";
    }

    @ClewApp(visibility = {})
    @ClewTool(description = "d")
    public String emptyVisibility() {
      return "";
    }

    @ClewApp
    @ClewTool(name = "Get Weather", description = "d")
    public String badName() {
      return "";
    }

    @ClewApp("ui://a/../b")
    @ClewTool(description = "d")
    public String traversal() {
      return "";
    }

    @ClewApp
    @ClewTool(description = "d")
    public void silent() {
      // returns nothing
    }

    @ClewApp(visibility = AppVisibility.MODEL)
    @ClewTool(description = "d")
    public Void silentBoxed() {
      return null;
    }

    @ClewApp(visibility = AppVisibility.APP)
    @ClewTool(description = "d")
    public void appOnlySilent() {
      // returns nothing
    }
  }

  @ClewApp("ui://shared")
  static class SharedSilent {
    @ClewTool(description = "d")
    public void one() {
      // returns nothing
    }
  }

  @ClewApp("ui://shared")
  static class Shared {
    @ClewTool(description = "d")
    public String one() {
      return "";
    }

    @ClewApp("ui://own")
    @ClewTool(description = "d")
    public String two() {
      return "";
    }
  }

  @ClewApp
  static class BareOnClass {
    @ClewTool(description = "d")
    public String one() {
      return "";
    }
  }

  private static Optional<AppLink> link(Class<?> type, String method, String toolName) {
    return AppLink.of(find(type, method), type, toolName, "Tool method " + type.getName());
  }

  private static Method find(Class<?> type, String name) {
    try {
      return type.getMethod(name);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  @Nested
  class Method_level {

    @Test
    void bare_annotation_links_ui_and_the_tool_name() {
      AppLink link = link(Plain.class, "bare", "weather").orElseThrow();
      assertThat(link.uri()).isEqualTo("ui://weather");
      assertThat(link.visibility()).isEqualTo(Set.of(AppVisibility.MODEL, AppVisibility.APP));
      assertThat(link.defaultVisibility()).isTrue();
      assertThat(link.appOnly()).isFalse();
    }

    @Test
    void a_value_is_kept() {
      assertThat(link(Plain.class, "named", "named").orElseThrow().uri())
          .isEqualTo("ui://forecast/week");
    }

    @Test
    void app_visibility_is_app_only_and_not_default() {
      AppLink link = link(Plain.class, "appOnly", "weather").orElseThrow();
      assertThat(link.appOnly()).isTrue();
      assertThat(link.defaultVisibility()).isFalse();
    }

    @Test
    void an_app_only_tool_may_return_void() {
      assertThat(link(Plain.class, "appOnlySilent", "silent").orElseThrow().appOnly()).isTrue();
    }

    @Test
    void no_annotation_is_no_link() {
      assertThat(link(Plain.class, "weather", "weather")).isEmpty();
    }
  }

  @Nested
  class Class_level {

    @Test
    void class_level_value_applies_to_every_method() {
      assertThat(link(Shared.class, "one", "one").orElseThrow().uri()).isEqualTo("ui://shared");
    }

    @Test
    void method_level_wins_over_class_level() {
      assertThat(link(Shared.class, "two", "two").orElseThrow().uri()).isEqualTo("ui://own");
    }
  }

  @Nested
  class Invalid {

    @Test
    void empty_visibility_fails() {
      assertThatThrownBy(() -> link(Plain.class, "emptyVisibility", "weather"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool method ")
          .hasMessageContaining("visibility is empty");
    }

    @Test
    void class_level_without_a_value_fails() {
      assertThatThrownBy(() -> link(BareOnClass.class, "one", "one"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("a class-level @ClewApp needs a value");
    }

    @Test
    void bare_annotation_on_an_invalid_tool_name_asks_for_a_value() {
      assertThatThrownBy(() -> link(Plain.class, "badName", "Get Weather"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("give @ClewApp a value")
          .hasMessageContaining("'Get Weather'");
    }

    @Test
    void a_model_visible_tool_returning_void_fails() {
      assertThatThrownBy(() -> link(Plain.class, "silent", "silent"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool method ")
          .hasMessageContaining("returns void")
          .hasMessageContaining("content")
          .hasMessageContaining("visibility = AppVisibility.APP");
    }

    @Test
    void a_model_visible_tool_returning_boxed_void_fails() {
      assertThatThrownBy(() -> link(Plain.class, "silentBoxed", "silent_boxed"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("returns void");
    }

    @Test
    void a_class_level_link_on_a_void_tool_fails() {
      assertThatThrownBy(() -> link(SharedSilent.class, "one", "one"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("returns void");
    }

    @Test
    void a_value_with_dot_dot_segments_fails() {
      assertThatThrownBy(() -> link(Plain.class, "traversal", "traversal"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("is not valid");
    }
  }
}
