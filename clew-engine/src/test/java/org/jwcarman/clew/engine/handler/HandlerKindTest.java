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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jwcarman.clew.api.ClewInteractiveContext;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.api.event.ClewEventContext;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerKindTest {

  @Nested
  class Context_types {

    @Test
    void event_kind_takes_the_event_context() {
      assertThat(HandlerKind.EVENT.contextType()).isEqualTo(ClewEventContext.class);
      assertThat(HandlerKind.EVENT.noun()).isEqualTo("an event");
    }

    @ParameterizedTest
    @EnumSource(HandlerKind.class)
    void every_kinds_context_type_is_known(HandlerKind kind) {
      assertThat(HandlerKind.CONTEXT_TYPES).contains(kind.contextType());
    }

    @Test
    void the_shared_bases_come_last() {
      assertThat(HandlerKind.CONTEXT_TYPES)
          .endsWith(ClewInteractiveContext.class, ClewRequestContext.class);
    }
  }
}
