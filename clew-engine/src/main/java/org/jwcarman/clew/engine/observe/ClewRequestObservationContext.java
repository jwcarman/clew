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
import java.time.Instant;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;

/**
 * One MCP request, as the engine observes it: a SERVER receiver context whose carrier is the
 * request's {@code _meta}, so a tracing handler reads the client's {@code traceparent}, {@code
 * tracestate} and {@code baggage} there, over any transport.
 *
 * <p>Every client-sent string it holds is sanitised: the method and target are registered names
 * only (null otherwise), and the request ID, protocol version and resource URI have their control
 * characters stripped and are capped. The task change, set by the request that made it, names the
 * task by its short ID only.
 */
public final class ClewRequestObservationContext extends ReceiverContext<JsonNode> {

  /** {@code network.transport} for a transport that carries HTTP headers. */
  public static final String TCP = "tcp";

  /** {@code network.transport} for a transport that does not, such as stdio. */
  public static final String PIPE = "pipe";

  private final String method;
  private final String target;
  private final String resourceUri;
  private final String requestId;
  private final String protocolVersion;
  private final ClewIdentity identity;
  private final String networkTransport;
  private boolean responded;
  private Integer errorCode;
  private boolean isError;
  private String shortTaskId;
  private String taskToolName;
  private TaskState taskState;
  private Instant taskChangedAt;

  /**
   * What a request is for, sanitised: the registered method, the registered target and the resource
   * URI.
   *
   * @param method the method, if registered; null otherwise
   * @param target the registered tool or prompt name, or resource URI or template, the request
   *     names; null for none
   * @param resourceUri the sanitised URI a {@code resources/read} asked for; null for none
   */
  public record Subject(String method, String target, String resourceUri) {}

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
    super(ClewRequestObservationContext::metaValue, Kind.SERVER);
    setCarrier(meta);
    this.method = subject.method();
    this.target = subject.target();
    this.resourceUri = subject.resourceUri();
    this.requestId = requestId;
    this.protocolVersion = protocolVersion;
    this.identity = identity;
    this.networkTransport = networkTransport;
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
   * The registered target the request names: a tool or prompt name, or the URI or URI template of
   * the resource that reads the URI; null for none, or one that is not registered.
   */
  public String getTarget() {
    return target;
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
   * Whether a final response was sent. False when the request was cancelled, by the client or by
   * the transport (a disconnect), or when an {@code Error} escaped the engine: the handler may have
   * run, in part or in full, but the client was told nothing.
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

  /** The short ID of the task this request changed; null if it changed none. */
  public String getShortTaskId() {
    return shortTaskId;
  }

  /** The tool of the task this request changed; null if it changed none. */
  public String getTaskToolName() {
    return taskToolName;
  }

  /**
   * When this request moved its task, which is earlier than the request's end: the task's own
   * rounds may run, and be reported, before the request ends. Null if it changed none.
   */
  public Instant getTaskChangedAt() {
    return taskChangedAt;
  }

  /** The state this request moved its task to; null if it changed none. */
  public TaskState getTaskState() {
    return taskState;
  }

  /**
   * Records that this request moved a task to {@code state}, where the store's guard held.
   *
   * @param shortTaskId the task's short ID, never its whole ID
   * @param toolName the task's tool, which a {@code tasks/*} request does not name itself
   * @param state the state the task is in now
   */
  public void setTaskChange(String shortTaskId, String toolName, TaskState state) {
    this.shortTaskId = shortTaskId;
    this.taskToolName = toolName;
    this.taskState = state;
    this.taskChangedAt = Instant.now();
  }
}
