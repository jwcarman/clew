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

package org.jwcarman.clew.engine.apps;

/**
 * The rule a view's URI follows: {@code ui://} and a path of segments of lowercase letters, digits,
 * {@code .}, {@code _} and {@code -}, separated by {@code /}, none of them {@code .} or {@code ..}.
 */
public final class ViewUris {

  /** The only spelling of a view's scheme clew accepts. */
  private static final String PREFIX = "ui://";

  private ViewUris() {}

  /**
   * Whether {@code uri}'s scheme is {@code ui}, in any case; such a URI must pass {@link #require}.
   */
  public static boolean isView(String uri) {
    int colon = uri.indexOf(':');
    return colon >= 0 && "ui".equalsIgnoreCase(uri.substring(0, colon));
  }

  /** Whether {@code uri} is {@code ui://} and a valid path. */
  public static boolean isValid(String uri) {
    if (!uri.startsWith(PREFIX)) {
      return false;
    }
    // One pass over the characters, with no regex: the URI may be long, and a regex repeating a
    // group can overflow the stack on a long input.
    int segmentStart = PREFIX.length();
    for (int i = segmentStart; i <= uri.length(); i++) {
      if (i == uri.length() || uri.charAt(i) == '/') {
        if (!isSegment(uri, segmentStart, i)) {
          return false;
        }
        segmentStart = i + 1;
      } else if (!isSegmentCharacter(uri.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  private static boolean isSegment(String uri, int start, int end) {
    int length = end - start;
    if (length == 0) {
      return false;
    }
    return !(length == 1 && uri.charAt(start) == '.')
        && !(length == 2 && uri.charAt(start) == '.' && uri.charAt(start + 1) == '.');
  }

  private static boolean isSegmentCharacter(char c) {
    return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
  }

  /**
   * Requires {@code uri} to be a valid view URI.
   *
   * @param subject what the startup error is about, as {@code Tool method com.acme.Tools.weather}
   * @param uri the URI to check
   * @throws IllegalStateException if it is not {@code ui://} and a valid path
   */
  public static void require(String subject, String uri) {
    if (!isValid(uri)) {
      throw new IllegalStateException(
          ("%s: view URI '%s' is not valid; it must be ui:// and a path of segments made of"
                  + " lowercase letters, digits, '.', '_' and '-', separated by '/', with no"
                  + " segment '.' or '..'")
              .formatted(subject, uri.replaceAll("\\p{Cntrl}", "?")));
    }
  }

  /** Returns the part of {@code uri} after {@code ui://}; {@code uri} must start with it. */
  public static String path(String uri) {
    return uri.substring(PREFIX.length());
  }
}
