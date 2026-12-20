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
package org.jwcarman.clew.stdio.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ApplicationContext;

/**
 * A user's plain {@code @SpringBootTest} on the stdio starter. Surefire's forked JVM uses standard
 * input as its command pipe and standard output as its event channel, so if the transport started
 * here the context would never finish loading, or the channel would be corrupted. The module has a
 * web stack only so the subprocess tests can check it is switched off; a stdio app has none, so the
 * test context is not a web one either.
 */
@SpringBootTest(
    classes = StdioTestApp.class,
    webEnvironment = WebEnvironment.NONE,
    properties = {"spring.main.banner-mode=off", "logging.level.root=error"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioSpringBootTestTest {

  /** Standard output as it was before the test context started. */
  private static final PrintStream ORIGINAL_OUT = System.out;

  @Nested
  @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
  class Context {

    @Test
    void the_context_loads_without_serving_stdio(ApplicationContext context) {
      assertThat(context.getBeanNamesForType(ApplicationRunner.class)).isEmpty();
      assertThat(context.getBeanNamesForType(StdioTestApp.class)).hasSize(1);
    }

    @Test
    void standard_output_is_left_alone() {
      assertThat(System.out).isSameAs(ORIGINAL_OUT);
    }
  }
}
