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
package org.jwcarman.clew.engine.replay;

import java.time.Duration;
import java.util.Objects;

/**
 * Limits on journaled replay.
 *
 * @param tokenTtl how long a {@code requestState} token stays valid after it is issued ({@code
 *     clew.replay.token-ttl}); must be positive
 * @param maxJournalBytes the largest journal, in UTF-8 bytes of its JSON, a round may build ({@code
 *     clew.replay.max-journal-size}); must be positive
 */
public record ReplaySettings(Duration tokenTtl, int maxJournalBytes) {

  /** Ten minutes and 64 KiB. */
  public static final ReplaySettings DEFAULTS = new ReplaySettings(Duration.ofMinutes(10), 65_536);

  /**
   * Validates the settings.
   *
   * @throws IllegalArgumentException if either value is not positive; the message names the
   *     property
   */
  public ReplaySettings {
    Objects.requireNonNull(tokenTtl, "tokenTtl");
    if (!tokenTtl.isPositive()) {
      throw new IllegalArgumentException("clew.replay.token-ttl: must be positive");
    }
    if (maxJournalBytes <= 0) {
      throw new IllegalArgumentException("clew.replay.max-journal-size: must be positive");
    }
  }
}
