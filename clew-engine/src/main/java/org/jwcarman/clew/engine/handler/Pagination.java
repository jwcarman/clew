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
package org.jwcarman.clew.engine.handler;

import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;

/**
 * The cursor rule of every list method, such as {@code tools/list}: clew never issues a cursor, so
 * none is valid.
 */
public final class Pagination {

  private static final String CURSOR = "cursor";

  private Pagination() {}

  /**
   * Rejects a list request that carries a cursor.
   *
   * @throws JsonRpcException.InvalidParams "Invalid cursor" if {@code params} has a {@code cursor}
   *     member
   */
  public static void requireNoCursor(JsonNode params) {
    if (params != null && params.has(CURSOR)) {
      throw new JsonRpcException.InvalidParams("Invalid cursor");
    }
  }
}
