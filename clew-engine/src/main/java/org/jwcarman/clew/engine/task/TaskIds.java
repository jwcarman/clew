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

import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Creates the engine's random IDs, of tasks, executions and lease tokens: 16 random bytes,
 * base64url with no padding (22 characters). A task ID is the bearer capability of its task, so
 * logs name a task by its {@linkplain #shortId short ID} only.
 */
public final class TaskIds {

  /** The length of every ID {@link #newId()} gives. */
  public static final int LENGTH = 22;

  private static final int BYTES = 16;
  private static final int SHORT_LENGTH = 8;
  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{" + LENGTH + "}");
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private TaskIds() {}

  /** Returns a new, unguessable ID. */
  public static String newId() {
    byte[] bytes = new byte[BYTES];
    RANDOM.nextBytes(bytes);
    return ENCODER.encodeToString(bytes);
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
