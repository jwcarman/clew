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
package org.jwcarman.clew.api;

/**
 * One progress report: how far a handler has come, and optionally the total and a message.
 *
 * <p>Create one with {@link #of(double)} and add the optional fields with {@link
 * #withTotal(double)} and {@link #withMessage(String)}, which return a copy:
 *
 * <pre>{@code
 * ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
 * }</pre>
 *
 * @param progress the progress so far; finite, and greater than the last value reported
 * @param total the total progress required, or null if unknown; finite and greater than zero
 * @param message a message describing the current progress, or null
 */
public record Progress(double progress, Double total, String message) {

  /**
   * Validates the numbers. Prefer {@link #of(double)} and the {@code with} methods: this
   * constructor gains a parameter whenever a field is added.
   */
  public Progress {
    if (!Double.isFinite(progress)) {
      throw new IllegalArgumentException("progress must be finite, but was " + progress);
    }
    if (total != null) {
      if (!Double.isFinite(total)) {
        throw new IllegalArgumentException("total must be finite, but was " + total);
      }
      if (total <= 0) {
        throw new IllegalArgumentException("total must be greater than zero, but was " + total);
      }
    }
  }

  /** Returns a report with only a progress value. */
  public static Progress of(double progress) {
    return new Progress(progress, null, null);
  }

  /** Returns a copy with the given total. */
  public Progress withTotal(double total) {
    return new Progress(progress, total, message);
  }

  /** Returns a copy with the given message. */
  public Progress withMessage(String message) {
    return new Progress(progress, total, message);
  }
}
