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
package org.jwcarman.clew.engine.observe;

import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.ReceiverContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.NetworkPeer;
import tools.jackson.databind.JsonNode;

/**
 * One MCP request, as the engine observes it: a SERVER receiver context whose carrier is the
 * request's {@code _meta}, so a tracing handler reads the client's {@code traceparent}, {@code
 * tracestate} and {@code baggage} there, over any transport.
 *
 * <p>Every client-sent string it holds is sanitised: the method and target are registered names
 * only (null otherwise), and the request ID, protocol version and resource URI have their control
 * characters stripped and are capped. The handler sets the target, and the task the request
 * changed, by its short ID only, while it runs.
 */
public final class ClewRequestObservationContext extends ReceiverContext<JsonNode> {

  /** {@code network.transport} for a transport that carries HTTP headers. */
  public static final String TCP = "tcp";

  /** {@code network.transport} for a transport that does not, such as stdio. */
  public static final String PIPE = "pipe";

  private final String method;
  private final String resourceUri;
  private final String requestId;
  private final String protocolVersion;
  private final ClewIdentity identity;
  private final String networkTransport;
  private final NetworkPeer peer;
  private boolean responded;
  private Integer errorCode;
  private boolean isError;
  private boolean cancelled;
  private boolean timedOut;
  private String target;
  private String shortTaskId;
  private Integer eventsServed;
  private Integer eventsSkipped;

  /**
   * What a request is for, sanitised: the registered method and the resource URI.
   *
   * @param method the method, if registered; null otherwise
   * @param resourceUri the sanitised URI a {@code resources/read} asked for; null for none
   */
  public record Subject(String method, String resourceUri) {}

  /**
   * Creates the context of one request.
   *
   * @param meta the request's {@code _meta}, the carrier of its trace context; null for none
   * @param subject what the request is for
   * @param requestId the sanitised request ID
   * @param protocolVersion the sanitised protocol version; null for none
   * @param identity the caller
   * @param networkTransport {@link #TCP} or {@link #PIPE}
   */
  public ClewRequestObservationContext(
      JsonNode meta,
      Subject subject,
      String requestId,
      String protocolVersion,
      ClewIdentity identity,
      String networkTransport) {
    this(meta, subject, requestId, protocolVersion, identity, networkTransport, null);
  }

  /**
   * Creates the context of one request.
   *
   * @param meta the request's {@code _meta}, the carrier of its trace context; null for none
   * @param subject what the request is for
   * @param requestId the sanitised request ID
   * @param protocolVersion the sanitised protocol version; null for none
   * @param identity the caller
   * @param networkTransport {@link #TCP} or {@link #PIPE}
   * @param peer the network peer; null for none, as over stdio. It carries the client's address
   *     only if the engine was told to record it
   */
  public ClewRequestObservationContext(
      JsonNode meta,
      Subject subject,
      String requestId,
      String protocolVersion,
      ClewIdentity identity,
      String networkTransport,
      NetworkPeer peer) {
    super(ClewRequestObservationContext::metaValue, Kind.SERVER);
    setCarrier(meta);
    this.method = subject.method();
    this.resourceUri = subject.resourceUri();
    this.requestId = requestId;
    this.protocolVersion = protocolVersion;
    this.identity = identity;
    this.networkTransport = networkTransport;
    this.peer = peer;
  }

  /** The string at {@code key} in the {@code _meta}, or null if absent or not a string. */
  private static String metaValue(JsonNode meta, String key) {
    JsonNode value = meta == null ? null : meta.get(key);
    return value != null && value.isString() ? value.asString() : null;
  }

  /** The method, if it is registered; null for any other. */
  public String getMethod() {
    return method;
  }

  /**
   * The registered target the request names: a tool, prompt or event name, or the URI or URI
   * template of the resource that reads the URI; null for none, or one that is not registered. The
   * handler sets it once it finds the registered entry, so it is null until then.
   */
  public String getTarget() {
    return target;
  }

  /**
   * Records the registered target the request names. Only a registered name, never what the client
   * sent.
   */
  public void setTarget(String target) {
    this.target = target;
  }

  /** The sanitised URI of a {@code resources/read}; null for any other request. */
  public String getResourceUri() {
    return resourceUri;
  }

  /** The sanitised JSON-RPC request ID, at most 64 characters. */
  public String getRequestId() {
    return requestId;
  }

  /** The sanitised protocol version the client declared; null for none. */
  public String getProtocolVersion() {
    return protocolVersion;
  }

  /** The caller. */
  public ClewIdentity getIdentity() {
    return identity;
  }

  /** {@link #TCP} or {@link #PIPE}. */
  public String getNetworkTransport() {
    return networkTransport;
  }

  /**
   * The network peer, for the protocol keys and, where it is recorded, the client's address; null
   * over stdio.
   */
  public NetworkPeer getPeer() {
    return peer;
  }

  /**
   * Whether a final response was sent. False when the request was cancelled by its transport (a
   * disconnect or a timeout): the handler may have run, in part or in full, but the client was told
   * nothing.
   */
  public boolean isResponded() {
    return responded;
  }

  /** Records that a final response was sent. */
  public void setResponded(boolean responded) {
    this.responded = responded;
  }

  /** The JSON-RPC error code of the response; null for a result, or no response. */
  public Integer getErrorCode() {
    return errorCode;
  }

  /** Records the JSON-RPC error code of the response. */
  public void setErrorCode(Integer errorCode) {
    this.errorCode = errorCode;
  }

  /** Whether the response is a tool result with {@code isError: true}. */
  public boolean isError() {
    return isError;
  }

  /** Records whether the response is a tool result with {@code isError: true}. */
  public void setError(boolean isError) {
    this.isError = isError;
  }

  /**
   * Whether the transport cancelled the request, so that it got no response: its client went away,
   * or it ran out of time.
   */
  public boolean isCancelled() {
    return cancelled;
  }

  /** Whether the transport cancelled the request because it ran out of time. */
  public boolean isTimedOut() {
    return timedOut;
  }

  /**
   * Records that the transport cancelled the request.
   *
   * @param timedOut true if it ran out of time, false if its client went away
   */
  public void setCancelled(boolean timedOut) {
    this.cancelled = true;
    this.timedOut = timedOut;
  }

  /** How many events a poll gave its client; null for any other request, or a poll that failed. */
  public Integer getEventsServed() {
    return eventsServed;
  }

  /**
   * How many stored events a poll passed over because they no longer read; null for any other
   * request, or a poll that failed.
   */
  public Integer getEventsSkipped() {
    return eventsSkipped;
  }

  /** Records what a poll of an event gave. */
  public void setEventsPolled(int served, int skipped) {
    this.eventsServed = served;
    this.eventsSkipped = skipped;
  }

  /** The short ID of the task this request changed; null if it changed none. */
  public String getShortTaskId() {
    return shortTaskId;
  }

  /**
   * Records that this request changed a task, where the store's guard held.
   *
   * @param shortTaskId the task's short ID, never its whole ID
   */
  public void setShortTaskId(String shortTaskId) {
    this.shortTaskId = shortTaskId;
  }
}
