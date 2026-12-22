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

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.engine.apps.AppLink;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.model.Icon;
import org.jwcarman.clew.model.tool.ToolAnnotations;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSignatureTest {

  static class Tools {
    @ClewTool(description = "Get weather")
    public String getWeather(@Schema(description = "The city") String city) {
      return city;
    }

    @ClewApp
    @ClewTool(description = "Linked")
    public String weather() {
      return "";
    }

    @ClewTool
    public String undescribed() {
      return "";
    }

    @ClewTool(description = "${blank:}")
    public String blankAfterResolution() {
      return "";
    }

    @ClewTool(description = "Finds trails")
    public String findTrails(@Schema(description = "A region") String region, int maxMiles) {
      return region + maxMiles;
    }

    @ClewTool(description = "Plans a hike")
    public String planHike(
        @Schema(description = "A trail id") String trailId, ClewToolContext ctx) {
      return trailId;
    }

    @ClewTool(name = "explicit", title = "Explicit Title", description = "Does things")
    public String named() {
      return "";
    }

    @ClewTool(
        readOnly = Hint.TRUE,
        destructive = Hint.FALSE,
        openWorld = Hint.TRUE,
        description = "Hinted")
    public void hinted() {
      // returns nothing
    }

    @ClewTool(idempotent = Hint.FALSE, description = "Idempotent off")
    public void idempotentOff() {
      // returns nothing
    }

    @ClewTool(description = "Iconic")
    @ClewIcon(src = "https://example.com/i.png")
    public void iconic() {
      // returns nothing
    }

    @ClewTool(description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewTool(description = "Package private")
    String packagePrivate() {
      return "";
    }

    @ClewTool(name = "bad\nname", description = "Control character name")
    public String controlCharacterName() {
      return "";
    }

    @ClewTool(name = "caf\u00e9", description = "Non ascii name")
    public String nonAsciiName() {
      return "";
    }

    @ClewTool(name = "spaced name", description = "Spaced name")
    public String spacedName() {
      return "";
    }

    @ClewTool(name = " leading", description = "Leading space name")
    public String leadingSpaceName() {
      return "";
    }

    @ClewTool(name = "trailing ", description = "Trailing space name")
    public String trailingSpaceName() {
      return "";
    }

    @ClewTool(description = "Routed")
    public String routed(
        @Schema(description = "The region") @ClewParam(header = "Region-2") String region,
        @Schema(description = "The query") String query) {
      return region + query;
    }

    @ClewTool(description = "Spaced header")
    public String spacedHeader(
        @Schema(description = "The region") @ClewParam(header = "My Region") String region) {
      return region;
    }

    @ClewTool(description = "Colon header")
    public String colonHeader(
        @Schema(description = "The region") @ClewParam(header = "Region:") String region) {
      return region;
    }

    @ClewTool(description = "Non ascii header")
    public String nonAsciiHeader(
        @Schema(description = "The region") @ClewParam(header = "Région") String region) {
      return region;
    }

    @ClewTool(description = "Underscore header")
    public String underscoreHeader(
        @Schema(description = "The region") @ClewParam(header = "My_Region") String region) {
      return region;
    }

    @ClewTool(description = "Duplicate headers")
    public String duplicateHeaders(
        @Schema(description = "The from") @ClewParam(header = "Region") String from,
        @Schema(description = "The to") @ClewParam(header = "REGION") String to) {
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
  class Apps {
    @Test
    void a_bare_clew_app_links_the_tool_name() {
      assertThat(signature("weather").app())
          .isEqualTo(new AppLink("ui://weather", Set.of(AppVisibility.MODEL, AppVisibility.APP)));
    }

    @Test
    void an_unlinked_tool_has_no_app() {
      assertThat(signature("getWeather").app()).isNull();
    }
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
    void the_default_name_is_snake_case() {
      assertThat(signature("getWeather").name()).isEqualTo("get_weather");
    }

    @Test
    void name_title_and_description_come_from_clew_tool() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
    }

    @Test
    void an_empty_title_is_null() {
      assertThat(signature("getWeather").title()).isNull();
    }
  }

  @Nested
  class Descriptions_are_required {

    @Test
    void a_tool_without_a_description_fails_startup_naming_the_fix() {
      var m = declared("undescribed");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("add description = \"…\" to @ClewTool on Tools.undescribed");
    }

    @Test
    void a_description_blank_after_resolution_fails_startup_naming_the_fix() {
      var m = declared("blankAfterResolution");
      AnnotationText resolver = raw -> raw.replace("${blank:}", " ");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class, resolver))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("add description = \"…\" to @ClewTool on Tools.blankAfterResolution");
    }

    @Test
    void a_tool_parameter_without_a_description_fails_startup_naming_the_fix() {
      var m = declared("findTrails");

      assertThatThrownBy(() -> ToolSignature.of(m, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("add @Schema(description = \"…\") to parameter maxMiles of Tools.findTrails");
    }

    @Test
    void an_injected_context_parameter_needs_no_description() {
      var sig = signature("planHike");

      assertThat(sig.description()).isEqualTo("Plans a hike");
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
