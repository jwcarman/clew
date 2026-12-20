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
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import tools.jackson.core.JacksonException;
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
 * <p>Each entry's wire object is built once, when the entry is added, and written once then to
 * learn its encoded size, so sizing a journal never writes it again. The objects are shared by
 * every {@link #toJson} array: they and the values in them must never be changed.
 */
final class Journal {

  private static final String KIND = "k";
  private static final String NAME = "n";
  private static final String FINGERPRINT = "f";
  private static final String VALUE = "v";
  private static final ObjectMapper WIRE = JsonRpcCodec.wireMapper();
  private static final Journal EMPTY = new Journal(List.of(), List.of());

  /**
   * One entry's wire object, with its size as clew's wire mapper writes it.
   *
   * @param node the entry's wire object
   * @param bytes its encoded size in UTF-8 bytes
   */
  private record Written(ObjectNode node, int bytes) {}

  private final List<JournalEntry> entries;

  /** Each entry's wire object, by position. */
  private final List<Written> written;

  private final int bytes;

  private Journal(List<JournalEntry> entries, List<Written> written) {
    this.entries = entries;
    this.written = written;
    this.bytes = written.stream().mapToInt(Written::bytes).sum();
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
    List<Written> writtenCopy = new ArrayList<>(written);
    writtenCopy.add(written(entry));
    return new Journal(List.copyOf(copy), List.copyOf(writtenCopy));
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
    List<Written> writtenCopy = new ArrayList<>(written);
    writtenCopy.set(last.position(), written(answered));
    return new Journal(List.copyOf(copy), List.copyOf(writtenCopy));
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

  /** The journal as clew's wire JSON: a new array of the entries' wire objects. */
  ArrayNode toJson() {
    ArrayNode array = JsonNodeFactory.instance.arrayNode();
    written.forEach(entry -> array.add(entry.node()));
    return array;
  }

  /**
   * The entry's wire object, a container clew builds holding the entry's value tree, and its size
   * as clew's wire mapper writes it.
   */
  private static Written written(JournalEntry entry) {
    ObjectNode node = JsonNodeFactory.instance.objectNode();
    node.put(KIND, entry.kind().wireName());
    node.put(NAME, entry.name());
    node.put(FINGERPRINT, entry.fingerprint());
    if (!entry.pending()) {
      node.set(VALUE, entry.value());
    }
    return new Written(node, WIRE.writeValueAsBytes(node).length);
  }

  /** The size in UTF-8 bytes of the journal written by clew's wire mapper. */
  int encodedSize() {
    // The brackets, the entries, and a comma between each two.
    return 2 + bytes + Math.max(0, entries.size() - 1);
  }

  /**
   * Reads a journal from its wire JSON. The journal was written by clew, into a token it sealed or
   * a task store it trusts, so a malformed one is not told apart from any other.
   *
   * @throws IllegalArgumentException if the JSON is not an array of well-formed entries, or an
   *     entry other than the last has no value
   */
  static Journal fromJson(JsonNode node) {
    List<JournalEntry> entries = new ArrayList<>();
    List<Written> written = new ArrayList<>();
    try {
      if (node == null || !node.isArray()) {
        throw new IllegalArgumentException("a journal is an array");
      }
      int last = node.size() - 1;
      for (int position = 0; position <= last; position++) {
        JsonNode entry = node.get(position);
        JsonNode value = entry.get(VALUE);
        if (value == null && position != last) {
          throw new IllegalArgumentException("only the last journal entry can be pending");
        }
        JournalEntry read =
            new JournalEntry(
                position,
                kind(entry.required(KIND).stringValue()),
                entry.required(NAME).stringValue(),
                entry.required(FINGERPRINT).stringValue(),
                value);
        entries.add(read);
        written.add(written(read));
      }
    } catch (JacksonException | IllegalArgumentException e) {
      throw new IllegalArgumentException("The journal is malformed", e);
    }
    return new Journal(List.copyOf(entries), List.copyOf(written));
  }

  private static Kind kind(String wireName) {
    for (Kind kind : Kind.values()) {
      if (kind.wireName().equals(wireName)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown journal entry kind");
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
