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
package org.jwcarman.clew.benchmarks;

import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import tools.jackson.databind.JsonNode;

/**
 * One request's whole trip below the HTTP layer, as {@code ClewHttpController} makes it: parse the
 * request bytes, build the request context from the request's {@code _meta}, hand it to {@code
 * ClewEngine.handle}, which stamps the server info on the response, and encode the response to
 * bytes with the wire codec. Only what a real request does not build per call is prepared up front:
 * the engine, the request bytes and the reusable sink.
 *
 * <p>Left out, as small and constant costs of the HTTP layer: resolving the caller's identity (the
 * caller is given), reading the {@code Mcp-Param-*} headers and validating the headers against the
 * body.
 */
final class Exchange {

  private final ClewEngine engine;
  private final JsonRpcCodec codec = Fixtures.codec();
  private final CapturingSink sink = new CapturingSink();
  private final byte[] request;
  private final ClewIdentity caller;

  Exchange(ClewEngine engine, byte[] request) {
    this(engine, request, ClewIdentity.ANONYMOUS);
  }

  /** As the plain constructor, for a request made by {@code caller}. */
  Exchange(ClewEngine engine, byte[] request, ClewIdentity caller) {
    this.engine = engine;
    this.request = request;
    this.caller = caller;
  }

  /** Runs the request once and returns the response as it would go on the wire. */
  byte[] run() {
    JsonRpcMessage message = codec.parse(codec.readTree(request));
    if (!(message instanceof JsonRpcRequest r)) {
      throw new IllegalStateException("The benchmarked message is not a request");
    }
    engine.handle(
        message, RequestContext.of(RequestMeta.parse(r.params())).withIdentity(caller), sink);
    JsonRpcResponse response = sink.take();
    if (response == null) {
      throw new IllegalStateException("The engine sent no response");
    }
    return Fixtures.wire().writeValueAsBytes(codec.write(response));
  }

  /**
   * Fails unless the response is a result that is not a tool error, so a broken fixture stops the
   * run instead of timing an error path.
   *
   * @return the response's {@code result}
   */
  JsonNode requireResult() {
    JsonNode body = Fixtures.wire().readTree(run());
    JsonNode result = body.get("result");
    if (result == null) {
      throw new IllegalStateException("The first request did not return a result: " + body);
    }
    if (result.path("isError").asBoolean(false)) {
      throw new IllegalStateException("The first request returned a tool error: " + result);
    }
    return result;
  }

  /**
   * Fails unless the response is a tool result whose {@code structuredContent} has {@code field}
   * equal to {@code expected}.
   */
  void requireStructured(String field, String expected) {
    String actual = requireResult().path("structuredContent").path(field).asString();
    if (!expected.equals(actual)) {
      throw new IllegalStateException(
          "Expected " + field + " '" + expected + "' but got '" + actual + "'");
    }
  }

  /** Fails unless the response is a tool result whose first text content is {@code expected}. */
  void requireText(String expected) {
    String text = requireResult().path("content").path(0).path("text").asString();
    if (!expected.equals(text)) {
      throw new IllegalStateException(
          "Expected the text '" + expected + "' but got '" + text + "'");
    }
  }

  /** Fails unless the response lists exactly {@code count} tools. */
  void requireTools(int count) {
    int actual = requireResult().path("tools").size();
    if (actual != count) {
      throw new IllegalStateException("Expected " + count + " tools but got " + actual);
    }
  }
}
