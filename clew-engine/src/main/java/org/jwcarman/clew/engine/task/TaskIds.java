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

import java.util.regex.Pattern;
import org.jwcarman.clew.engine.internal.RandomIds;

/**
 * Task IDs: random IDs from {@link RandomIds}, 22 base64url characters. A task ID is the bearer
 * capability of its task, so logs name a task by its {@linkplain #shortId short ID} only.
 */
public final class TaskIds {

  private static final int SHORT_LENGTH = 8;
  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{" + RandomIds.LENGTH + "}");

  private TaskIds() {}

  /** Returns a new, unguessable ID ({@link RandomIds#newId()}). */
  public static String newId() {
    return RandomIds.newId();
  }

  /** Whether {@code taskId} has the form {@link #newId()} gives: 22 base64url characters. */
  public static boolean wellFormed(String taskId) {
    return FORMAT.matcher(taskId).matches();
  }

  /**
   * The first 8 characters of a task ID (all of a shorter one): enough to tell tasks apart in a
   * log, too few to act on the task.
   */
  public static String shortId(String taskId) {
    return taskId.length() <= SHORT_LENGTH ? taskId : taskId.substring(0, SHORT_LENGTH);
  }
}
