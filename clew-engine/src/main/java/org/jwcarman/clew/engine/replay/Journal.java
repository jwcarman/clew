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
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The journal of a handler's {@code step} and {@code elicit} entries: an immutable list whose index
 * is the entry's position.
 *
 * <p>Only the last entry may be pending (an elicit with no value yet). On the wire the journal is a
 * JSON array of {@code {"k":"step"|"elicit","n":name,"f":fingerprint,"v":value}} objects, with
 * {@code "v"} omitted while pending. The array structure is clew's wire format, written by clew's
 * wire mapper; the values inside it are trees written by the application's binding mapper.
 *
 * <p>The encoded size is kept as the journal grows: each entry is written once, the first time a
 * size is asked for after it was added, so sizing a journal after every append costs as much in all
 * as writing it once. Every size must be asked for with the same wire mapper. Each entry's wire
 * object is built once, when the entry is added, and shared by every {@link #toJson} array: those
 * objects and the values in them must never be changed.
 */
final class Journal {

  private static final String KIND = "k";
  private static final String NAME = "n";
  private static final String FINGERPRINT = "f";
  private static final String VALUE = "v";
  private static final Journal EMPTY = new Journal(List.of(), List.of(), Sizes.NONE);

  private final List<JournalEntry> entries;

  /** Each entry's wire object, by position. */
  private final List<ObjectNode> nodes;

  /** The encoded sizes of the entries known so far; replaced, never changed, as more are known. */
  private Sizes sizes;

  private Journal(List<JournalEntry> entries, List<ObjectNode> nodes, Sizes sizes) {
    this.entries = entries;
    this.nodes = nodes;
    this.sizes = sizes;
  }

  /**
   * The encoded sizes of the first {@code count} entries.
   *
   * @param count how many entries, from the first, are sized
   * @param bytes the sum of their sizes, each entry written on its own
   * @param lastBytes the size of the last of them; unknown (-1) only when an answer replaced the
   *     entry after them, which is never answered again, so it is never needed
   */
  private record Sizes(int count, int bytes, int lastBytes) {
    static final Sizes NONE = new Sizes(0, 0, 0);
    static final int UNKNOWN = -1;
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
    List<ObjectNode> nodesCopy = new ArrayList<>(nodes);
    nodesCopy.add(node(entry));
    // Every entry sized here is still in the copy, unchanged.
    return new Journal(List.copyOf(copy), List.copyOf(nodesCopy), sizes);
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
    JournalEntry answered = last.withValue(value);
    copy.set(last.position(), answered);
    List<ObjectNode> nodesCopy = new ArrayList<>(nodes);
    nodesCopy.set(last.position(), node(answered));
    Sizes known = sizes;
    if (known.count() == entries.size()) {
      // The answered entry was sized while pending: drop it, keep the rest.
      known = new Sizes(known.count() - 1, known.bytes() - known.lastBytes(), Sizes.UNKNOWN);
    }
    return new Journal(List.copyOf(copy), List.copyOf(nodesCopy), known);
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
    nodes.forEach(array::add);
    return array;
  }

  /** The entry's wire object: a container clew builds, holding the entry's value tree. */
  private static ObjectNode node(JournalEntry entry) {
    ObjectNode node = JsonNodeFactory.instance.objectNode();
    node.put(KIND, entry.kind().wireName());
    node.put(NAME, entry.name());
    node.put(FINGERPRINT, entry.fingerprint());
    if (!entry.pending()) {
      node.set(VALUE, entry.value());
    }
    return node;
  }

  /**
   * The size in UTF-8 bytes of the journal written by clew's wire mapper. Only the entries not
   * sized before are written.
   */
  int encodedSize(ObjectMapper wire) {
    Sizes known = sizes;
    int count = known.count();
    if (count < entries.size()) {
      int bytes = known.bytes();
      int last = known.lastBytes();
      for (int i = count; i < entries.size(); i++) {
        last = wire.writeValueAsBytes(nodes.get(i)).length;
        bytes += last;
      }
      // Sizes is immutable, so a racing reader sees either the old or the new one, both correct.
      known = new Sizes(entries.size(), bytes, last);
      sizes = known;
    }
    // The brackets, the entries, and a comma between each two.
    return 2 + known.bytes() + Math.max(0, entries.size() - 1);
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
    List<ObjectNode> nodes = new ArrayList<>(node.size());
    int last = node.size() - 1;
    for (int position = 0; position <= last; position++) {
      JournalEntry entry = entry(node.get(position), position, position == last);
      entries.add(entry);
      nodes.add(node(entry));
    }
    return new Journal(List.copyOf(entries), List.copyOf(nodes), Sizes.NONE);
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
