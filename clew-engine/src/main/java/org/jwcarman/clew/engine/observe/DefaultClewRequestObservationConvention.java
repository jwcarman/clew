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

/**
 * The OpenTelemetry MCP semantic-convention names and keys of a request observation.
 *
 * <p>The observation is {@value #NAME}, so a meter handler records the semconv duration metric of
 * that name. Its contextual name, the span name, is {@code {method} {target}} for a tool or prompt,
 * and the method alone otherwise; a method that is not registered is {@code _OTHER}.
 *
 * <p>Every low-cardinality key is always present, with {@code none} where it does not apply, so
 * every meter of the name has the same tag keys; and every value comes from what is registered,
 * never from what the client sent, so a client cannot add a series. The request ID, protocol
 * version, resource URI and task ID are high-cardinality keys, for spans only.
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

  /** {@code gen_ai.tool.name}: the registered tool of a {@code tools/call}, else none. */
  public static final String TOOL_NAME = "gen_ai.tool.name";

  /** {@code gen_ai.prompt.name}: the registered prompt of a {@code prompts/get}, else none. */
  public static final String PROMPT_NAME = "gen_ai.prompt.name";

  /** {@code gen_ai.operation.name}: {@value #EXECUTE_TOOL} for a {@code tools/call}, else none. */
  public static final String OPERATION_NAME = "gen_ai.operation.name";

  /**
   * {@code error.type}: the JSON-RPC error code, {@value #TOOL_ERROR}, the class of an {@link
   * Error} thrown by a request its transport cancelled, which got no response, else none.
   */
  public static final String ERROR_TYPE = "error.type";

  /** {@code rpc.response.status_code}: the JSON-RPC error code, else none. */
  public static final String STATUS_CODE = "rpc.response.status_code";

  /** {@code network.transport}: {@code tcp} over HTTP, {@code pipe} over stdio. */
  public static final String NETWORK_TRANSPORT = "network.transport";

  /** {@code rpc.system.name}: always {@code jsonrpc}. */
  public static final String RPC_SYSTEM = "rpc.system.name";

  /** {@code jsonrpc.protocol.version}: always {@code 2.0}. */
  public static final String JSONRPC_VERSION = "jsonrpc.protocol.version";

  /** {@code jsonrpc.request.id}, high cardinality. */
  public static final String REQUEST_ID = "jsonrpc.request.id";

  /** {@code mcp.protocol.version}, high cardinality: the client sends it. */
  public static final String PROTOCOL_VERSION = "mcp.protocol.version";

  /** {@code mcp.resource.uri}, high cardinality: on spans only. */
  public static final String RESOURCE_URI = "mcp.resource.uri";

  /** {@code clew.task.id}: the short ID of a task the request changed, high cardinality. */
  public static final String TASK_ID = "clew.task.id";

  /** The value of a key that does not apply. */
  public static final String NONE = "none";

  /** The method of a request whose method is not registered. */
  public static final String OTHER = "_OTHER";

  /** The {@code gen_ai.operation.name} of a {@code tools/call}. */
  public static final String EXECUTE_TOOL = "execute_tool";

  /** The {@code error.type} of a tool result with {@code isError: true}. */
  public static final String TOOL_ERROR = "tool_error";

  static final String TOOLS_CALL = "tools/call";
  static final String PROMPTS_GET = "prompts/get";

  private static final KeyValue OTHER_METHOD = KeyValue.of(METHOD_NAME, OTHER);
  private static final KeyValue NO_TOOL = KeyValue.of(TOOL_NAME, NONE);
  private static final KeyValue NO_PROMPT = KeyValue.of(PROMPT_NAME, NONE);
  private static final KeyValue EXECUTE = KeyValue.of(OPERATION_NAME, EXECUTE_TOOL);
  private static final KeyValue NO_OPERATION = KeyValue.of(OPERATION_NAME, NONE);
  private static final KeyValue NO_ERROR = KeyValue.of(ERROR_TYPE, NONE);
  private static final KeyValue TOOL_ERROR_TYPE = KeyValue.of(ERROR_TYPE, TOOL_ERROR);
  private static final KeyValue NO_STATUS = KeyValue.of(STATUS_CODE, NONE);
  private static final KeyValue TCP =
      KeyValue.of(NETWORK_TRANSPORT, ClewRequestObservationContext.TCP);
  private static final KeyValue PIPE =
      KeyValue.of(NETWORK_TRANSPORT, ClewRequestObservationContext.PIPE);
  private static final KeyValue JSONRPC = KeyValue.of(RPC_SYSTEM, "jsonrpc");
  private static final KeyValue VERSION_2 = KeyValue.of(JSONRPC_VERSION, "2.0");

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
    String tool = TOOLS_CALL.equals(method) ? context.getTarget() : null;
    String prompt = PROMPTS_GET.equals(method) ? context.getTarget() : null;
    Integer code = context.getErrorCode();
    return KeyValues.of(
        method == null ? OTHER_METHOD : KeyValue.of(METHOD_NAME, method),
        tool == null ? NO_TOOL : KeyValue.of(TOOL_NAME, tool),
        prompt == null ? NO_PROMPT : KeyValue.of(PROMPT_NAME, prompt),
        TOOLS_CALL.equals(method) ? EXECUTE : NO_OPERATION,
        errorType(context, code),
        code == null ? NO_STATUS : KeyValue.of(STATUS_CODE, code.toString()),
        ClewRequestObservationContext.PIPE.equals(context.getNetworkTransport()) ? PIPE : TCP,
        JSONRPC,
        VERSION_2);
  }

  @Override
  public KeyValues getHighCardinalityKeyValues(ClewRequestObservationContext context) {
    KeyValues values =
        KeyValues.of(KeyValue.of(REQUEST_ID, String.valueOf(context.getRequestId())));
    if (context.getProtocolVersion() != null) {
      values = values.and(PROTOCOL_VERSION, context.getProtocolVersion());
    }
    if (context.getResourceUri() != null) {
      values = values.and(RESOURCE_URI, context.getResourceUri());
    }
    if (context.getShortTaskId() != null) {
      values = values.and(TASK_ID, context.getShortTaskId());
    }
    return values;
  }

  /**
   * The target the span name carries: a tool's or a prompt's name. A resource's URI or template is
   * not one, as the semantic conventions name only tools and prompts.
   */
  private static String namedTarget(ClewRequestObservationContext context) {
    String method = context.getMethod();
    return TOOLS_CALL.equals(method) || PROMPTS_GET.equals(method) ? context.getTarget() : null;
  }

  private static KeyValue errorType(ClewRequestObservationContext context, Integer code) {
    if (code != null) {
      return KeyValue.of(ERROR_TYPE, code.toString());
    }
    if (context.isError()) {
      return TOOL_ERROR_TYPE;
    }
    // Only an Error in a cancelled request is recorded without a response; its class is bounded.
    Throwable error = context.getError();
    return error == null ? NO_ERROR : KeyValue.of(ERROR_TYPE, error.getClass().getName());
  }
}
