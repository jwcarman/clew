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

import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The protocol versions clew supports, and the one check every transport and the engine use. */
public final class ProtocolVersions {

  private ProtocolVersions() {}

  /**
   * Requires {@code version} to be one clew supports.
   *
   * @throws JsonRpcException.ProtocolError the {@code UnsupportedProtocolVersionError} {@code
   *     schema.ts} defines: code -32022 with {@code data} of {@code requested} and {@code
   *     supported}
   */
  public static void requireSupported(String version) {
    if (isSupported(version)) {
      return;
    }
    JsonNodeFactory nodes = JsonNodeFactory.instance;
    ObjectNode data = nodes.objectNode();
    data.put("requested", version);
    data.set("supported", nodes.arrayNode().add(ProtocolVersion.CURRENT));
    throw new JsonRpcException.ProtocolError(
        ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION,
        "Unsupported protocol version: " + LogSafe.clientString(version),
        data);
  }

  /** Returns whether {@code version} is one clew supports. */
  public static boolean isSupported(String version) {
    return ProtocolVersion.CURRENT.equals(version);
  }
}
