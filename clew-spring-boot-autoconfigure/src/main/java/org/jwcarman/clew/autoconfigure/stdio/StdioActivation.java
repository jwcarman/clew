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

import org.springframework.core.env.PropertyResolver;

/**
 * Decides whether the stdio transport is wanted, for both {@link StdioOutputGuard} and {@link
 * ClewStdioAutoConfiguration}, so the two never disagree.
 *
 * <p>An explicit {@code clew.stdio.enabled} always wins. Without one, the transport is on, except
 * inside a {@code @SpringBootTest} context: there standard input and output belong to the test
 * runner (Surefire's command pipe and event channel), so serving them would hang the test.
 */
final class StdioActivation {

  /** The switch for the transport. */
  static final String ENABLED = "clew.stdio.enabled";

  /** The marker property Spring Boot's test bootstrapper adds to every {@code @SpringBootTest}. */
  static final String TEST_CONTEXT =
      "org.springframework.boot.test.context.SpringBootTestContextBootstrapper";

  private StdioActivation() {}

  /** Returns whether the transport is wanted in this environment. */
  static boolean wanted(PropertyResolver environment) {
    Boolean explicit = environment.getProperty(ENABLED, Boolean.class);
    if (explicit != null) {
      return explicit;
    }
    return !environment.getProperty(TEST_CONTEXT, Boolean.class, false);
  }
}
