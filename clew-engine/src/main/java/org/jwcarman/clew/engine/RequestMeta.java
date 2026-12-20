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

import java.util.Objects;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The MCP fields a client sends in a request's {@code params._meta}.
 *
 * <p>{@link #parse} is the one reader of a request's {@code _meta} and {@link #protocolVersionOf}
 * the one reader of its protocol version, which transports reuse to compare against headers.
 *
 * @param protocolVersion {@code io.modelcontextprotocol/protocolVersion}; never null
 * @param clientCapabilities {@code io.modelcontextprotocol/clientCapabilities}; null only for a
 *     notification
 * @param progressToken the {@code progressToken} (a string or integer node), or null if absent
 */
public record RequestMeta(
    String protocolVersion, ObjectNode clientCapabilities, JsonNode progressToken) {

  /** The -32602 message for a request without client capabilities. */
  static final String MISSING_CLIENT_CAPABILITIES = "Missing client capabilities";

  private static final String PROTOCOL_VERSION_KEY = "io.modelcontextprotocol/protocolVersion";

  private static final String CLIENT_CAPABILITIES_KEY =
      "io.modelcontextprotocol/clientCapabilities";

  private static final String META = "_meta";
  private static final String PROGRESS_TOKEN = "progressToken";

  /** Requires a protocol version. */
  public RequestMeta {
    Objects.requireNonNull(protocolVersion, "protocolVersion");
  }

  /**
   * Reads and validates a request's {@code _meta}, which the 2026-07-28 spec requires on every
   * request with a protocol version and client capabilities. A transport must parse every request's
   * {@code _meta} with this before it calls {@code ClewEngine.handle}.
   *
   * @param params the request's {@code params}, or null
   * @throws JsonRpcException.InvalidParams if {@code _meta} or a required field is missing, or the
   *     progress token is neither a string nor an integer
   */
  public static RequestMeta parse(JsonNode params) {
    JsonNode meta = params == null ? null : params.get(META);
    if (meta == null || !meta.isObject()) {
      throw new JsonRpcException.InvalidParams("Missing _meta");
    }
    String version = versionIn(meta);
    if (version == null || version.isBlank()) {
      throw new JsonRpcException.InvalidParams("Missing protocol version");
    }
    if (!(meta.get(CLIENT_CAPABILITIES_KEY) instanceof ObjectNode capabilities)) {
      throw new JsonRpcException.InvalidParams(MISSING_CLIENT_CAPABILITIES);
    }
    JsonNode token = meta.get(PROGRESS_TOKEN);
    if (token != null && !token.isString() && !token.isIntegralNumber()) {
      throw new JsonRpcException.InvalidParams("progressToken must be a string or an integer");
    }
    return new RequestMeta(version, capabilities, token);
  }

  /** Returns the meta of a notification, which carries a protocol version only. */
  public static RequestMeta notification(String protocolVersion) {
    return new RequestMeta(protocolVersion, null, null);
  }

  /**
   * Returns the protocol version in {@code params._meta}, or null if params, {@code _meta} or the
   * version is absent, or the version is not a string.
   */
  public static String protocolVersionOf(JsonNode params) {
    return params == null ? null : versionIn(params.path(META));
  }

  private static String versionIn(JsonNode meta) {
    JsonNode version = meta.get(PROTOCOL_VERSION_KEY);
    return version != null && version.isString() ? version.asString() : null;
  }
}
