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
package org.jwcarman.clew.engine.jsonrpc;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Converts between {@link JsonNode} bodies and JSON-RPC 2.0 messages; never binds params. */
public final class JsonRpcCodec {

  private static final String VERSION = "2.0";

  private final ObjectMapper mapper;
  private final ObjectReader strictReader;

  /**
   * Returns a new mapper configured as clew's wire mapper: the one mapper that writes the MCP wire
   * and the identity a task carries, never the application's.
   *
   * @return a new wire mapper
   */
  public static JsonMapper wireMapper() {
    return JsonMapper.builder().build();
  }

  /** Creates a codec that builds output nodes with the given mapper. */
  public JsonRpcCodec(ObjectMapper mapper) {
    this.mapper = mapper;
    this.strictReader =
        mapper
            .readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
  }

  /**
   * Reads raw bytes into a tree, for transports that receive unparsed bodies.
   *
   * @throws JsonRpcException.ParseError if the bytes are not JSON
   */
  public JsonNode readTree(byte[] bytes) {
    try {
      var node = strictReader.readTree(bytes);
      if (node == null || node.isMissingNode()) {
        throw new JsonRpcException.ParseError("Parse error");
      }
      return node;
    } catch (JacksonException _) {
      throw new JsonRpcException.ParseError("Parse error");
    }
  }

  /**
   * Parses a request or notification from an already-parsed body.
   *
   * @throws JsonRpcException.InvalidRequest if the body is not a single valid request or
   *     notification
   */
  public JsonRpcMessage parse(JsonNode body) {
    if (!body.isObject()) {
      throw new JsonRpcException.InvalidRequest("Request body must be a JSON object");
    }
    var version = body.get("jsonrpc");
    if (version == null || !version.isString() || !VERSION.equals(version.asString())) {
      throw new JsonRpcException.InvalidRequest("jsonrpc must be \"2.0\"");
    }
    var method = body.get("method");
    if (method == null) {
      var message =
          body.has("result") || body.has("error")
              ? "Responses are not accepted by this server"
              : "method is required";
      throw new JsonRpcException.InvalidRequest(message);
    }
    if (!method.isString()) {
      throw new JsonRpcException.InvalidRequest("method must be a string");
    }
    var params = body.get("params");
    if (params != null && !params.isObject()) {
      throw new JsonRpcException.InvalidRequest("params must be an object");
    }
    if (!body.has("id")) {
      return new JsonRpcNotification(method.asString(), params);
    }
    var id = body.get("id");
    if (!id.isString() && !id.isNumber()) {
      throw new JsonRpcException.InvalidRequest("id must be a string or a number");
    }
    return new JsonRpcRequest(id, method.asString(), params);
  }

  /**
   * Serializes a response. A null id (a request too malformed to have one) is omitted, as the MCP
   * schema requires: its {@code RequestId} is a string or an integer, never null.
   */
  public JsonNode write(JsonRpcResponse response) {
    var out = envelope();
    switch (response) {
      case JsonRpcResult(var id, var result) -> {
        putId(out, id);
        out.set("result", result == null ? mapper.nullNode() : result);
      }
      case JsonRpcError(var id, var code, var message, var data) -> {
        putId(out, id);
        var error = out.putObject("error");
        error.put("code", code);
        error.put("message", message);
        if (data != null) {
          error.set("data", data);
        }
      }
    }
    return out;
  }

  /** Serializes a notification; null params are omitted. */
  public JsonNode write(JsonRpcNotification notification) {
    var out = envelope();
    out.put("method", notification.method());
    if (notification.params() != null) {
      out.set("params", notification.params());
    }
    return out;
  }

  private ObjectNode envelope() {
    var out = mapper.createObjectNode();
    out.put("jsonrpc", VERSION);
    return out;
  }

  private static void putId(ObjectNode out, JsonNode id) {
    if (id != null) {
      out.set("id", id);
    }
  }
}
