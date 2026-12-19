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

/**
 * Settings for the stdio transport.
 *
 * @param maxMessageBytes the longest line accepted, in bytes, not counting its line ending; a
 *     longer line is skipped without being buffered whole and answered with -32600
 * @param shutdownGrace how long requests still running when standard input ends may take to answer
 *     before they are cancelled
 */
public record StdioSettings(int maxMessageBytes, Duration shutdownGrace) {

  /** The default line limit: 4 MiB, the same as the HTTP transport's body limit. */
  public static final int DEFAULT_MAX_MESSAGE_BYTES = 4 * 1024 * 1024;

  /** The largest line limit: one byte below {@code Integer.MAX_VALUE}. */
  public static final int MAX_MESSAGE_BYTES_LIMIT = Integer.MAX_VALUE - 1;

  /** The default shutdown grace: ten seconds. */
  public static final Duration DEFAULT_SHUTDOWN_GRACE = Duration.ofSeconds(10);

  /** The settings with every default. */
  public static final StdioSettings DEFAULTS =
      new StdioSettings(DEFAULT_MAX_MESSAGE_BYTES, DEFAULT_SHUTDOWN_GRACE);

  /** Rejects a limit or grace that is not positive; a null grace takes the default. */
  public StdioSettings {
    if (maxMessageBytes <= 0) {
      throw new IllegalArgumentException("maxMessageBytes must be positive");
    }
    if (maxMessageBytes > MAX_MESSAGE_BYTES_LIMIT) {
      throw new IllegalArgumentException(
          "maxMessageBytes must be at most %d, but is %d"
              .formatted(MAX_MESSAGE_BYTES_LIMIT, maxMessageBytes));
    }
    shutdownGrace = shutdownGrace == null ? DEFAULT_SHUTDOWN_GRACE : shutdownGrace;
    if (shutdownGrace.isNegative() || shutdownGrace.isZero()) {
      throw new IllegalArgumentException("shutdownGrace must be positive");
    }
  }
}
