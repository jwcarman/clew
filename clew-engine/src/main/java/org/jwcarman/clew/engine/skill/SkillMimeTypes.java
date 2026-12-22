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

package org.jwcarman.clew.engine.skill;

import java.util.Locale;
import java.util.Map;

/**
 * The MIME type of a skill file, from a table clew owns rather than the JDK's guess, which differs
 * between platforms and in a native image.
 */
public final class SkillMimeTypes {

  private static final String MARKDOWN = "text/markdown";

  private static final Map<String, String> BY_EXTENSION =
      Map.ofEntries(
          Map.entry("md", MARKDOWN),
          Map.entry("markdown", MARKDOWN),
          Map.entry("txt", "text/plain"),
          Map.entry("json", "application/json"),
          Map.entry("yaml", "application/yaml"),
          Map.entry("yml", "application/yaml"),
          Map.entry("xml", "application/xml"),
          Map.entry("html", "text/html"),
          Map.entry("htm", "text/html"),
          Map.entry("css", "text/css"),
          Map.entry("js", "text/javascript"),
          Map.entry("mjs", "text/javascript"),
          Map.entry("ts", "text/x-typescript"),
          Map.entry("py", "text/x-python"),
          Map.entry("sh", "text/x-shellscript"),
          Map.entry("java", "text/x-java"),
          Map.entry("csv", "text/csv"),
          Map.entry("png", "image/png"),
          Map.entry("jpg", "image/jpeg"),
          Map.entry("jpeg", "image/jpeg"),
          Map.entry("gif", "image/gif"),
          Map.entry("svg", "image/svg+xml"),
          Map.entry("pdf", "application/pdf"),
          Map.entry("webp", "image/webp"));

  private SkillMimeTypes() {}

  /**
   * Returns the MIME type of the file at {@code path}.
   *
   * @param path the file's path relative to its skill folder, separated by {@code /}
   * @param text whether the file's bytes are valid UTF-8; decides the fallback for an extension the
   *     table does not hold
   * @return {@code text/markdown} for {@code SKILL.md}, else the type of the file name's extension
   *     (in any case), else {@code text/plain} for text and {@code application/octet-stream} for
   *     anything else
   */
  public static String of(String path, boolean text) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    if (name.equals("SKILL.md")) {
      return MARKDOWN;
    }
    int dot = name.lastIndexOf('.');
    String type =
        dot < 0 ? null : BY_EXTENSION.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    if (type != null) {
      return type;
    }
    return text ? "text/plain" : "application/octet-stream";
  }
}
