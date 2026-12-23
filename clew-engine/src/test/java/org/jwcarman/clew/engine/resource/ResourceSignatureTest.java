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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceSignatureTest {

  static class Resources {
    @ClewResource(uri = "test://readme", description = "Read me")
    public String readMe() {
      return "";
    }

    @ClewResource(
        uri = "test://named",
        name = "explicit",
        title = "Explicit Title",
        description = "Does things",
        mimeType = "text/markdown")
    public String named() {
      return "";
    }

    @ClewResource(uri = "relative/path", description = "Relative")
    public String relative() {
      return "";
    }

    @ClewResource(uri = "", description = "Empty")
    public String empty() {
      return "";
    }

    @ClewResource(uri = "test://has space", description = "Malformed")
    public String malformed() {
      return "";
    }

    @ClewResource(uri = "test://café", description = "Non ascii")
    public String nonAscii() {
      return "";
    }

    @ClewResource(uri = "test://parameter", description = "Parameter")
    public String parameter(String id) {
      return id;
    }

    @ClewResource(uri = "test://context", description = "With context")
    public String withContext(ClewResourceContext arg0) {
      return "";
    }

    @ClewResource(uri = "test://bytes", description = "Bytes")
    public byte[] bytes() {
      return new byte[0];
    }

    @ClewResource(uri = "test://contents", description = "Contents")
    public ResourceContents contents() {
      return null;
    }

    @ClewResource(uri = "test://text-contents", description = "Text contents")
    public TextResourceContents textContents() {
      return null;
    }

    @ClewResource(uri = "test://blob-contents", description = "Blob contents")
    public BlobResourceContents blobContents() {
      return null;
    }

    @ClewResource(uri = "test://list", description = "List")
    public List<ResourceContents> list() {
      return List.of();
    }

    @ClewResource(uri = "test://text-list", description = "Text list")
    public ArrayList<TextResourceContents> textList() {
      return new ArrayList<>();
    }

    @ClewResource(uri = "test://wildcard-list", description = "Wildcard list")
    public List<? extends ResourceContents> wildcardList() {
      return List.of();
    }

    @ClewResource(uri = "test://result", description = "Result")
    public ReadResourceResult result() {
      return null;
    }

    @ClewResource(uri = "test://number", description = "Number")
    public Integer number() {
      return 1;
    }

    @ClewResource(uri = "test://nothing", description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewResource(uri = "test://strings", description = "Strings")
    public List<String> strings() {
      return List.of();
    }

    @ClewResource(uri = "ui://weather", description = "A view")
    public String view() {
      return "";
    }

    @ClewResource(uri = "ui://weather", mimeType = "text/html", description = "Wrong type")
    public String wrongTypeView() {
      return "";
    }

    @ClewResource(uri = "ui://weather", mimeType = "text/html;profile=mcp-app", description = "V")
    public String appTypeView() {
      return "";
    }

    @ClewResource(uri = "ui://Weather", description = "Uppercase")
    public String uppercaseView() {
      return "";
    }

    @ClewResource(uri = "UI://weather", description = "Shouting scheme")
    public String shoutingView() {
      return "";
    }

    @ClewResource(uri = "test://content-block", description = "Content block")
    public TextContent contentBlock() {
      return TextContent.of("");
    }

    @ClewResource(uri = "test://wildcard-objects", description = "Wildcard objects")
    public List<? extends Object> wildcardObjects() {
      return List.of();
    }
  }

  private static Method declared(String name) {
    return Arrays.stream(Resources.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ResourceSignature signature(String name) {
    return ResourceSignature.of(declared(name), Resources.class);
  }

  private static String subject(String method) {
    return "Resource method " + Resources.class.getName() + "." + method;
  }

  @Nested
  class Naming {

    @Test
    void the_default_name_is_snake_case() {
      assertThat(signature("readMe").name()).isEqualTo("read_me");
    }

    @Test
    void uri_name_title_description_and_mime_type_come_from_clew_resource() {
      var sig = signature("named");

      assertThat(sig.uri()).isEqualTo("test://named");
      assertThat(sig.name()).isEqualTo("explicit");
      assertThat(sig.title()).isEqualTo("Explicit Title");
      assertThat(sig.description()).isEqualTo("Does things");
      assertThat(sig.mimeType()).isEqualTo("text/markdown");
    }

    @Test
    void empty_title_and_mime_type_are_null() {
      var sig = signature("readMe");

      assertThat(sig.title()).isNull();
      assertThat(sig.mimeType()).isNull();
    }
  }

  @Nested
  class Uri {

    @ParameterizedTest
    @ValueSource(strings = {"relative", "empty"})
    void relative_uri_fails_startup(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method))
          .hasMessageContaining("absolute URI");
    }

    @Test
    void malformed_uri_fails_startup() {
      var m = declared("malformed");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("malformed"))
          .hasMessageContaining("'test://has space'")
          .hasMessageContaining("absolute URI");
    }

    @Test
    void header_unsafe_uri_fails_startup() {
      var m = declared("nonAscii");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("nonAscii"))
          .hasMessageContaining("URI")
          .hasMessageContaining("Mcp-Name")
          .hasMessageContaining("ASCII");
    }
  }

  @Nested
  class Parameters {

    @Test
    void parameter_fails_startup() {
      var m = declared("parameter");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("parameter"))
          .hasMessageContaining("'id'")
          .hasMessageContaining("ClewResourceContext");
    }

    @Test
    void context_parameter_is_allowed() {
      assertThat(signature("withContext").handler().parameters())
          .singleElement()
          .satisfies(parameter -> assertThat(parameter.isContext()).isTrue());
    }
  }

  @Nested
  class Return_types {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "readMe",
          "bytes",
          "contents",
          "textContents",
          "blobContents",
          "list",
          "textList",
          "wildcardList",
          "result"
        })
    void supported_return_types_are_accepted(String method) {
      assertThat(signature(method).handler().method()).isEqualTo(declared(method));
    }

    @ParameterizedTest
    @ValueSource(strings = {"number", "nothing", "strings", "contentBlock", "wildcardObjects"})
    void unsupported_return_type_fails_startup(String method) {
      var m = declared(method);

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject(method))
          .hasMessageContaining("ReadResourceResult");
    }
  }

  @Nested
  class A_method_without_the_annotation {

    @Test
    void is_not_a_resource() throws Exception {
      Method method = Object.class.getMethod("toString");

      assertThatThrownBy(() -> ResourceSignature.of(method, Object.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("toString")
          .hasMessageContaining("@ClewResource");
    }
  }

  @Nested
  class Views {

    @Test
    void a_view_defaults_to_the_app_mime_type() {
      assertThat(signature("view").mimeType()).isEqualTo("text/html;profile=mcp-app");
    }

    @Test
    void a_view_may_declare_the_app_mime_type() {
      assertThat(signature("appTypeView").mimeType()).isEqualTo("text/html;profile=mcp-app");
    }

    @Test
    void a_view_with_another_mime_type_fails() {
      var m = declared("wrongTypeView");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("wrongTypeView"))
          .hasMessageContaining("'text/html'")
          .hasMessageContaining("text/html;profile=mcp-app");
    }

    @Test
    void an_uppercase_view_path_fails() {
      var m = declared("uppercaseView");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(subject("uppercaseView"))
          .hasMessageContaining("ui://Weather");
    }

    @Test
    void a_scheme_in_another_case_fails() {
      var m = declared("shoutingView");

      assertThatThrownBy(() -> ResourceSignature.of(m, Resources.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("UI://weather");
    }
  }
}
