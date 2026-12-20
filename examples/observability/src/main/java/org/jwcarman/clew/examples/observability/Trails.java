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
package org.jwcarman.clew.examples.observability;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The trails the station knows. A fixed list, so every input that fails is predictable. */
final class Trails {

  /** One trail. */
  record Trail(String id, String name, int miles) {}

  private static final List<Trail> ALL =
      List.of(
          new Trail("cinder-ridge", "Cinder Ridge", 9),
          new Trail("heron-marsh", "Heron Marsh", 4),
          new Trail("fernhollow-loop", "Fernhollow Loop", 3),
          new Trail("aspen-switchbacks", "Aspen Switchbacks", 7));

  private static final Map<String, Trail> BY_ID =
      ALL.stream().collect(Collectors.toUnmodifiableMap(Trail::id, Function.identity()));

  private Trails() {}

  static List<Trail> all() {
    return ALL;
  }

  static Optional<Trail> find(String id) {
    return Optional.ofNullable(BY_ID.get(id));
  }
}
