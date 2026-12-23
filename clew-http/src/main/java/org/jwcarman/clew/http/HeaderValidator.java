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

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.ParamHeaders;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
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
 * must equal {@code params.name} on {@code tools/call}, {@code prompts/get}, {@code events/poll},
 * {@code events/stream}, {@code events/subscribe} and {@code events/unsubscribe}, {@code
 * params.uri} on {@code resources/read}, and {@code params.taskId} on {@code tasks/get}, {@code
 * tasks/update} and {@code tasks/cancel}, after decoding a {@code =?base64?...?=} value (SEP-2243);
 * it is ignored on every other method.
 *
 * <p>{@code Mcp-Param-*} headers are collected here and checked against the tool's arguments by the
 * engine, which knows which arguments they mirror. Any of these routing headers sent more than once
 * is rejected, on any method, since a router and clew could then read different values.
 */
final class HeaderValidator {

  static final String PROTOCOL_VERSION_HEADER = "MCP-Protocol-Version";
  static final String METHOD_HEADER = "Mcp-Method";
  static final String NAME_HEADER = "Mcp-Name";

  private static final String TASK_ID = "taskId";

  /**
   * The methods whose {@code Mcp-Name} header mirrors a body field, and that field. The {@code
   * tasks/*} entries carry the task id, as SEP-2663 requires.
   */
  private static final Map<String, String> NAMED_METHODS =
      Map.of(
          "tools/call",
          "name",
          "prompts/get",
          "name",
          "resources/read",
          "uri",
          "tasks/get",
          TASK_ID,
          "tasks/update",
          TASK_ID,
          "tasks/cancel",
          TASK_ID,
          "events/poll",
          "name",
          "events/stream",
          "name",
          "events/subscribe",
          "name",
          "events/unsubscribe",
          "name");

  /**
   * Validates the headers against the message.
   *
   * @throws JsonRpcException.ProtocolError with code -32020 if a header is missing, sent more than
   *     once or disagrees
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
    validateProtocolVersion(headers, params);
    String headerMethod = single(headers, METHOD_HEADER, METHOD_HEADER);
    String nameHeader = single(headers, NAME_HEADER, NAME_HEADER);
    if (!Objects.equals(headerMethod, method)) {
      throw mismatch(METHOD_HEADER + " header is missing or does not match the body's method");
    }
    String field = NAMED_METHODS.get(method);
    if (field != null) {
      validateName(nameHeader, params, field);
    }
  }

  /** Requires the protocol version header, agreeing with the body's version if it has one. */
  private static void validateProtocolVersion(HttpHeaders headers, JsonNode params) {
    String headerVersion = single(headers, PROTOCOL_VERSION_HEADER, PROTOCOL_VERSION_HEADER);
    if (headerVersion == null) {
      throw mismatch(PROTOCOL_VERSION_HEADER + " header is required");
    }
    String bodyVersion = RequestMeta.protocolVersionOf(params);
    if (bodyVersion != null && !bodyVersion.equals(headerVersion)) {
      throw mismatch(PROTOCOL_VERSION_HEADER + " header does not match the body's protocolVersion");
    }
  }

  /** Requires {@code nameHeader}, decoded, to equal the string {@code params.field}. */
  private static void validateName(String nameHeader, JsonNode params, String field) {
    JsonNode name = params == null ? null : params.get(field);
    String expected = name != null && name.isString() ? name.asString() : null;
    Optional<String> decoded =
        nameHeader == null ? Optional.empty() : ParamHeaders.decode(nameHeader);
    if (expected == null || !decoded.map(expected::equals).orElse(false)) {
      throw mismatch(NAME_HEADER + " header is missing or does not match params." + field);
    }
  }

  /**
   * Returns the {@code Mcp-Param-*} header values, still encoded, keyed by the lower-cased suffix
   * after {@code Mcp-Param-}; a header with nothing after the prefix is ignored.
   *
   * @throws JsonRpcException.ProtocolError with code -32020 if one is sent more than once, since a
   *     router and clew could then read different values
   */
  Map<String, String> paramHeaders(HttpHeaders headers) {
    Map<String, String> values = new HashMap<>();
    int prefix = ParamHeaders.PREFIX.length();
    for (String name : headers.headerNames()) {
      if (name.length() > prefix && name.regionMatches(true, 0, ParamHeaders.PREFIX, 0, prefix)) {
        String suffix = name.substring(prefix);
        String value = single(headers, name, ParamHeaders.PREFIX + LogSafe.clientString(suffix));
        values.put(suffix.toLowerCase(Locale.ROOT), value);
      }
    }
    return values;
  }

  /**
   * Returns the one value of header {@code name}, or null if it is absent.
   *
   * @param shown how the header is named in the error, already safe to echo
   * @throws JsonRpcException.ProtocolError with code -32020 if it is sent more than once
   */
  private static String single(HttpHeaders headers, String name, String shown) {
    List<String> sent = headers.get(name);
    if (sent == null || sent.isEmpty()) {
      return null;
    }
    if (sent.size() != 1) {
      throw mismatch(shown + " header must be sent once");
    }
    return sent.getFirst();
  }

  private static JsonRpcException.ProtocolError mismatch(String message) {
    return new JsonRpcException.ProtocolError(ErrorCodes.HEADER_MISMATCH, message);
  }
}
