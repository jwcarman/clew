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
package org.jwcarman.clew.http;

import java.util.Objects;
import org.jwcarman.clew.engine.jsonrpc.ClewException;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;

/**
 * Checks that the standard MCP headers agree with the JSON-RPC body.
 *
 * <p>{@code MCP-Protocol-Version} must be present and, when the body's {@code _meta} names a
 * version, equal to it. {@code Mcp-Method} must equal the body's {@code method}. {@code Mcp-Name}
 * must equal {@code params.name} on {@code tools/call}; M1 has no other method that needs it, so it
 * is ignored elsewhere.
 */
final class HeaderValidator {

  static final String PROTOCOL_VERSION_HEADER = "MCP-Protocol-Version";
  static final String METHOD_HEADER = "Mcp-Method";
  static final String NAME_HEADER = "Mcp-Name";
  private static final String META_VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
  private static final String TOOLS_CALL = "tools/call";

  /**
   * Validates the headers against the message.
   *
   * @throws ClewException.ProtocolError with code -32020 if a header is missing or disagrees
   */
  void validate(HttpHeaders headers, JsonRpcMessage message) {
    String method;
    JsonNode params;
    switch (message) {
      case JsonRpcRequest r -> {
        method = r.method();
        params = r.params();
      }
      case JsonRpcNotification n -> {
        method = n.method();
        params = n.params();
      }
      case JsonRpcResponse _ ->
          throw new IllegalArgumentException("A server does not accept JSON-RPC responses");
    }
    String headerVersion = headers.getFirst(PROTOCOL_VERSION_HEADER);
    if (headerVersion == null) {
      throw mismatch(PROTOCOL_VERSION_HEADER + " header is required");
    }
    String bodyVersion = bodyProtocolVersion(message);
    if (bodyVersion != null && !bodyVersion.equals(headerVersion)) {
      throw mismatch(PROTOCOL_VERSION_HEADER + " header does not match the body's protocolVersion");
    }
    if (!Objects.equals(headers.getFirst(METHOD_HEADER), method)) {
      throw mismatch(METHOD_HEADER + " header is missing or does not match the body's method");
    }
    if (TOOLS_CALL.equals(method)) {
      JsonNode name = params == null ? null : params.get("name");
      String expected = name != null && name.isString() ? name.asString() : null;
      if (expected == null || !expected.equals(headers.getFirst(NAME_HEADER))) {
        throw mismatch(NAME_HEADER + " header is missing or does not match the tool name");
      }
    }
  }

  /** Returns the protocol version in the body's {@code _meta}, or null if it has none. */
  static String bodyProtocolVersion(JsonRpcMessage message) {
    JsonNode params =
        switch (message) {
          case JsonRpcRequest r -> r.params();
          case JsonRpcNotification n -> n.params();
          case JsonRpcResponse _ -> null;
        };
    JsonNode version = params == null ? null : params.path("_meta").get(META_VERSION_KEY);
    return version != null && version.isString() ? version.asString() : null;
  }

  private static ClewException.ProtocolError mismatch(String message) {
    return new ClewException.ProtocolError(ErrorCodes.HEADER_MISMATCH, message);
  }
}
