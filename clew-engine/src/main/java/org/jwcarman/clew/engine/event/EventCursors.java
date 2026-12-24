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
package org.jwcarman.clew.engine.event;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.replay.ExactJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Seals and opens the cursors of {@code events/poll} and {@code events/stream}.
 *
 * <p>A cursor is a {@link Sealer} token whose plaintext is {@code {"b":digest, "p":position}}: the
 * {@linkplain CursorBinding#digest() digest} of the subscription it belongs to, and the position to
 * read from. Its own version and purpose keep it apart from a {@code requestState} token sealed
 * under the same keys. The position is read back exactly, every number with a fraction or an
 * exponent as a {@code BigDecimal}.
 *
 * <p>A cursor that does not open and one that belongs to another subscription give the same empty
 * result, so there is no oracle.
 */
public final class EventCursors {

  /** The first byte of every cursor. */
  public static final byte VERSION = 0x02;

  /** The purpose every cursor is sealed for. */
  public static final String PURPOSE = "clew/event-cursor";

  /** The longest cursor, in characters: none longer is sealed, and none longer is decoded. */
  public static final int MAX_LENGTH = 4096;

  private static final String BINDING = "b";
  private static final String POSITION = "p";
  private static final byte[] PURPOSE_BYTES = utf8(PURPOSE);

  private static final Logger LOG = LoggerFactory.getLogger(EventCursors.class);

  private final Sealer sealer;
  private final ObjectMapper wire;
  private final ExactJson exact;

  /**
   * Creates the cursors' codec.
   *
   * @param sealer seals and opens the tokens
   * @param wire clew's wire mapper, which writes the cursor's JSON
   */
  public EventCursors(Sealer sealer, ObjectMapper wire) {
    this.sealer = Objects.requireNonNull(sealer, "sealer");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.exact = new ExactJson(wire);
  }

  /**
   * Seals a position into a cursor.
   *
   * @param binding the subscription the cursor belongs to
   * @param position where the next poll starts
   * @throws IllegalStateException if the cursor would never open, because it would be longer than
   *     {@link #MAX_LENGTH} or its JSON does not read back; only a source's position can cause
   *     that, and the message does not quote it
   */
  public String seal(CursorBinding binding, JsonNode position) {
    Objects.requireNonNull(position, "position");
    ObjectNode node = wire.createObjectNode();
    node.put(BINDING, binding.digest());
    node.set(POSITION, position);
    byte[] plaintext;
    try {
      plaintext = exact.write(node);
      exact.read(plaintext);
    } catch (JacksonException _) {
      // The parser accepts less than the generator writes. Its message may quote the position.
      throw new IllegalStateException(
          "The cursor for event '"
              + binding.event()
              + "' would not read back; the position its event source returns has a number that is"
              + " too long or a broken property name");
    }
    String cursor = sealer.seal(VERSION, PURPOSE_BYTES, plaintext);
    if (cursor.length() > MAX_LENGTH) {
      throw new IllegalStateException(
          "The cursor for event '"
              + binding.event()
              + "' would be "
              + cursor.length()
              + " characters, over the limit of "
              + MAX_LENGTH
              + "; make the position its event source returns smaller");
    }
    return cursor;
  }

  /**
   * Opens a cursor and gives its position, or empty if it does not open or belongs to another
   * subscription.
   *
   * @param binding the subscription being polled
   * @param cursor the cursor, as the client sent it
   */
  public Optional<JsonNode> open(CursorBinding binding, String cursor) {
    // Only seal writes a plaintext that authenticates, so what opens is read plainly.
    return sealer
        .open(VERSION, PURPOSE_BYTES, cursor, MAX_LENGTH)
        .map(exact::read)
        .filter(node -> isFor(binding, node))
        .map(node -> node.required(POSITION));
  }

  /** Seals a position in the log of an event that clew stores. */
  String sealStored(CursorBinding binding, String position) {
    return seal(binding, JsonNodeFactory.instance.stringNode(position));
  }

  /**
   * Opens a cursor of an event that clew stores, and gives its position, or empty if the
   * subscription has to start from now, with events missed.
   */
  Optional<String> openStored(CursorBinding binding, String cursor) {
    // A position that is not a string is a source's: the event had one when the cursor was sealed.
    Optional<String> position =
        open(binding, cursor).filter(JsonNode::isString).map(JsonNode::stringValue);
    if (position.isEmpty()) {
      LOG.debug(
          "Event '{}': the cursor does not open; its client starts from now, truncated",
          binding.event());
    }
    return position;
  }

  private static boolean isFor(CursorBinding binding, JsonNode node) {
    return MessageDigest.isEqual(
        utf8(binding.digest()), utf8(node.required(BINDING).stringValue()));
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
