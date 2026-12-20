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

package org.jwcarman.clew.engine;

import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.observe.ClewObservations;
import tools.jackson.databind.JsonNode;

/** Builds the {@link ClewEngine} that tests drive, with the defaults most of them want. */
public final class TestEngines {

  private TestEngines() {}

  /** An engine that adds nothing to its responses and observes nothing. */
  public static ClewEngine engine(MethodRegistry registry) {
    return engine(registry, null);
  }

  /** An engine that adds {@code serverInfo} to its final responses and observes nothing. */
  public static ClewEngine engine(MethodRegistry registry, JsonNode serverInfo) {
    return new ClewEngine(registry, serverInfo, ClewObservations.NOOP);
  }
}
