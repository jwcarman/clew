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
package org.jwcarman.clew.engine.handler;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.model.Icon;

/**
 * Builds the icons of a handler or of the server, and rejects any that a client should not fetch or
 * show: an icon's {@code src} must be an {@code https:} or a {@code data:} URI.
 */
public final class IconSources {

  private static final Set<String> SAFE_SCHEMES = Set.of("https", "data");
  private static final Set<String> THEMES = Set.of("light", "dark");

  private IconSources() {}

  /**
   * Returns the wire icons for the {@link ClewIcon}s of {@code icons}, empty when there are none.
   *
   * @param subject names the handler in a startup error
   * @throws IllegalStateException if a {@code src} is not a well-formed {@code https:} or {@code
   *     data:} URI, or a {@code theme} is neither {@code light} nor {@code dark}
   */
  public static List<Icon> of(String subject, ClewIcon[] icons) {
    return Arrays.stream(icons)
        .map(icon ->
            icon(
                subject + ": @ClewIcon",
                icon.src(),
                icon.mimeType(),
                List.of(icon.sizes()),
                icon.theme()))
        .toList();
  }

  /**
   * Returns one validated wire icon; an empty {@code mimeType}, {@code sizes} or {@code theme} is
   * left out.
   *
   * @param subject starts the startup error, naming what declared the icon
   * @throws IllegalStateException as {@link #of(String, ClewIcon[])}
   */
  public static Icon icon(
      String subject, String src, String mimeType, List<String> sizes, String theme) {
    requireSafe(subject, src);
    if (theme != null && !theme.isEmpty() && !THEMES.contains(theme)) {
      throw new IllegalStateException(
          "%s has the theme '%s', but a theme is 'light' or 'dark'".formatted(subject, theme));
    }
    return new Icon(
        src,
        mimeType == null || mimeType.isEmpty() ? null : mimeType,
        sizes == null || sizes.isEmpty() ? null : List.copyOf(sizes),
        theme == null || theme.isEmpty() ? null : theme);
  }

  private static void requireSafe(String subject, String src) {
    String scheme;
    try {
      scheme = new URI(src).getScheme();
    } catch (URISyntaxException e) {
      throw new IllegalStateException(
          "%s has the src '%s', which is not a valid URI: %s"
              .formatted(subject, printable(src), e.getReason()),
          e);
    }
    if (scheme == null || !SAFE_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
      throw new IllegalStateException(
          "%s has the src '%s', but an icon src must be an https: or data: URI"
              .formatted(subject, printable(src)));
    }
  }

  /** The text with control characters replaced, so a hostile value cannot forge a log line. */
  private static String printable(String text) {
    return text.length() > 80
        ? text.substring(0, 80).replaceAll("\\p{Cntrl}", "?") + "..."
        : text.replaceAll("\\p{Cntrl}", "?");
  }
}
