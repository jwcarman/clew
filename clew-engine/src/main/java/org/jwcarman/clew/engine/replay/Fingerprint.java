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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Objects;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fingerprints of journal entries: SHA-256 over length-prefixed fields, base64url with no padding.
 *
 * <p>Each field is written as a 4-byte big-endian length and its UTF-8 bytes, in the order {@code
 * "clew-journal-1"}, kind, name, then the kind's own fields: for a step, the result type's
 * canonical form; for an elicit, the message and then the requested schema written with its
 * properties sorted. The schema writer is a canonical encoding, not a user value, so it comes from
 * a private plain mapper rather than the application's binding mapper.
 */
final class Fingerprint {

  private static final String DOMAIN = "clew-journal-1";
  private static final ObjectWriter CANONICAL =
      JsonMapper.builder().build().writer(JsonNodeFeature.WRITE_PROPERTIES_SORTED);
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private Fingerprint() {}

  /** The fingerprint of a step with the given name and canonical result type. */
  static String step(String name, String canonicalType) {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(canonicalType, "canonicalType");
    return digest(utf8(Kind.STEP.wireName()), utf8(name), utf8(canonicalType));
  }

  /** The fingerprint of an elicit with the given name, message and requested schema. */
  static String elicit(String name, String message, JsonNode requestedSchema) {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(requestedSchema, "requestedSchema");
    return digest(
        utf8(Kind.ELICIT.wireName()),
        utf8(name),
        utf8(message),
        CANONICAL.writeValueAsBytes(requestedSchema));
  }

  private static String digest(byte[]... fields) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    field(out, utf8(DOMAIN));
    for (byte[] f : fields) {
      field(out, f);
    }
    return ENCODER.encodeToString(sha256().digest(out.toByteArray()));
  }

  private static void field(ByteArrayOutputStream out, byte[] bytes) {
    out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
    out.writeBytes(bytes);
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required of every Java platform", e);
    }
  }
}
