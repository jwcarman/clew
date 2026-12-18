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
package org.jwcarman.clew.engine.replay;

import org.jwcarman.clew.engine.RequestContext;
import tools.jackson.databind.JsonNode;

/** Starts the task a round handed off to, and gives the result that answers the request. */
@FunctionalInterface
public interface TaskHandoff {

  /**
   * Starts the task that continues {@code round}'s execution.
   *
   * @param round the round that handed off; its execution ID, {@link Round#journalJson() journal}
   *     and {@link Round#arguments() arguments} are the task's
   * @param request the request the round began from
   * @param ctx the request's context
   * @return the request's result, written by clew's wire mapper
   */
  JsonNode start(Round round, ReplayRequest request, RequestContext ctx);
}
