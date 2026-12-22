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
import java.util.Map;
import java.util.function.Predicate;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceRegistryTest {

  public static class Resources {
    @ClewResource(uri = "test://first", description = "First")
    public String first() {
      return "1";
    }

    @ClewResource(uri = "test://second", description = "Second")
    public String second() {
      return "2";
    }

    @ClewResource(uri = "test://first", name = "again", description = "Same uri")
    public String sameUri() {
      return "1 again";
    }

    @ClewResource(uri = "files://docs/readme", mimeType = "text/plain", description = "Readme")
    public String readme() {
      return "readme";
    }
  }

  public static class Templates {
    @ClewResourceTemplate(uriTemplate = "files://{bucket}/{+path}", description = "Any file")
    public String anyFile(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The path") String path) {
      return bucket + path;
    }

    @ClewResourceTemplate(
        uriTemplate = "files://docs/{+path}",
        mimeType = "text/markdown",
        description = "Doc")
    public String doc(@Schema(description = "The path") String path) {
      return path;
    }

    @ClewResourceTemplate(uriTemplate = "files://{bucket}/{name}", description = "Top level")
    public String topLevel(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The name") String name) {
      return bucket + name;
    }

    @ClewResourceTemplate(uriTemplate = "files://{b}/{+p}", description = "Same shape")
    public String sameShape(
        @Schema(description = "The b") String b, @Schema(description = "The p") String p) {
      return b + p;
    }

    @ClewResourceTemplate(uriTemplate = "notes://{id}-x", description = "Suffixed")
    public String suffixed(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "notes://x-{id}", description = "Prefixed")
    public String prefixed(@Schema(description = "The id") String id) {
      return id;
    }
  }

  /** Lets every handler answer: these tests are about matching, not access. */
  private static final Predicate<HandlerInvoker> OPEN = invoker -> true;

  private final ObjectMapper json = JsonMapper.builder().build();
  private final StringConverter strings = new DefaultStringConverter();
  private final ResourceRegistry registry = new ResourceRegistry();

  private RegisteredResource resource(String method) throws NoSuchMethodException {
    return RegisteredResource.of(
        ResourceSignature.of(Resources.class.getMethod(method), Resources.class), new Resources());
  }

  private RegisteredResourceTemplate template(String method) {
    Method m =
        Arrays.stream(Templates.class.getMethods())
            .filter(candidate -> candidate.getName().equals(method))
            .findFirst()
            .orElseThrow();
    return RegisteredResourceTemplate.of(
        ResourceTemplateSignature.of(m, Templates.class, strings), new Templates(), strings);
  }

  private String resolvedLabel(String uri) {
    return registry.resolve(uri, OPEN).map(ResourceMatch::label).orElse("nothing");
  }

  private static StaticResource staticAt(String uri) {
    return staticAt(uri, "static");
  }

  private static StaticResource staticAt(String uri, String name) {
    return new StaticResource(
        new Resource(uri, name, null, null, null, null, null, null, null),
        () -> ReadResourceResult.of(TextResourceContents.of(uri, "static")),
        false);
  }

  private void registerHandlers() {
    var translators = new ExceptionTranslators(List.of());
    new ResourceHandlers(
            registry,
            new ResourceResultMapper(json),
            new HandlerFailures(translators, json, json),
            json,
            TestReplays.replay(json),
            AppViews.none())
        .registerWith(new MethodRegistry());
  }

  @Nested
  class Lookup {

    @Test
    void finds_a_registered_resource_by_uri() throws Exception {
      var first = resource("first");
      registry.register(first);

      assertThat(registry.find("test://first")).containsSame(first);
    }

    @Test
    void finds_nothing_for_an_unknown_uri() {
      assertThat(registry.find("test://nope")).isEmpty();
    }

    @Test
    void is_empty_until_a_resource_is_registered() throws Exception {
      assertThat(registry.isEmpty()).isTrue();

      registry.register(resource("first"));

      assertThat(registry.isEmpty()).isFalse();
    }
  }

  @Nested
  class Registration {

    @Test
    void lists_resources_in_registration_order() throws Exception {
      registry.register(resource("second"));
      registry.register(resource("first"));

      assertThat(registry.resources())
          .extracting(r -> r.signature().uri())
          .containsExactly("test://second", "test://first");
    }

    @Test
    void a_duplicate_uri_is_rejected_naming_it_and_both_methods() throws Exception {
      registry.register(resource("first"));
      var again = resource("sameUri");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate resource URI 'test://first'")
          .hasMessageContaining("Resource method " + Resources.class.getName() + ".first")
          .hasMessageContaining("Resource method " + Resources.class.getName() + ".sameUri");
      assertThat(registry.resources()).hasSize(1);
    }

    @Test
    void a_resource_registered_after_the_handlers_are_registered_is_rejected() throws Exception {
      registry.register(resource("first"));
      registerHandlers();
      var late = resource("second");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("test://second");
      assertThat(registry.find("test://second")).isEmpty();
    }

    @Test
    void an_empty_registry_is_frozen_too() throws Exception {
      registerHandlers();
      var late = resource("first");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("already published");
    }
  }

  @Nested
  class Templates_registry {

    @Test
    void is_not_empty_with_only_a_template() {
      registry.register(template("anyFile"));

      assertThat(registry.isEmpty()).isFalse();
      assertThat(registry.resources()).isEmpty();
    }

    @Test
    void lists_templates_in_precedence_order() {
      registry.register(template("anyFile"));
      registry.register(template("topLevel"));
      registry.register(template("doc"));

      assertThat(registry.templates())
          .extracting(t -> t.signature().uriTemplate())
          .containsExactly(
              "files://docs/{+path}", "files://{bucket}/{name}", "files://{bucket}/{+path}");
    }

    @Test
    void finds_a_template_only_by_its_text_as_written() {
      var anyFile = template("anyFile");
      registry.register(anyFile);

      assertThat(registry.findTemplate("files://{bucket}/{+path}")).containsSame(anyFile);
      assertThat(registry.findTemplate("files://{b}/{+p}")).isEmpty();
      assertThat(registry.findTemplate("files://docs/readme")).isEmpty();
    }

    @Test
    void same_skeleton_fails_naming_both() {
      registry.register(template("anyFile"));
      var same = template("sameShape");

      assertThatThrownBy(() -> registry.register(same))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("files://{bucket}/{+path}")
          .hasMessageContaining("files://{b}/{+p}")
          .hasMessageContaining(Templates.class.getName() + ".anyFile")
          .hasMessageContaining(Templates.class.getName() + ".sameShape");
      assertThat(registry.templates()).hasSize(1);
    }

    @Test
    void a_template_registered_after_the_handlers_are_registered_is_rejected() {
      registerHandlers();
      var late = template("anyFile");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("files://{bucket}/{+path}")
          .hasMessageContaining("already published");
    }
  }

  @Nested
  class Resolving {

    @Test
    void static_resource_wins_over_template() throws Exception {
      registry.register(template("anyFile"));
      registry.register(resource("readme"));

      ResourceMatch.Method match =
          assertThat(registry.resolve("files://docs/readme", OPEN).orElseThrow())
              .asInstanceOf(InstanceOfAssertFactories.type(ResourceMatch.Method.class))
              .actual();

      assertThat(match.label()).isEqualTo("resource 'files://docs/readme'");
      assertThat(match.mimeType()).isEqualTo("text/plain");
      assertThat(match.variables()).isEmpty();
    }

    @Test
    void more_literal_template_wins() {
      registry.register(template("anyFile"));
      registry.register(template("doc"));

      ResourceMatch.Method match =
          assertThat(registry.resolve("files://docs/guides/setup.md", OPEN).orElseThrow())
              .asInstanceOf(InstanceOfAssertFactories.type(ResourceMatch.Method.class))
              .actual();

      assertThat(match.label()).isEqualTo("resource template 'files://docs/{+path}'");
      assertThat(match.mimeType()).isEqualTo("text/markdown");
      assertThat(match.variables()).isEqualTo(Map.of("path", "guides/setup.md"));
      assertThat(resolvedLabel("files://other/guides/setup.md"))
          .isEqualTo("resource template 'files://{bucket}/{+path}'");
    }

    @Test
    void simple_variable_template_wins_over_reserved_at_equal_literals() {
      registry.register(template("anyFile"));
      registry.register(template("topLevel"));

      assertThat(resolvedLabel("files://docs/readme.md"))
          .isEqualTo("resource template 'files://{bucket}/{name}'");
      assertThat(resolvedLabel("files://docs/guides/readme.md"))
          .isEqualTo("resource template 'files://{bucket}/{+path}'");
    }

    @Test
    void registration_order_breaks_a_tie() {
      registry.register(template("suffixed"));
      registry.register(template("prefixed"));

      assertThat(resolvedLabel("notes://x-x")).isEqualTo("resource template 'notes://{id}-x'");
    }

    @Test
    void a_uri_over_the_cap_reaches_no_template() {
      registry.register(template("anyFile"));
      String longest = "files://docs/" + "a".repeat(ResourceRegistry.MAX_TEMPLATE_URI_LENGTH - 13);
      String over = longest + "a";

      assertThat(longest).hasSize(ResourceRegistry.MAX_TEMPLATE_URI_LENGTH);
      assertThat(registry.resolve(longest, OPEN)).isPresent();
      assertThat(registry.resolve(over, OPEN)).isEmpty();
    }

    @Test
    void a_static_resource_is_found_whatever_the_length() throws Exception {
      var readme = resource("readme");
      String longUri = "files://" + "a".repeat(3000);
      registry.register(
          new RegisteredResource(
              new ResourceSignature(
                  longUri, "long", null, null, null, List.of(), readme.signature().handler()),
              readme.invoker()));

      assertThat(registry.resolve(longUri, OPEN)).isPresent();
      assertThat(ResourceRegistry.MAX_TEMPLATE_URI_LENGTH).isEqualTo(2048);
    }

    @Test
    void a_uri_nothing_matches_resolves_to_nothing() {
      registry.register(template("anyFile"));

      assertThat(registry.resolve("notes://1", OPEN)).isEmpty();
      assertThat(registry.resolve("files://docs/a%zz", OPEN)).isEmpty();
    }
  }

  @Nested
  class Statics {

    @Test
    void a_static_and_a_method_resource_cannot_share_a_uri() throws Exception {
      registry.register(resource("first"));

      var duplicate = staticAt("test://first");

      assertThatThrownBy(() -> registry.register(duplicate))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate resource URI 'test://first'")
          .hasMessageContaining("Resource method " + Resources.class.getName() + ".first");
    }

    @Test
    void a_method_resource_cannot_take_a_statics_uri() throws Exception {
      registry.register(staticAt("test://first"));

      var method = resource("first");

      assertThatThrownBy(() -> registry.register(method))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate resource URI 'test://first'");
    }

    @Test
    void two_statics_cannot_share_a_uri() {
      registry.register(staticAt("ui://x"));

      var again = staticAt("ui://x");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate resource URI 'ui://x'")
          .hasMessageContaining("static resource 'static' and static resource 'static'");
    }

    @Test
    void the_duplicate_message_names_each_static_by_its_descriptor_name() {
      registry.register(staticAt("ui://x", "first-view"));

      var again = staticAt("ui://x", "second-view");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("static resource 'first-view'")
          .hasMessageContaining("static resource 'second-view'");
    }

    @Test
    void resolve_returns_the_static_variant_for_a_static() {
      StaticResource view = staticAt("ui://x");
      registry.register(view);

      ResourceMatch match = registry.resolve("ui://x", OPEN).orElseThrow();

      assertThat(match).isEqualTo(new ResourceMatch.Static(view, "ui://x"));
      assertThat(match.label()).isEqualTo("resource 'ui://x'");
      assertThat(match.target()).isEqualTo("ui://x");
    }

    @Test
    void statics_count_toward_isEmpty_and_are_listed_in_registration_order() {
      assertThat(registry.isEmpty()).isTrue();

      var first = staticAt("ui://a");
      var second = staticAt("ui://b");
      registry.register(first);
      registry.register(second);

      assertThat(registry.isEmpty()).isFalse();
      assertThat(registry.statics()).containsExactly(first, second);
    }

    @Test
    void find_static_finds_only_a_static_at_exactly_that_uri() {
      StaticResource view = staticAt("ui://weather");
      registry.register(view);

      assertThat(registry.findStatic("ui://weather")).containsSame(view);
      assertThat(registry.findStatic("ui://weather/")).isEmpty();
      assertThat(registry.find("ui://weather")).isEmpty();
    }

    @Test
    void statics_resolve_before_templates() {
      registry.register(template("anyFile"));
      registry.register(staticAt("files://docs/readme"));

      assertThat(resolvedLabel("files://docs/readme")).isEqualTo("resource 'files://docs/readme'");
      assertThat(registry.resolve("files://docs/readme", OPEN).orElseThrow())
          .isInstanceOf(ResourceMatch.Static.class);
      assertThat(registry.resolve("files://docs/other", OPEN).orElseThrow())
          .isInstanceOf(ResourceMatch.Method.class);
    }

    @Test
    void a_static_registered_after_the_handlers_are_registered_is_rejected() {
      registry.register(staticAt("ui://a"));
      registerHandlers();

      var late = staticAt("ui://b");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("already published");
    }
  }
}
