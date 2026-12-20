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
package org.jwcarman.clew.autoconfigure.task.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JdbcScriptRuntimeHintsTest {

  @Test
  void every_shipped_script_is_a_resource_of_the_image() {
    RuntimeHints hints = new RuntimeHints();
    new JdbcScriptRuntimeHints()
        .registerHints(hints, JdbcScriptRuntimeHintsTest.class.getClassLoader());

    for (String platform : new String[] {"postgresql", "mysql", "mariadb", "h2"}) {
      String script = JdbcTaskTable.SCRIPT.formatted(platform).substring("classpath:".length());
      assertThat(getClass().getClassLoader().getResource(script)).isNotNull();
      assertThat(hints).matches(RuntimeHintsPredicates.resource().forResource(script));
    }
  }
}
