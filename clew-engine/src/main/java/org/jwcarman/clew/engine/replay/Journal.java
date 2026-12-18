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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The journal of a handler's {@code step} and {@code elicit} entries: an immutable list whose index
 * is the entry's position.
 *
 * <p>Only the last entry may be pending (an elicit with no value yet). On the wire the journal is a
 * JSON array of {@code {"k":"step"|"elicit","n":name,"f":fingerprint,"v":value}} objects, with
 * {@code "v"} omitted while pending. The array structure is clew's wire format, written by clew's
 * wire mapper; the values inside it are trees written by the application's binding mapper.
 */
final class Journal {

  private static final String KIND = "k";
  private static final String NAME = "n";
  private static final String FINGERPRINT = "f";
  private static final String VALUE = "v";
  private static final Journal EMPTY = new Journal(List.of());

  private final List<JournalEntry> entries;

  private Journal(List<JournalEntry> entries) {
    this.entries = entries;
  }

  /** The journal with no entries. */
  static Journal empty() {
    return EMPTY;
  }

  /**
   * A copy of this journal with {@code entry} appended.
   *
   * @throws IllegalArgumentException if the entry's position is not {@link #size()}
   * @throws IllegalStateException if the journal has a pending entry
   */
  Journal append(JournalEntry entry) {
    Objects.requireNonNull(entry, "entry");
    if (entry.position() != entries.size()) {
      throw new IllegalArgumentException(
          "Cannot append a journal entry at position "
              + entry.position()
              + "; expected "
              + entries.size());
    }
    if (pending().isPresent()) {
      throw new IllegalStateException("Cannot append after a pending journal entry");
    }
    List<JournalEntry> copy = new ArrayList<>(entries);
    copy.add(entry);
    return new Journal(List.copyOf(copy));
  }

  /**
   * A copy of this journal with the pending last entry filled with {@code value}.
   *
   * @throws IllegalStateException if no entry is pending
   */
  Journal answer(JsonNode value) {
    Objects.requireNonNull(value, "value");
    JournalEntry last =
        pending().orElseThrow(() -> new IllegalStateException("The journal has no pending entry"));
    List<JournalEntry> copy = new ArrayList<>(entries);
    copy.set(last.position(), last.withValue(value));
    return new Journal(List.copyOf(copy));
  }

  /** The entry at {@code position}, if there is one. */
  Optional<JournalEntry> at(int position) {
    if (position < 0 || position >= entries.size()) {
      return Optional.empty();
    }
    return Optional.of(entries.get(position));
  }

  /** The number of entries. */
  int size() {
    return entries.size();
  }

  /** The pending last entry, if there is one. */
  Optional<JournalEntry> pending() {
    if (entries.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(entries.getLast()).filter(JournalEntry::pending);
  }

  /** The journal as clew's wire JSON, built with clew's wire mapper. */
  ArrayNode toJson(ObjectMapper wire) {
    ArrayNode array = wire.createArrayNode();
    for (JournalEntry entry : entries) {
      ObjectNode node = array.addObject();
      node.put(KIND, entry.kind().wireName());
      node.put(NAME, entry.name());
      node.put(FINGERPRINT, entry.fingerprint());
      if (!entry.pending()) {
        node.set(VALUE, entry.value());
      }
    }
    return array;
  }

  /** The size in UTF-8 bytes of the journal written by clew's wire mapper. */
  int encodedSize(ObjectMapper wire) {
    return wire.writeValueAsBytes(toJson(wire)).length;
  }

  /**
   * Reads a journal from its wire JSON.
   *
   * @throws IllegalArgumentException if the JSON is not an array of well-formed entries, or an
   *     entry other than a final elicit has no value
   */
  static Journal fromJson(JsonNode node) {
    if (node == null || !node.isArray()) {
      throw new IllegalArgumentException("A journal must be a JSON array");
    }
    List<JournalEntry> entries = new ArrayList<>(node.size());
    int last = node.size() - 1;
    for (int position = 0; position <= last; position++) {
      entries.add(entry(node.get(position), position, position == last));
    }
    return new Journal(List.copyOf(entries));
  }

  private static JournalEntry entry(JsonNode node, int position, boolean isLast) {
    if (!node.isObject()) {
      throw malformed(position, "is not an object");
    }
    Kind kind = kind(node.get(KIND), position);
    String name = string(node, NAME, position);
    String fingerprint = string(node, FINGERPRINT, position);
    JsonNode value = node.get(VALUE);
    if (value == null && !isLast) {
      throw malformed(position, "has no value, but only the last entry can be pending");
    }
    return new JournalEntry(position, kind, name, fingerprint, value);
  }

  private static Kind kind(JsonNode node, int position) {
    if (node != null && node.isString()) {
      for (Kind kind : Kind.values()) {
        if (kind.wireName().equals(node.stringValue())) {
          return kind;
        }
      }
    }
    throw malformed(position, "has an unknown kind");
  }

  private static String string(JsonNode entry, String field, int position) {
    JsonNode node = entry.get(field);
    if (node == null || !node.isString()) {
      throw malformed(position, "needs a string \"" + field + "\"");
    }
    return node.stringValue();
  }

  private static IllegalArgumentException malformed(int position, String problem) {
    return new IllegalArgumentException("Journal entry " + position + " " + problem);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof Journal other && entries.equals(other.entries);
  }

  @Override
  public int hashCode() {
    return entries.hashCode();
  }

  @Override
  public String toString() {
    return "Journal" + entries;
  }
}
