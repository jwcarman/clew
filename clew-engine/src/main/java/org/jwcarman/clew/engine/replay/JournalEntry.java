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

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * One journal entry: the Nth {@code step} or {@code elicit} a handler reached.
 *
 * <p>{@code value} is a JSON tree written by the application's binding mapper. It is {@code null}
 * only for an elicit that has not been answered yet (a pending entry); a step always has a value,
 * which is JSON null when the step returned {@code null}.
 *
 * @param position the entry's index in the journal
 * @param kind step or elicit
 * @param name the step's name, or the elicit's key
 * @param fingerprint the {@link Fingerprint} of what was asked
 * @param value the recorded value, or {@code null} while an elicit is pending
 */
record JournalEntry(int position, Kind kind, String name, String fingerprint, JsonNode value) {

  /** The kind of entry, with its wire name. */
  enum Kind {
    STEP("step"),
    ELICIT("elicit");

    private final String wireName;

    Kind(String wireName) {
      this.wireName = wireName;
    }

    /** The name written in the journal's {@code "k"} field. */
    String wireName() {
      return wireName;
    }
  }

  JournalEntry {
    if (position < 0) {
      throw new IllegalArgumentException("Journal entry position " + position + " is negative");
    }
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(fingerprint, "fingerprint");
    if (kind == Kind.STEP && value == null) {
      throw new IllegalArgumentException(
          "Journal entry "
              + position
              + " is a step without a value; only an elicit can be pending");
    }
  }

  /** Whether this is an elicit still waiting for its answer. */
  boolean pending() {
    return value == null;
  }

  /** A copy of this entry holding {@code value}. */
  JournalEntry withValue(JsonNode value) {
    return new JournalEntry(position, kind, name, fingerprint, value);
  }
}
