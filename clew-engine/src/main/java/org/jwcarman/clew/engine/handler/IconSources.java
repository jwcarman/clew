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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.Theme;
import org.jwcarman.clew.model.Icon;

/**
 * Builds the icons of a handler or of the server, and rejects any that a client should not fetch or
 * show: an icon's {@code src} must be an {@code https:} URI with a host, no user information and a
 * valid port, or a non-empty {@code data:image/...} URI of at most 64 KiB in UTF-8; and there may
 * be at most {@link #MAX_ICONS}.
 */
public final class IconSources {

  /** The most icons a handler, or the server, may have: they ride on every list result. */
  public static final int MAX_ICONS = 8;

  private static final Set<String> THEMES = Set.of("light", "dark");

  /** The most UTF-8 bytes a {@code data:} URI may have: it rides on every list result. */
  private static final int MAX_DATA_URI = 64 * 1024;

  /** The highest TCP port. */
  private static final int MAX_PORT = 65_535;

  /**
   * {@code data:image/<subtype>[;parameter...],<payload>}: an image media type, a comma and a
   * payload that is not empty.
   */
  private static final Pattern IMAGE_DATA =
      Pattern.compile(
          "data:image/[^/;,\\s]+(;[^,]*)?,.+", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  private static final Pattern SIZE = Pattern.compile("[1-9]\\d*x[1-9]\\d*|any");

  private IconSources() {}

  /**
   * Returns the wire icons for the {@link ClewIcon}s of {@code icons}, empty when there are none.
   *
   * @param subject names the handler in a startup error
   * @throws IllegalStateException if there are more than {@link #MAX_ICONS}, or a {@code src} is
   *     not a well-formed {@code https:} or {@code data:} URI
   */
  public static List<Icon> of(String subject, ClewIcon[] icons) {
    requireCount(subject, icons.length);
    return Arrays.stream(icons)
        .map(icon ->
            icon(
                subject + ": @ClewIcon",
                icon.src(),
                icon.mimeType(),
                List.of(icon.sizes()),
                wire(icon.theme())))
        .toList();
  }

  /** The theme as sent: {@code light} or {@code dark}, or null when it is not stated. */
  private static String wire(Theme theme) {
    return switch (theme) {
      case DEFAULT -> null;
      case LIGHT -> "light";
      case DARK -> "dark";
    };
  }

  /**
   * Fails when {@code count} icons are more than {@link #MAX_ICONS}.
   *
   * @param subject starts the startup error, naming what declared the icons
   * @throws IllegalStateException if {@code count} is over {@link #MAX_ICONS}
   */
  public static void requireCount(String subject, int count) {
    if (count > MAX_ICONS) {
      throw new IllegalStateException(
          "%s has %d icons, but at most %d are allowed, since they ride on every list result"
              .formatted(subject, count, MAX_ICONS));
    }
  }

  /**
   * Returns one validated wire icon; an empty {@code mimeType}, {@code sizes} or {@code theme} is
   * left out. A rejection names {@code subject} and the reason but never the {@code src}, which may
   * be hostile or very large.
   *
   * @param subject starts the startup error, naming what declared the icon
   * @throws IllegalStateException if {@code src} is not a well-formed {@code https:} or {@code
   *     data:} URI, a size is malformed, or {@code theme} is neither {@code light} nor {@code dark}
   */
  public static Icon icon(
      String subject, String src, String mimeType, List<String> sizes, String theme) {
    requireSafe(subject, src);
    if (theme != null && !theme.isEmpty() && !THEMES.contains(theme)) {
      throw new IllegalStateException(
          "%s has the theme '%s', but a theme is 'light' or 'dark'"
              .formatted(subject, printable(theme)));
    }
    if (sizes != null) {
      sizes.forEach(size -> requireSize(subject, size));
    }
    return new Icon(
        src,
        mimeType == null || mimeType.isEmpty() ? null : mimeType,
        sizes == null || sizes.isEmpty() ? null : List.copyOf(sizes),
        theme == null || theme.isEmpty() ? null : theme);
  }

  private static void requireSize(String subject, String size) {
    if (!SIZE.matcher(size).matches()) {
      throw new IllegalStateException(
          "%s has the size '%s', but a size is <width>x<height> in positive whole numbers, or 'any'"
              .formatted(subject, printable(size)));
    }
  }

  private static void requireSafe(String subject, String src) {
    URI uri;
    try {
      uri = new URI(src);
    } catch (URISyntaxException _) {
      // Not chained: the exception's message repeats the raw input.
      throw new IllegalStateException("%s has a src that is not a valid URI".formatted(subject));
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    switch (scheme) {
      case "https" -> requireHttps(subject, uri);
      case "data" -> requireImageData(subject, src);
      default ->
          throw new IllegalStateException(
              "%s has a src that is not an https: or data: URI".formatted(subject));
    }
  }

  private static void requireHttps(String subject, URI uri) {
    if (uri.getHost() == null) {
      throw new IllegalStateException(
          ("%s has an https: src with no host (a host name with an underscore is not one); give an"
                  + " absolute URI such as https://example.com/icon.png")
              .formatted(subject));
    }
    if (uri.getRawUserInfo() != null) {
      throw new IllegalStateException(
          ("%s has an https: src with user information, which would ride on every list result;"
                  + " remove it")
              .formatted(subject));
    }
    if (uri.getPort() > MAX_PORT) {
      throw new IllegalStateException(
          "%s has an https: src with a port above %d".formatted(subject, MAX_PORT));
    }
  }

  private static void requireImageData(String subject, String src) {
    if (src.getBytes(StandardCharsets.UTF_8).length > MAX_DATA_URI) {
      throw new IllegalStateException(
          ("%s has a data: src over 64 KiB, which would ride on every list result; serve the"
                  + " image over https: instead")
              .formatted(subject));
    }
    if (!IMAGE_DATA.matcher(src).matches()) {
      throw new IllegalStateException(
          "%s has a data: src that is not data:image/<type>[;parameters],<data>"
              .formatted(subject));
    }
  }

  /** The text with control characters replaced and cut short, so it cannot forge a log line. */
  private static String printable(String text) {
    String cut = text.length() > 40 ? text.substring(0, 40) + "..." : text;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
