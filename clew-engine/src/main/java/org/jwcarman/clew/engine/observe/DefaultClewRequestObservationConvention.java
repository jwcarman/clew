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

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import java.util.List;
import org.jwcarman.clew.engine.NetworkPeer;
import org.jwcarman.clew.engine.ProtocolVersions;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.model.server.ProtocolVersion;

/**
 * The OpenTelemetry MCP semantic-convention names and keys of a request observation.
 *
 * <p>The observation is {@value #NAME}, so a meter handler records the semconv duration metric of
 * that name. Its contextual name, the span name, is {@code {method} {target}} for a tool or prompt,
 * and the method alone otherwise; a method that is not registered is {@code _OTHER}.
 *
 * <p>A low-cardinality key appears only when it applies, so the keys vary by operation, as the
 * conventions have it: a resource read carries no tool, prompt or operation key, and a success no
 * error key. Every value comes from what is registered, never from what the client sent, so a
 * client cannot add a series; even the protocol version is {@link ProtocolVersion#CURRENT} or
 * {@value #OTHER}. The request ID, resource URI, task ID and the counts of an event poll are
 * high-cardinality keys, for spans only.
 *
 * <p>To rename or rekey it, declare a {@code GlobalObservationConvention} of {@link
 * ClewRequestObservationContext}, usually extending this class.
 */
