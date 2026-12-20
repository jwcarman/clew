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
package org.jwcarman.clew.engine;

/**
 * Makes a string a client sent safe to log: control characters and Unicode line separators are
 * stripped, so a value cannot forge a log line, and long values are truncated.
 */
public final class LogSafe {

  /** The most characters of a client string that are logged. */
  public static final int MAX_LENGTH = 100;

  private static final String TRUNCATED = "...";

  private LogSafe() {}

  /** Returns {@code value} stripped of control characters and cut to {@link #MAX_LENGTH}. */
  public static String clientString(String value) {
    return clientString(value, MAX_LENGTH);
  }

  /**
   * Returns {@code value} stripped of control characters and cut to {@code maxLength} characters,
   * followed by {@code ...} when it was cut. A value that loses nothing and fits is returned
   * itself, so the usual one costs no copy.
   */
  public static String clientString(String value, int maxLength) {
    if (value == null) {
      return "null";
    }
    if (value.length() <= maxLength && keepsEverything(value)) {
      return value;
    }
    StringBuilder safe = new StringBuilder(Math.min(value.length(), maxLength));
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (dropped(c)) {
        continue;
      }
      if (safe.length() == maxLength) {
        return safe.append(TRUNCATED).toString();
      }
      safe.append(c);
    }
    return safe.toString();
  }

  /** Whether no character of {@code value} is dropped, checked without a stream or a copy. */
  private static boolean keepsEverything(String value) {
    for (int i = 0; i < value.length(); i++) {
      if (dropped(value.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** Whether {@code c} is a control character or a Unicode line separator. */
  private static boolean dropped(int c) {
    return Character.isISOControl(c) || c == '\u2028' || c == '\u2029';
  }
}
