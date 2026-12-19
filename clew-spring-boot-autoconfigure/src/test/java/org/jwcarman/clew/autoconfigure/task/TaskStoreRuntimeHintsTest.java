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

package org.jwcarman.clew.autoconfigure.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskStoreRuntimeHintsTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  @Test
  void the_durable_store_classes_are_registered() {
    RuntimeHints hints = new RuntimeHints();
    new TaskStoreRuntimeHints()
        .registerHints(hints, TaskStoreRuntimeHintsTest.class.getClassLoader());

    assertThat(TaskStoreRuntimeHints.PROBED)
        .containsExactly(ClewTaskStores.REDIS_STORE_CLASS, ClewTaskStores.JDBC_STORE_CLASS);
    assertThat(hints)
        .matches(REFLECTION.onType(TypeReference.of(ClewTaskStores.REDIS_STORE_CLASS)))
        .matches(REFLECTION.onType(TypeReference.of(ClewTaskStores.JDBC_STORE_CLASS)));
  }
}
