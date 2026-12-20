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
package org.jwcarman.clew.model.task;

/** Spec type {@code Task.status}: the values of a task's {@code status} member. */
public final class TaskStatus {

  /** The request is currently being processed. */
  public static final String WORKING = "working";

  /** The server needs input from the client before the task can proceed. */
  public static final String INPUT_REQUIRED = "input_required";

  /** The request completed and the result is available. */
  public static final String COMPLETED = "completed";

  /** The request was cancelled before completion. */
  public static final String CANCELLED = "cancelled";

  /** The request failed with a JSON-RPC error. */
  public static final String FAILED = "failed";

  private TaskStatus() {}

  static boolean isKnown(String status) {
    return WORKING.equals(status)
        || INPUT_REQUIRED.equals(status)
        || COMPLETED.equals(status)
        || CANCELLED.equals(status)
        || FAILED.equals(status);
  }
}
