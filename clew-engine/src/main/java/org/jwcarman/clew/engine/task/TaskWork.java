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
package org.jwcarman.clew.engine.task;

import org.jwcarman.clew.api.tool.ClewToolContext;
import tools.jackson.databind.JsonNode;

/**
 * What a task runs: its tool, invoked with the task's arguments.
 *
 * <p>It returns the {@code CallToolResult} tree, a tool error included. It throws a protocol fault
 * as a {@code JsonRpcException}. The round's own stops (a suspension, a divergence, a journal over
 * the cap) may propagate or be swallowed: the runner reads them from the round either way.
 */
@FunctionalInterface
public interface TaskWork {

  /**
   * Runs the task's tool.
   *
   * @param task the task as this execution claimed it; its trees must not be changed
   * @param ctx the task's context, in which steps and elicits run
   * @return the {@code CallToolResult} tree
   */
  JsonNode run(TaskRecord task, ClewToolContext ctx);
}
