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

package org.jwcarman.clew.engine.task.wire;

import java.time.Clock;
import java.util.Objects;
import java.util.function.Function;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.task.TaskWork;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The task methods: {@code tasks/get}, {@code tasks/update} and {@code tasks/cancel}.
 *
 * <p>Each method first requires the client to declare the tasks extension, then finds the task. A
 * task ID that is not 22 base64url characters is refused before the store is asked, and a task that
 * does not exist, has expired or belongs to another principal gives one and the same -32602 {@code
 * Task not found}, so a caller cannot tell the four apart. Only after that does a method touch the
 * runner or the store. A cancel that applies stops the task's execution on this node at once, if it
 * runs here; on another node the heartbeat notices it. {@code tasks/result} and {@code tasks/list}
 * are not registered, so they are -32601.
 */
public final class TaskHandlers {

  private static final String TASK_ID = "taskId";
  private static final String INPUT_RESPONSES = "inputResponses";
  private static final String NOT_FOUND = "Task not found";

  private final TaskStore store;
  private final TaskRunner runner;
  private final TaskSettings settings;
  private final Function<String, TaskWork> workFor;
  private final ObjectMapper wire;
  private final Clock clock;
  private final TaskResults results;

  /**
   * Creates the handlers.
   *
   * @param store where the tasks live
   * @param runner resumes and takes over tasks
   * @param settings gives the poll interval reported by {@code tasks/get}
   * @param workFor the work of a tool by name, or null if the tool is not a task tool
   * @param wire clew's own mapper, which writes the results
   * @param clock decides what has expired
   */
  public TaskHandlers(
      TaskStore store,
      TaskRunner runner,
      TaskSettings settings,
      Function<String, TaskWork> workFor,
      ObjectMapper wire,
      Clock clock) {
    this.store = Objects.requireNonNull(store, "store");
    this.runner = Objects.requireNonNull(runner, "runner");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.workFor = Objects.requireNonNull(workFor, "workFor");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.results = new TaskResults(wire);
  }

  /** Registers {@code tasks/get}, {@code tasks/update} and {@code tasks/cancel}, and no more. */
  public void registerWith(MethodRegistry registry) {
    registry.register("tasks/get", (params, ctx, sink) -> get(params, ctx));
    registry.register("tasks/update", (params, ctx, sink) -> update(params, ctx));
    registry.register("tasks/cancel", (params, ctx, sink) -> cancel(params, ctx));
  }

  private JsonNode get(JsonNode params, RequestContext ctx) {
    TaskRecord read = owned(params, ctx);
    // The answer is the state as read; a takeover it triggers shows on the next read.
    runner.takeOverIfAbandoned(read, workFor);
    return results.detailed(read, settings);
  }

  private JsonNode update(JsonNode params, RequestContext ctx) {
    TaskRecord read = owned(params, ctx);
    JsonNode inputResponses = params.get(INPUT_RESPONSES);
    if (inputResponses == null || !inputResponses.isObject()) {
      throw new JsonRpcException.InvalidParams("inputResponses must be an object");
    }
    if (runner.resume(read, ctx.principal(), inputResponses, workFor).isEmpty()) {
      runner.takeOverIfAbandoned(read, workFor);
    }
    return ack();
  }

  private JsonNode cancel(JsonNode params, RequestContext ctx) {
    TaskRecord read = owned(params, ctx);
    // Guarded inside the store's atomic cancel, as resume is, so the owner check cannot be raced.
    if (store.cancel(read.taskId(), ctx.principal(), clock.instant())) {
      runner
          .observations()
          .taskChanged(
              TaskIds.shortId(read.taskId()), read.request().toolName(), TaskState.CANCELLED);
      runner.cancelled(read.taskId());
    }
    return ack();
  }

  /**
   * The task the request names, if it exists, has not expired and belongs to the caller. The
   * extension is required first. Everything else about the task waits for this to succeed.
   */
  private TaskRecord owned(JsonNode params, RequestContext ctx) {
    if (!TasksExtension.declared(ctx.meta().clientCapabilities())) {
      throw TasksExtension.missing();
    }
    String taskId = taskId(params);
    // An ID this server could not have made names no task, so the store is not asked.
    TaskRecord task = TaskIds.wellFormed(taskId) ? store.get(taskId).orElse(null) : null;
    if (task == null
        || task.expired(clock.instant())
        || !Objects.equals(task.request().owner(), ctx.principal())) {
      throw new JsonRpcException.InvalidParams(NOT_FOUND);
    }
    return task;
  }

  private static String taskId(JsonNode params) {
    JsonNode id = params == null ? null : params.get(TASK_ID);
    if (id == null || !id.isString() || id.asString().isEmpty()) {
      throw new JsonRpcException.InvalidParams("taskId must be a non-empty string");
    }
    return id.asString();
  }

  private ObjectNode ack() {
    ObjectNode ack = wire.createObjectNode();
    ack.put("resultType", "complete");
    return ack;
  }
}
