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
package org.jwcarman.clew.stdio;

import java.time.Duration;
import java.util.Objects;

/**
 * Settings for the stdio transport, which the {@code clew.stdio.*} properties bind.
 *
 * <p>The constructor is the one validator of these settings. Each rejection's message starts with
 * the property's name below {@code clew.stdio.} and a colon, as in {@code max-message-bytes: ...}.
 *
 * @param maxMessageBytes the longest line accepted, in bytes, not counting its line ending; a
 *     longer line is skipped without being buffered whole and answered with -32600. At most {@link
 *     #MAX_MESSAGE_BYTES_LIMIT}
 * @param shutdownGrace how long requests still running when standard input ends may take to answer
 *     before they are cancelled
 */
public record StdioSettings(int maxMessageBytes, Duration shutdownGrace) {

  /** The largest line limit: one byte below {@code Integer.MAX_VALUE}. */
  public static final int MAX_MESSAGE_BYTES_LIMIT = Integer.MAX_VALUE - 1;

  /**
   * Rejects a limit or grace that is not positive, or a limit over {@link
   * #MAX_MESSAGE_BYTES_LIMIT}.
   *
   * @throws IllegalArgumentException if a setting is invalid
   */
  public StdioSettings {
    Objects.requireNonNull(shutdownGrace, "shutdown-grace: must not be null");
    if (maxMessageBytes <= 0) {
      throw new IllegalArgumentException("max-message-bytes: must be positive");
    }
    if (maxMessageBytes > MAX_MESSAGE_BYTES_LIMIT) {
      throw new IllegalArgumentException(
          "max-message-bytes: must be at most %d bytes".formatted(MAX_MESSAGE_BYTES_LIMIT));
    }
    if (shutdownGrace.isNegative() || shutdownGrace.isZero()) {
      throw new IllegalArgumentException(
          "shutdown-grace: must be positive, but is " + shutdownGrace);
    }
  }
}
