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
package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.TextResourceContents;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceTemplateSignatureTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  record Person(String name) {}

  static class Templates {
    @ClewResourceTemplate(uriTemplate = "files://{bucket}/{+path}", description = "File contents")
    public String fileContents(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The path") String path) {
      return bucket + path;
    }

    @ClewResourceTemplate(
        uriTemplate = "users://{id}",
        name = "user",
        title = "User",
        description = "One user",
        mimeType = "application/json")
    public String named(@Schema(description = "The user id") @ClewParam(name = "id") UUID userId) {
      return userId.toString();
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}", description = "Long id")
    public String longId(@Schema(description = "The id") long id, ClewResourceContext ctx) {
      return id + " " + ctx;
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}/{version}", description = "Missing variable")
    public String missingVariable(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}", description = "Extra parameter")
    public String extraParameter(
        @Schema(description = "The id") String id,
        @Schema(description = "The version") String version) {
      return id + version;
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}", description = "Optional id")
    public String optionalId(@Schema(description = "The id") Optional<Integer> id) {
      return String.valueOf(id);
    }

    @ClewResourceTemplate(uriTemplate = "people://{person}", description = "Person")
    public String person(@Schema(description = "The person") Person person) {
      return person.name();
    }

    @ClewResourceTemplate(uriTemplate = "regions://{region}", description = "Headed")
    public String headed(
        @Schema(description = "The region") @ClewParam(header = "Region") String region) {
      return region;
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}", description = "Number")
    public Integer number(@Schema(description = "The id") String id) {
      return id.length();
    }

    @ClewResourceTemplate(uriTemplate = "items://{id}", description = "Result")
    public ReadResourceResult result(@Schema(description = "The id") String id) {
      return ReadResourceResult.of(TextResourceContents.of("items://" + id, id));
    }

    @ClewResourceTemplate(uriTemplate = "items://{?id}", description = "Operator")
    public String operator(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "items/{id}", description = "Relative")
    public String relative(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "items://café/{id}", description = "Non ascii")
    public String nonAscii(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "items://fixed", description = "No variables")
    public String noVariables() {
      return "";
    }

    @ClewResourceTemplate(uriTemplate = "ui://{path}", description = "A view template")
    public String viewTemplate(@Schema(description = "The path") String path) {
      return path;
    }

    @ClewResourceTemplate(uriTemplate = "UI://x/{id}", description = "A shouting view template")
    public String shoutingViewTemplate(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResource(uri = "items://static", description = "Not a template")
    public String notATemplate() {
      return "";
    }
  }

  private static Method declared(String name) {
    return Arrays.stream(Templates.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ResourceTemplateSignature signature(String name) {
    return ResourceTemplateSignature.of(declared(name), Templates.class, STRINGS);
  }

  private static String subject(String method) {
    return "Resource template method " + Templates.class.getName() + "." + method;
  }

  @Nested
  class Describing {

    @Test
    void the_default_name_is_snake_case_and_empty_attributes_are_null() {
      var sig = signature("fileContents");

      assertThat(sig.uriTemplate()).isEqualTo("files://{bucket}/{+path}");
      assertThat(sig.name()).isEqualTo("file_contents");
      assertThat(sig.title()).isNull();
      assertThat(sig.mimeType()).isNull();
      assertThat(sig.variables()).containsExactly("bucket", "path");
    }

    @Test
    void attributes_come_from_the_annotation() {
      var sig = signature("named");

      assertThat(sig.name()).isEqualTo("user");
      assertThat(sig.title()).isEqualTo("User");
      assertThat(sig.description()).isEqualTo("One user");
      assertThat(sig.mimeType()).isEqualTo("application/json");
    }

    @Test
    void a_method_without_the_annotation_is_rejected() {
      var m = declared("notATemplate");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("@ClewResourceTemplate");
    }
  }

  @Nested
  class Parameters {

    @Test
    void parameters_must_equal_variables() {
      assertThat(signature("fileContents").handler().parameters())
          .extracting(p -> p.name())
          .containsExactly("bucket", "path");
      assertThat(signature("named").handler().parameters())
          .extracting(p -> p.name())
          .containsExactly("id");
    }

    @Test
    void missing_variable_parameter_fails() {
      var m = declared("missingVariable");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("missingVariable"))
          .hasMessageContaining("'version'");
    }

    @Test
    void extra_parameter_fails() {
      var m = declared("extraParameter");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("extraParameter"))
          .hasMessageContaining("'version'")
          .hasMessageContaining("not a variable");
    }

    @Test
    void long_variable_parameter_is_allowed() {
      assertThat(signature("longId").handler().parameters()).hasSize(2);
    }

    @Test
    void optional_variable_parameter_is_allowed() {
      assertThat(signature("optionalId").uriTemplate()).isEqualTo("items://{id}");
    }

    @Test
    void a_header_parameter_fails_startup() {
      var m = declared("headed");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("headed"))
          .hasMessageContaining("'region'")
          .hasMessageContaining("@ClewParam(header");
    }

    @Test
    void unconvertible_parameter_fails_startup() {
      var m = declared("person");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("person"))
          .hasMessageContaining("'person'")
          .hasMessageContaining(Person.class.getName());
    }
  }

  @Nested
  class Templates_and_results {

    @Test
    void unsupported_return_type_fails_startup() {
      var m = declared("number");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("number"))
          .hasMessageContaining("ReadResourceResult");
    }

    @Test
    void a_whole_result_is_allowed() {
      assertThat(signature("result").handler().resultType().erasure())
          .isEqualTo(ReadResourceResult.class);
    }

    @Test
    void unsupported_expression_fails_startup_naming_the_method() {
      var m = declared("operator");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("operator"))
          .hasMessageContaining("items://{?id}")
          .hasMessageContaining("operator")
          .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative", "nonAscii"})
    void a_template_without_a_scheme_or_outside_printable_ascii_fails_startup(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method));
    }

    @Test
    void a_template_without_variables_fails_startup_pointing_at_clew_resource() {
      var m = declared("noVariables");

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("noVariables"))
          .hasMessageContaining("items://fixed")
          .hasMessageContaining("@ClewResource");
    }

    @Test
    void every_variable_appears_in_the_signature() {
      assertThat(List.of(signature("fileContents").skeleton())).containsExactly("files://{}/{+}");
    }
  }

  @Nested
  class Views {

    @ParameterizedTest
    @ValueSource(strings = {"viewTemplate", "shoutingViewTemplate"})
    void a_ui_template_fails(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ResourceTemplateSignature.of(m, Templates.class, STRINGS))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method))
          .hasMessageContaining(
              "a view cannot be a resource template; declare a @ClewResource per view");
    }
  }
}
