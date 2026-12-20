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

package org.jwcarman.clew.autoconfigure.oauth2;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewOAuth2RuntimeHintsTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  @Test
  void dispatcher_servlet_path_is_registered() {
    RuntimeHints hints = new RuntimeHints();
    new ClewOAuth2RuntimeHints()
        .registerHints(hints, ClewOAuth2RuntimeHintsTest.class.getClassLoader());

    assertThat(ClewOAuth2RuntimeHints.PROBED)
        .containsExactly(ClewOAuth2AutoConfiguration.DISPATCHER_SERVLET_PATH);
    assertThat(hints)
        .matches(
            REFLECTION.onType(
                TypeReference.of(ClewOAuth2AutoConfiguration.DISPATCHER_SERVLET_PATH)));
  }
}
