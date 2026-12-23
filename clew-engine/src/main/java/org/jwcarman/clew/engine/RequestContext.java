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

import java.time.Instant;
import java.util.Map;
import org.jwcarman.clew.api.ClewIdentity;
import tools.jackson.databind.JsonNode;

/**
 * Per-request facts the transport hands to the engine: the request's {@code _meta}, the caller's
 * identity, the {@code Mcp-Param-*} header values and transport-owned attributes.
 *
 * @param meta the validated {@code _meta}, or null if the transport did not parse one (the engine
 *     then rejects a request with -32602)
 * @param identity the caller's identity; null is treated as {@link ClewIdentity#ANONYMOUS}
 * @param paramHeaders the raw {@code Mcp-Param-*} header values, still encoded, keyed by the header
 *     name's suffix after {@code Mcp-Param-} in lower case (header names ignore case); null is
 *     treated as empty, and the map is copied defensively
 * @param attributes transport-private attributes; null is treated as empty, and the map is copied
 *     defensively (so it must not contain null values)
 * @param carriesHeaders whether the transport carries HTTP headers at all. {@code Mcp-Param-*}
 *     headers (SEP-2243) are an HTTP mechanism: when this is false, as over stdio, a tool's header
 *     requirements are not enforced. True for every context but one made by {@link
 *     #withoutHeaders()}
 * @param peer the network peer the request came from; null if the transport has none, as stdio has
 *     not
 * @param requestId the JSON-RPC id of the request, as the client sent it; the engine sets it before
 *     it calls a handler, and it is null until then
 * @param credentialExpiry when the credential that the caller was authenticated with expires; null
 *     if it does not, or if that is not known. An event stream ends by then
 */
public record RequestContext(
    RequestMeta meta,
    ClewIdentity identity,
    Map<String, String> paramHeaders,
    Map<String, Object> attributes,
    boolean carriesHeaders,
    NetworkPeer peer,
    JsonNode requestId,
    Instant credentialExpiry) {

  /** Defensively copies the maps, and reads a null identity as anonymous. */
  public RequestContext {
    identity = identity == null ? ClewIdentity.ANONYMOUS : identity;
    paramHeaders = paramHeaders == null ? Map.of() : Map.copyOf(paramHeaders);
    attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
  }

  /** Creates a context for a transport that carries headers. */
  public RequestContext(
      RequestMeta meta,
      ClewIdentity identity,
      Map<String, String> paramHeaders,
      Map<String, Object> attributes) {
    this(meta, identity, paramHeaders, attributes, true, null, null, null);
  }

  /**
   * Creates a context with no network peer.
   *
   * @param meta the validated {@code _meta}, or null
   * @param identity the caller's identity; null is treated as anonymous
   * @param paramHeaders the raw {@code Mcp-Param-*} header values; null is treated as empty
   * @param attributes transport-private attributes; null is treated as empty
   * @param carriesHeaders whether the transport carries HTTP headers
   */
  public RequestContext(
      RequestMeta meta,
      ClewIdentity identity,
      Map<String, String> paramHeaders,
      Map<String, Object> attributes,
      boolean carriesHeaders) {
    this(meta, identity, paramHeaders, attributes, carriesHeaders, null, null, null);
  }

  /** Returns an unauthenticated context with no headers or attributes. */
  public static RequestContext of(RequestMeta meta) {
    return new RequestContext(meta, ClewIdentity.ANONYMOUS, Map.of(), Map.of());
  }

  /**
   * Returns the caller's ownership key, {@link ClewIdentity#key()}: what task ownership and replay
   * tokens compare. Null when anonymous.
   */
  public String principal() {
    return identity.key();
  }

  /** Returns a copy with the given identity; null means anonymous. */
  public RequestContext withIdentity(ClewIdentity identity) {
    return new RequestContext(
        meta,
        identity,
        paramHeaders,
        attributes,
        carriesHeaders,
        peer,
        requestId,
        credentialExpiry);
  }

  /**
   * Returns a copy with the given {@code Mcp-Param-*} header values. It keeps {@link
   * #carriesHeaders()}, so on a copy made by {@link #withoutHeaders()} the values are never
   * checked.
   */
  public RequestContext withParamHeaders(Map<String, String> paramHeaders) {
    return new RequestContext(
        meta,
        identity,
        paramHeaders,
        attributes,
        carriesHeaders,
        peer,
        requestId,
        credentialExpiry);
  }

  /**
   * Returns a copy for a transport that carries no headers, such as stdio: it has no {@code
   * Mcp-Param-*} values, and header requirements are not enforced for it.
   */
  public RequestContext withoutHeaders() {
    return new RequestContext(
        meta, identity, Map.of(), attributes, false, peer, requestId, credentialExpiry);
  }

  /**
   * Returns a copy with the network peer the request came from.
   *
   * @param peer the peer; null for none
   * @return the copy
   */
  public RequestContext withPeer(NetworkPeer peer) {
    return new RequestContext(
        meta,
        identity,
        paramHeaders,
        attributes,
        carriesHeaders,
        peer,
        requestId,
        credentialExpiry);
  }

  /** Returns a copy with the JSON-RPC id of the request. */
  public RequestContext withRequestId(JsonNode requestId) {
    return new RequestContext(
        meta,
        identity,
        paramHeaders,
        attributes,
        carriesHeaders,
        peer,
        requestId,
        credentialExpiry);
  }

  /**
   * Returns a copy with the time the caller's credential expires.
   *
   * @param credentialExpiry the time; null for none, or none that is known
   * @return the copy
   */
  public RequestContext withCredentialExpiry(Instant credentialExpiry) {
    return new RequestContext(
        meta,
        identity,
        paramHeaders,
        attributes,
        carriesHeaders,
        peer,
        requestId,
        credentialExpiry);
  }

  /** Returns the protocol version declared for this request, or null if there is no meta. */
  public String protocolVersion() {
    return meta == null ? null : meta.protocolVersion();
  }
}
