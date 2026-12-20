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

package org.jwcarman.clew.autoconfigure.aot;

import java.util.List;

/**
 * Opens {@link ClewRuntimeHints#probedNames()} to the tests of the packages that probe, so each can
 * check that its own constants are registered for a native image.
 */
public final class ProbedNames {

  private ProbedNames() {}

  /** Returns every class name the native hints register when present. */
  public static List<String> all() {
    return ClewRuntimeHints.probedNames();
  }

  /** Returns every class name the native hints register with its declared methods readable. */
  public static List<String> introspected() {
    return ClewRuntimeHints.introspectedNames();
  }
}