public class DefaultClewRequestObservationConvention
    implements ObservationConvention<ClewRequestObservationContext> {

  /** The observation's name, and the semconv metric's. */
  public static final String NAME = "mcp.server.operation.duration";

  /** {@code mcp.method.name}: a registered method, else {@value #OTHER}. */
  public static final String METHOD_NAME = "mcp.method.name";

  /** {@code gen_ai.tool.name}: the registered tool of a {@code tools/call}, else absent. */
  public static final String TOOL_NAME = "gen_ai.tool.name";

  /** {@code gen_ai.prompt.name}: the registered prompt of a {@code prompts/get}, else absent. */
  public static final String PROMPT_NAME = "gen_ai.prompt.name";

  /**
   * {@code gen_ai.operation.name}: {@value #EXECUTE_TOOL} for a {@code tools/call}, else absent.
   */
  public static final String OPERATION_NAME = "gen_ai.operation.name";

  /**
   * {@code error.type}, only when the operation failed: the JSON-RPC error code when {@link
   * ErrorCodes#isError} counts it, {@value #OTHER} for a tool result with {@code isError} or a
   * request its client left, {@value #TIMEOUT} for one that ran out of time, else the canonical
   * class name of an exception that escaped. A caller error such as an unknown tool has none; its
   * code is {@value #STATUS_CODE}.
   */
  public static final String ERROR_TYPE = "error.type";

  /** {@code error.type} of a request whose transport ran out of time. */
  public static final String TIMEOUT = "timeout";

  /** {@code rpc.status_code}: the JSON-RPC error code, when the response has one. */
  public static final String STATUS_CODE = "rpc.status_code";

  /** {@code network.transport}: {@code tcp} over HTTP, {@code pipe} over stdio. */
  public static final String NETWORK_TRANSPORT = "network.transport";

  /** {@code rpc.system.name}: always {@code jsonrpc}. */
  public static final String RPC_SYSTEM = "rpc.system.name";

  /** {@code network.protocol.name}: {@code http} over HTTP; absent over stdio. */
  public static final String NETWORK_PROTOCOL_NAME = "network.protocol.name";

  /** {@code network.protocol.version}: the HTTP version over HTTP; absent over stdio. */
  public static final String NETWORK_PROTOCOL_VERSION = "network.protocol.version";

  /** {@code jsonrpc.request.id}, high cardinality. */
  public static final String REQUEST_ID = "jsonrpc.request.id";

  /**
   * {@code mcp.protocol.version}: {@link ProtocolVersion#CURRENT} when the client sent a supported
   * version, {@value #OTHER} for any other, absent when it sent none.
   */
  public static final String PROTOCOL_VERSION = "mcp.protocol.version";

  /** {@code mcp.resource.uri}, high cardinality: on spans only. */
  public static final String RESOURCE_URI = "mcp.resource.uri";

  /** {@code clew.task.id}: the short ID of a task the request changed, high cardinality. */
  public static final String TASK_ID = "clew.task.id";

  /**
   * {@code clew.event.name}: the registered event of an {@code events/poll} or {@code
   * events/stream}, else absent.
   */
  public static final String EVENT_NAME = "clew.event.name";

  /** {@code clew.event.served}: how many events a poll gave its client, high cardinality. */
  public static final String EVENT_SERVED = "clew.event.served";

  /**
   * {@code clew.event.skipped}: how many stored events a poll passed over because they no longer
   * read, high cardinality.
   */
  public static final String EVENT_SKIPPED = "clew.event.skipped";

  /** The method of a request whose method is not registered. */
  public static final String OTHER = "_OTHER";

  /** The {@code gen_ai.operation.name} of a {@code tools/call}. */
  public static final String EXECUTE_TOOL = "execute_tool";

  static final String TOOLS_CALL = "tools/call";
  static final String PROMPTS_GET = "prompts/get";
  static final String EVENTS_POLL = "events/poll";
  static final String EVENTS_STREAM = "events/stream";
  static final String COMPLETION_COMPLETE = "completion/complete";

  /**
   * Every low-cardinality key a request observation can carry, in the order the conventions list
   * them. A meter of {@value #NAME} carries a subset.
   */
  public static final List<String> LOW_CARDINALITY_KEYS =
      List.of(
          METHOD_NAME,
          TOOL_NAME,
          PROMPT_NAME,
          OPERATION_NAME,
          EVENT_NAME,
          ERROR_TYPE,
          STATUS_CODE,
          PROTOCOL_VERSION,
          NETWORK_TRANSPORT,
          NETWORK_PROTOCOL_NAME,
          NETWORK_PROTOCOL_VERSION,
          RPC_SYSTEM);

  private static final KeyValue OTHER_VERSION = KeyValue.of(PROTOCOL_VERSION, OTHER);
  private static final KeyValue EXECUTE = KeyValue.of(OPERATION_NAME, EXECUTE_TOOL);
  private static final KeyValue TIMEOUT_ERROR = KeyValue.of(ERROR_TYPE, TIMEOUT);
  private static final KeyValue OTHER_ERROR = KeyValue.of(ERROR_TYPE, OTHER);
  private static final KeyValue TCP =
      KeyValue.of(NETWORK_TRANSPORT, ClewRequestObservationContext.TCP);
  private static final KeyValue PIPE =
      KeyValue.of(NETWORK_TRANSPORT, ClewRequestObservationContext.PIPE);
  private static final KeyValue JSONRPC = KeyValue.of(RPC_SYSTEM, "jsonrpc");
  private static final KeyValue CURRENT_VERSION =
      KeyValue.of(PROTOCOL_VERSION, ProtocolVersion.CURRENT);

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof ClewRequestObservationContext;
  }

  @Override
  public String getContextualName(ClewRequestObservationContext context) {
    String method = context.getMethod();
    if (method == null) {
      return OTHER;
    }
    String target = namedTarget(context);
    return target == null ? method : method + " " + target;
  }

  @Override
  public KeyValues getLowCardinalityKeyValues(ClewRequestObservationContext context) {
    String method = context.getMethod();
    String target = context.getTarget();
    KeyValues values = KeyValues.of(KeyValue.of(METHOD_NAME, method == null ? OTHER : method));
    if (method != null && target != null) {
      values = values.and(targetValues(method, target));
    }
    KeyValue error = errorType(context);
    if (error != null) {
      values = values.and(error);
    }
    if (context.getErrorCode() != null) {
      values = values.and(STATUS_CODE, context.getErrorCode().toString());
    }
    String version = context.getProtocolVersion();
    if (version != null) {
      values = values.and(ProtocolVersions.isSupported(version) ? CURRENT_VERSION : OTHER_VERSION);
    }
    NetworkPeer peer = context.getPeer();
    if (peer != null) {
      values = values.and(NETWORK_PROTOCOL_NAME, peer.protocolName());
      if (peer.protocolVersion() != null) {
        values = values.and(NETWORK_PROTOCOL_VERSION, peer.protocolVersion());
      }
    }
    return values.and(
        ClewRequestObservationContext.PIPE.equals(context.getNetworkTransport()) ? PIPE : TCP,
        JSONRPC);
  }

  @Override
  public KeyValues getHighCardinalityKeyValues(ClewRequestObservationContext context) {
    KeyValues values =
        KeyValues.of(KeyValue.of(REQUEST_ID, String.valueOf(context.getRequestId())));
    if (context.getResourceUri() != null) {
      values = values.and(RESOURCE_URI, context.getResourceUri());
    }
    if (context.getShortTaskId() != null) {
      values = values.and(TASK_ID, context.getShortTaskId());
    }
    if (context.getEventsServed() != null) {
      values =
          values.and(
              EVENT_SERVED, context.getEventsServed().toString(),
              EVENT_SKIPPED, context.getEventsSkipped().toString());
    }
    return values;
  }

  /**
   * The target the span name carries: a tool's or a prompt's name. A resource's URI or template is
   * not one, as the semantic conventions name only tools and prompts.
   */
  private static String namedTarget(ClewRequestObservationContext context) {
    String method = context.getMethod();
    return TOOLS_CALL.equals(method) || isPromptMethod(method) ? context.getTarget() : null;
  }

  /** What names the target of a request, by its method. */
  private static KeyValues targetValues(String method, String target) {
    return switch (method) {
      case TOOLS_CALL -> KeyValues.of(KeyValue.of(TOOL_NAME, target), EXECUTE);
      case PROMPTS_GET, COMPLETION_COMPLETE -> KeyValues.of(PROMPT_NAME, target);
      case EVENTS_POLL, EVENTS_STREAM -> KeyValues.of(EVENT_NAME, target);
      default -> KeyValues.empty();
    };
  }

  /** Whether the method names a prompt: getting one, or completing an argument of one. */
  private static boolean isPromptMethod(String method) {
    return PROMPTS_GET.equals(method) || COMPLETION_COMPLETE.equals(method);
  }

  /**
   * The canonical name of what was thrown, as the conventions have it for an exception: {@code
   * Outer.Inner}, not {@code Outer$Inner}. An anonymous or local class has none, so its binary name
   * stands.
   *
   * @param thrown what was thrown
   * @return its class's name
   */
  public static String errorTypeOf(Throwable thrown) {
    Class<?> type = thrown.getClass();
    String canonical = type.getCanonicalName();
    return canonical == null ? type.getName() : canonical;
  }

  private static KeyValue errorType(ClewRequestObservationContext context) {
    Integer code = context.getErrorCode();
    if (code != null) {
      // A caller error has a status code but is no failure, so it has no error.type.
      return ErrorCodes.isError(code) ? KeyValue.of(ERROR_TYPE, code.toString()) : null;
    }
    if (context.isError()) {
      return OTHER_ERROR;
    }
    if (context.isCancelled()) {
      return context.isTimedOut() ? TIMEOUT_ERROR : OTHER_ERROR;
    }
    // What escaped, or the Error of a request its transport cancelled; the signal that clew
    // itself passes to the observation says nothing the fields above have not.
    Throwable error = context.getError();
    return error == null || error instanceof OperationFailed
        ? null
        : KeyValue.of(ERROR_TYPE, errorTypeOf(error));
  }
}
