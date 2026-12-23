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
package org.jwcarman.clew.engine.internal;

/**
 * How many base64 characters a number of bytes takes, so that a limit on the bytes can be written
 * as one on the string. Neither bound refuses an allowed value. Characters come in fours, so a
 * maximum that is not a multiple of three admits one or two bytes more.
 */
final class Base64Length {

  private Base64Length() {}

  /** The fewest characters {@code bytes} bytes take: those without padding. */
  static int atLeast(int bytes) {
    return Math.clamp(Math.ceilDiv(4L * bytes, 3), 0, Integer.MAX_VALUE);
  }

  /**
   * The most characters {@code bytes} bytes take: those with padding. {@link Integer#MAX_VALUE},
   * which is no limit, when they are more than an {@code int} holds.
   */
  static int atMost(int bytes) {
    return Math.clamp(4L * Math.ceilDiv(bytes, 3), 0, Integer.MAX_VALUE);
  }
}
