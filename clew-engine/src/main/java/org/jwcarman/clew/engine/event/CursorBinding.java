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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Objects;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.replay.CanonicalJson;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a cursor is bound to: the event, the subscription's arguments and the caller. A cursor opens
 * only for the binding it was sealed for.
 *
 * <p>The binding is held as a digest, so that a cursor's length does not depend on the arguments: a
 * cursor that carried large arguments would be too long to open again, and every poll would be a
 * gap.
 *
 * @param event the event type's name, for messages
 * @param digest the SHA-256, base64url with no padding, of the canonical JSON array {@code [event,
 *     arguments, issuer, subject]}
 */
public record CursorBinding(String event, String digest) {

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  /** Checks that both values are there. */
  public CursorBinding {
    Objects.requireNonNull(event, "event");
    Objects.requireNonNull(digest, "digest");
  }

  /**
   * The binding of one subscription. The order of the arguments' properties does not matter.
   *
   * @param event the event type's name
   * @param arguments the subscription's arguments; null, when absent, is the same as an empty
   *     object
   * @param caller who is polling; its claims take no part
   */
  public static CursorBinding of(String event, ObjectNode arguments, ClewIdentity caller) {
    ArrayNode values =
        JsonNodeFactory.instance
            .arrayNode()
            .add(event)
            .add(arguments == null ? JsonNodeFactory.instance.objectNode() : arguments)
            .add(caller.issuer())
            .add(caller.subject());
    return new CursorBinding(
        event, ENCODER.encodeToString(sha256().digest(CanonicalJson.write(values))));
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required of every Java platform", e);
    }
  }
}
