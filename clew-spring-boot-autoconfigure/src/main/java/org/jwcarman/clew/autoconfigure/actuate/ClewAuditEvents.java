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
package org.jwcarman.clew.autoconfigure.actuate;

/**
 * The types and data keys of the audit events clew publishes, as Boot's {@code AuditEvent} carries
 * them. Types are upper case, as Boot's own are ({@code AUTHENTICATION_SUCCESS}).
 *
 * <p>No event carries argument values, request IDs, tokens, claims, error messages or a task's
 * whole ID.
 */
public final class ClewAuditEvents {

  /** A {@code tools/call} of a registered tool. */
  public static final String TOOL_CALL = "MCP_TOOL_CALL";

  /** A {@code prompts/get} of a registered prompt. */
  public static final String PROMPT_GET = "MCP_PROMPT_GET";

  /** A {@code resources/read} of a registered resource or resource template. */
  public static final String RESOURCE_READ = "MCP_RESOURCE_READ";

  /** A task moved to another state. */
  public static final String TASK_STATE = "MCP_TASK_STATE";

  /**
   * The registered tool or prompt name, or the resource's registered URI or URI template (never the
   * URI read, whose template variables are arguments).
   */
  public static final String NAME = "name";

  /**
   * How a call ended: {@link #SUCCESS}, {@link #TOOL_ERROR}, {@link #ERROR} or {@link #INCOMPLETE}.
   */
  public static final String OUTCOME = "outcome";

  /** The JSON-RPC error code of a call whose outcome is {@link #ERROR}, when it has one. */
  public static final String CODE = "code";

  /** The issuer of the caller's identity, when it has one. */
  public static final String ISSUER = "issuer";

  /** The task's short ID; its whole ID is the task's bearer capability. */
  public static final String TASK = "task";

  /** The task's tool. */
  public static final String TOOL = "tool";

  /** The task's new state, by its wire name ({@code working}, {@code completed}, ...). */
  public static final String STATE = "state";

  /** The call returned a result. */
  public static final String SUCCESS = "success";

  /** The call returned a tool result with {@code isError: true}. */
  public static final String TOOL_ERROR = "tool_error";

  /** The call failed with a JSON-RPC error, or with an {@code Error} that escaped the engine. */
  public static final String ERROR = "error";

  /**
   * The call got no response: the client cancelled it, or the transport did (a disconnect). Its
   * handler may have run, in part or in full.
   */
  public static final String INCOMPLETE = "incomplete";

  /** The principal of an anonymous caller: Spring Security's anonymous name. */
  public static final String ANONYMOUS = "anonymousUser";

  private ClewAuditEvents() {}
}
