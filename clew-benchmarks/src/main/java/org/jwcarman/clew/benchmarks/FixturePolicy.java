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
package org.jwcarman.clew.benchmarks;

/**
 * The {@code policy} bean the costliest guarded fixtures reference from their {@code @PreAuthorize}
 * expressions, as an application's own authorization bean would be: {@code @policy.open()}.
 */
public final class FixturePolicy {

  /**
   * Admits every caller, so the gate's cost is the bean reference and the call, not a decision.
   *
   * @return true
   */
  public boolean open() {
    return true;
  }
}
