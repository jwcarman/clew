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

package org.jwcarman.clew.autoconfigure.stdio;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioRuntimeHintsTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  @Test
  void the_transport_and_http_controller_are_registered() {
    RuntimeHints hints = new RuntimeHints();
    new StdioRuntimeHints().registerHints(hints, StdioRuntimeHintsTest.class.getClassLoader());

    assertThat(StdioRuntimeHints.PROBED)
        .containsExactly(StdioOutputGuard.TRANSPORT, StdioOutputGuard.HTTP);
    assertThat(hints)
        .matches(REFLECTION.onType(TypeReference.of(StdioOutputGuard.TRANSPORT)))
        .matches(REFLECTION.onType(TypeReference.of(StdioOutputGuard.HTTP)));
  }
}
