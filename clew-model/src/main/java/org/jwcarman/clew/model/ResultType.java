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
package org.jwcarman.clew.model;

/** Spec type {@code ResultType}: the values of a result's {@code resultType} member. */
public final class ResultType {

  /** The request completed and the result holds the final content. */
  public static final String COMPLETE = "complete";

  /** The request needs more input from the client before it can complete. */
  public static final String INPUT_REQUIRED = "input_required";

  /** The request continues as a task; the result is a {@code CreateTaskResult}. */
  public static final String TASK = "task";

  private ResultType() {}
}
