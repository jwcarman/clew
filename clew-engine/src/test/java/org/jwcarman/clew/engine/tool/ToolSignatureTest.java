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
package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.Hint;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.tool.ToolAnnotations;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSignatureTest {

  static class Tools {
    @ClewTool
    public String getWeather(String city) {
      return city;
    }

    @ClewTool(name = "explicit", title = "Explicit Title", description = "Does things")
    public String named() {
      return "";
    }

    @ClewTool(readOnly = Hint.TRUE, destructive = Hint.FALSE, openWorld = Hint.TRUE)
    public void hinted() {
      // returns nothing
    }

    @ClewTool(idempotent = Hint.FALSE)
    public void idempotentOff() {
      // returns nothing
    }

    @ClewTool
    @ClewIcon(src = "https://example.com/i.png")
    public void iconic() {
      // returns nothing
    }

    @ClewTool
    public void nothing() {
      // returns nothing
    }

    @ClewTool
    String packagePrivate() {
      return "";
    }

    @ClewTool(name = "bad\nname")
    public String controlCharacterName() {
      return "";
    }

    @ClewTool(name = "caf\u00e9")
    public String nonAsciiName() {
      return "";
    }

    @ClewTool(name = "spaced name")
    public String spacedName() {
      return "";
    }

    @ClewTool(name = " leading")
    public String leadingSpaceName() {
      return "";
    }

    @ClewTool(name = "trailing ")
    public String trailingSpaceName() {
      return "";
    }

    @ClewTool
    public String routed(@ClewParam(header = "Region-2") String region, String query) {
      return region + query;
    }

    @ClewTool
    public String spacedHeader(@ClewParam(header = "My Region") String region) {
      return region;
    }

    @ClewTool
    public String colonHeader(@ClewParam(header = "Region:") String region) {
      return region;
    }

    @ClewTool
    public String nonAsciiHeader(@ClewParam(header = "Région") String region) {
      return region;
    }

    @ClewTool
    public String underscoreHeader(@ClewParam(header = "My_Region") String region) {
      return region;
    }

    @ClewTool
    public String duplicateHeaders(
        @ClewParam(header = "Region") String from, @ClewParam(header = "REGION") String to) {
      return from + to;
    }
  }

  private static Method declared(String name) {
    return Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ToolSignature signature(String name) {
    return ToolSignature.of(declared(name), Tools.class);
  }

  @Nested
  class HintsAndIcons {

    @Test
    void stated_hints_become_annotations_and_the_rest_stay_unset() {
      assertThat(signature("hinted").annotations())
          .isEqualTo(new ToolAnnotations(null, true, false, null, true));
      assertThat(signature("idempotentOff").annotations())
          .isEqualTo(new ToolAnnotations(null, null, null, false, null));
    }

    @Test
    void no_stated_hint_gives_no_annotations() {
      assertThat(signature("nothing").annotations()).isNull();
    }

    @Test
    void icons_come_from_clew_icon() {
      assertThat(signature("iconic").icons())
          .containsExactly(new Icon("https://example.com/i.png", null, null, null));
      assertThat(signature("nothing").icons()).isEmpty();
    }
  }

  @Nested
  class Naming {

    @Test
    void default_name_is_kebab_case_of_method_name() {
      assertThat(signature("getWeather").name()).isEqualTo("get-weather");
    }

    @Test
    void name_title_and_description_come_from_clew_tool() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
    }

    @Test
    void empty_title_and_description_are_null() {
      var sig = signature("getWeather");

      assertThat(sig.title()).isNull();
      assertThat(sig.description()).isNull();
    }
  }

  @Nested
  class Handler_method {

    @Test
    void signature_keeps_method_and_bean_class() {
      var m = declared("getWeather");
      var sig = ToolSignature.of(m, Tools.class);

      assertThat(sig.method()).isEqualTo(m);
      assertThat(sig.beanClass()).isEqualTo(Tools.class);
    }

    @Test
    void parameters_come_from_the_handler_method() {
      var sig = signature("getWeather");
      HandlerMethod handler = sig.handler();

      assertThat(sig.parameters()).isEqualTo(handler.parameters());
      assertThat(sig.returnsVoid()).isFalse();
    }

    @Test
    void a_void_tool_returns_void() {
      assertThat(signature("nothing").returnsVoid()).isTrue();
    }

    @Test
    void a_rejected_method_is_named_as_a_tool_method() {
      var m = declared("packagePrivate");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool method " + Tools.class.getName() + ".packagePrivate")
          .hasMessageContaining("must be public");
    }
  }

  @Nested
  class Tool_names {

    @Test
    void a_name_with_a_control_character_is_rejected() {
      var m = declared("controlCharacterName");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("controlCharacterName")
          .hasMessageContaining("Mcp-Name");
    }

    @Test
    void a_non_ascii_name_is_rejected() {
      var m = declared("nonAsciiName");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("nonAsciiName")
          .hasMessageContaining("ASCII");
    }

    @ParameterizedTest
    @ValueSource(strings = {"leadingSpaceName", "trailingSpaceName"})
    void a_name_with_leading_or_trailing_whitespace_is_rejected(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(method)
          .hasMessageContaining("whitespace")
          .hasMessageContaining("Mcp-Name");
    }

    @Test
    void a_name_of_printable_ascii_is_accepted() {
      assertThat(signature("spacedName").name()).isEqualTo("spaced name");
    }
  }

  @Nested
  class Header_parameters {

    @Test
    void the_header_suffix_is_kept_on_the_parameter() {
      var sig = signature("routed");

      assertThat(sig.parameters().get(0).header()).isEqualTo("Region-2");
      assertThat(sig.parameters().get(1).header()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"spacedHeader", "colonHeader", "nonAsciiHeader", "underscoreHeader"})
    void a_header_outside_letters_digits_and_hyphens_is_rejected(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool method " + Tools.class.getName() + "." + method)
          .hasMessageContaining("'region'")
          .hasMessageContaining("letters, digits and '-'");
    }

    @Test
    void headers_that_differ_only_in_case_are_rejected_naming_both_parameters() {
      var m = declared("duplicateHeaders");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("duplicateHeaders")
          .hasMessageContaining("'from'")
          .hasMessageContaining("'to'")
          .hasMessageContaining("Mcp-Param-REGION");
    }
  }
}
