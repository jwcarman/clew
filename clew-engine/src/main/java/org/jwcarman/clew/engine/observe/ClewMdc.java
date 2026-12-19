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

import java.util.Map;
import org.slf4j.MDC;

/**
 * The MDC keys the engine sets, and scopes that set them and put back what was there before.
 *
 * <p>The values are the ones the observations carry: sanitised, capped, and the {@linkplain
 * org.jwcarman.clew.engine.task.TaskIds#shortId short} task ID only, never a whole one, which is
 * the task's bearer capability. A scope never clears the MDC: the application's own keys and a
 * tracer's {@code traceId} and {@code spanId} are left alone, and each key the scope covers gets
 * its earlier value back, or is removed if it had none, however the work inside it ends.
 */
public final class ClewMdc {

  /** The request's JSON-RPC method, if registered; otherwise {@code _OTHER}. */
  public static final String METHOD = "mcp.method";

  /** The JSON-RPC request ID, sanitised and capped at 64 characters. */
  public static final String REQUEST_ID = "mcp.request.id";

  /** The registered tool a {@code tools/call} or a task round runs. */
  public static final String TOOL = "mcp.tool";

  /** The execution ID of the round: of the request's replay, or of the task. */
  public static final String EXECUTION_ID = "mcp.execution.id";

  /** The task's short ID. */
  public static final String TASK_ID = "mcp.task.id";

  private ClewMdc() {}

  /** A scope over some MDC keys; closing it puts back each key's earlier value. */
  public interface Scope extends AutoCloseable {

    /** Puts back each key's value from before the scope; never throws. */
    @Override
    void close();
  }

  /**
   * Sets {@code values} in the MDC until the returned scope closes. A null value removes the key
   * for the scope's duration.
   *
   * @param values the keys and their values, null values allowed
   * @return the scope, which puts back each key's earlier value when closed
   */
  public static Scope with(Map<String, String> values) {
    String[] keys = new String[values.size()];
    String[] next = new String[keys.length];
    int i = 0;
    for (Map.Entry<String, String> entry : values.entrySet()) {
      keys[i] = entry.getKey();
      next[i] = entry.getValue();
      i++;
    }
    return open(keys, next);
  }

  /**
   * Sets the method and request ID of a request, and clears the other clew keys, until the returned
   * scope closes; a handler may set {@link #TOOL}, {@link #EXECUTION_ID} or {@link #TASK_ID} inside
   * it, and closing the scope puts back all five.
   *
   * @param method the registered method, or {@code _OTHER}
   * @param requestId the sanitised request ID; null for none
   */
  public static Scope forRequest(String method, String requestId) {
    return new Saved(method, requestId, null, null, null);
  }

  /**
   * Sets the tool, short task ID and execution ID of a task round, and clears the request keys,
   * until the returned scope closes.
   *
   * @param tool the task's tool
   * @param shortTaskId the task's short ID
   * @param executionId the task's execution ID
   */
  public static Scope forTask(String tool, String shortTaskId, String executionId) {
    return new Saved(null, null, tool, executionId, shortTaskId);
  }

  private static Scope open(String[] keys, String[] values) {
    String[] previous = new String[keys.length];
    for (int i = 0; i < keys.length; i++) {
      previous[i] = MDC.get(keys[i]);
      set(keys[i], values[i]);
    }
    return () -> {
      for (int i = 0; i < keys.length; i++) {
        set(keys[i], previous[i]);
      }
    };
  }

  /**
   * The five clew keys as they were before a request or task scope, put back on close. Fields, not
   * arrays: a scope opens on every request.
   */
  private static final class Saved implements Scope {
    private final String method;
    private final String requestId;
    private final String tool;
    private final String executionId;
    private final String taskId;

    Saved(String method, String requestId, String tool, String executionId, String taskId) {
      this.method = swap(METHOD, method);
      this.requestId = swap(REQUEST_ID, requestId);
      this.tool = swap(TOOL, tool);
      this.executionId = swap(EXECUTION_ID, executionId);
      this.taskId = swap(TASK_ID, taskId);
    }

    /** Sets {@code key} to {@code value} and returns what it was. */
    private static String swap(String key, String value) {
      String previous = MDC.get(key);
      set(key, value);
      return previous;
    }

    @Override
    public void close() {
      set(METHOD, method);
      set(REQUEST_ID, requestId);
      set(TOOL, tool);
      set(EXECUTION_ID, executionId);
      set(TASK_ID, taskId);
    }
  }

  private static void set(String key, String value) {
    if (value == null) {
      MDC.remove(key);
    } else {
      MDC.put(key, value);
    }
  }
}
