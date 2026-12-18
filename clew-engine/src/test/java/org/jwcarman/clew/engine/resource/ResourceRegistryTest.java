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

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceRegistryTest {

  public static class Resources {
    @ClewResource(uri = "test://first")
    public String first() {
      return "1";
    }

    @ClewResource(uri = "test://second")
    public String second() {
      return "2";
    }

    @ClewResource(uri = "test://first", name = "again")
    public String sameUri() {
      return "1 again";
    }
  }

  private final ObjectMapper json = JsonMapper.builder().build();
  private final ResourceRegistry registry = new ResourceRegistry();

  private RegisteredResource resource(String method) throws NoSuchMethodException {
    return RegisteredResource.of(
        ResourceSignature.of(Resources.class.getMethod(method), Resources.class),
        new Resources(),
        json);
  }

  private void registerHandlers() {
    var translators = new ExceptionTranslators(List.of());
    new ResourceHandlers(
            registry, new ResourceResultMapper(), new HandlerFailures(translators, json), json)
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
    void a_duplicate_uri_is_rejected_naming_it() throws Exception {
      registry.register(resource("first"));
      var again = resource("sameUri");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("test://first");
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
}
