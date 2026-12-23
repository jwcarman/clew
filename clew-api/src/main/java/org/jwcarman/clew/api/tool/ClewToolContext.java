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
package org.jwcarman.clew.api.tool;

import org.jwcarman.clew.api.ClewInteractiveContext;

/**
 * The running request of a {@link ClewTool} method, a task tool's included: declare a parameter of
 * this type and clew passes it in. Inside a task it is the task's context, with the identity of the
 * request that created the task.
 *
 * <pre>{@code
 * @ClewTool(description = "Imports every record")
 * public String importAll(ClewToolContext ctx) {
 *   ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
 *   ...
 * }
 * }</pre>
 */
public interface ClewToolContext extends ClewInteractiveContext {

  /**
   * Returns whether the client renders MCP Apps views. It reads the client capabilities of the
   * request, and inside a task those of the request that created it, even after another node took
   * the task over. A handler uses it to tailor {@code content} for a text-only client: the Apps
   * specification says a tool that links a view should still return text a client without views can
   * use.
   *
   * @return true if the client lists the MCP Apps view type among the types it renders
   * @throws IllegalStateException if called from any thread other than the handler's own
   */
  boolean supportsApps();
}
