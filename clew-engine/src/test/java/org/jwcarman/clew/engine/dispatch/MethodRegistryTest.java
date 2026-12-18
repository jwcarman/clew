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
package org.jwcarman.clew.engine.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MethodRegistryTest {

  private final MethodRegistry registry = new MethodRegistry();
  private final MethodHandler handler = (params, ctx, sink) -> null;

  @Nested
  class Registering {

    @Test
    void duplicate_registration_fails() {
      registry.register("tools/list", handler);

      assertThatThrownBy(() -> registry.register("tools/list", handler))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("tools/list");
    }

    @Test
    void register_returns_the_registry_for_chaining() {
      assertThat(registry.register("a", handler)).isSameAs(registry);
    }
  }

  @Nested
  class Finding {

    @Test
    void returns_the_registered_handler() {
      registry.register("tools/list", handler);

      assertThat(registry.find("tools/list")).containsSame(handler);
    }

    @Test
    void returns_empty_for_unknown() {
      assertThat(registry.find("nope")).isEmpty();
    }
  }
}
