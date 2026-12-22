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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The rules a skill must pass to be served: the Agent Skills frontmatter rules, the per-skill
 * limits hosts enforce, skill paths and file paths that make a URI with no encoding, and the rules
 * across skills. Every failure is a startup error naming the skill, its origin and the fix.
 */
final class SkillRules {

  private static final Logger LOG = LoggerFactory.getLogger(SkillRules.class);

  /** The most files a host loads for one skill, nested skills' files counted. */
  private static final int MAX_FILES = 512;

  /** The most bytes a host loads for one skill, nested skills' files counted. */
  private static final long MAX_BYTES = 16L * 1024 * 1024;

  private static final double MIB = 1024.0 * 1024.0;
  private static final int MAX_NAME = 64;
  private static final int MAX_DESCRIPTION = 1024;
  private static final int MAX_COMPATIBILITY = 500;
  private static final String SKILL_MD = "SKILL.md";
  private static final String NAME = "name";
  private static final String DESCRIPTION = "description";
  private static final String COMPATIBILITY = "compatibility";
  private static final String ALLOWED_TOOLS = "allowed-tools";
  private static final String METADATA = "metadata";
  private static final String RESERVED_PREFIX = "io.modelcontextprotocol/";

  private SkillRules() {}

  /**
   * Checks every source, then the sources against each other, and logs a WARN for a reserved
   * metadata key and for skills sharing a name. Each rule runs over every source before the next
   * rule runs, so a folder of a nested skill that breaks both the namespace rule (as the inner
   * skill's) and the file-path rule (as the outer skill's) is reported by the namespace rule.
   *
   * @throws IllegalArgumentException if a source's files hold no {@code SKILL.md}: the caller's bug
   * @throws IllegalStateException naming the first rule a source breaks
   */
  static void check(List<SkillSource> sources) {
    sources.forEach(SkillRules::requireSkillMd);
    sources.forEach(SkillRules::checkFrontmatter);
    sources.forEach(SkillRules::checkLimits);
    sources.forEach(SkillRules::checkNamespaces);
    sources.forEach(SkillRules::checkFilePaths);
    Map<String, SkillSource> byPath = byPath(sources);
    sources.forEach(source -> checkNesting(source, byPath));
    warnSharedNames(sources);
  }

  private static void requireSkillMd(SkillSource source) {
    if (source.files().stream().noneMatch(file -> file.path().equals(SKILL_MD))) {
      throw new IllegalArgumentException(
          "Skill '%s' has no SKILL.md among its files".formatted(source.path()));
    }
  }

  // ------------------------------------------------------------------ frontmatter

  private static void checkFrontmatter(SkillSource source) {
    String subject = subject(source);
    Map<String, Object> frontmatter = source.frontmatter();
    String folder = lastSegment(source.path());
    Object nameValue = frontmatter.get(NAME);
    if (nameValue == null) {
      throw new IllegalStateException(
          "%s: SKILL.md frontmatter has no name; add name: %s".formatted(subject, safe(folder)));
    }
    Object descriptionValue = frontmatter.get(DESCRIPTION);
    if (descriptionValue == null) {
      throw new IllegalStateException(
          ("%s: SKILL.md frontmatter has no description; add one saying what the skill does and"
                  + " when to use it")
              .formatted(subject));
    }
    String name = string(subject, NAME, nameValue);
    String description = string(subject, DESCRIPTION, descriptionValue);
    String compatibility = optionalString(subject, frontmatter, COMPATIBILITY);
    optionalString(subject, frontmatter, ALLOWED_TOOLS);
    if (!isName(name)) {
      throw new IllegalStateException(
          ("%s: name '%s' must be 1 to 64 characters of a-z, 0-9 and '-', with no leading,"
                  + " trailing or doubled '-'; rename it")
              .formatted(subject, safe(name)));
    }
    if (!name.equals(folder)) {
      throw new IllegalStateException(
          "%s: name '%s' must equal its folder name '%s'; rename one"
              .formatted(subject, name, safe(folder)));
    }
    int descriptionLength = codePoints(description);
    if (descriptionLength < 1 || descriptionLength > MAX_DESCRIPTION) {
      throw new IllegalStateException(
          "%s: description must be 1 to 1024 characters".formatted(subject));
    }
    if (compatibility != null && codePoints(compatibility) > MAX_COMPATIBILITY) {
      throw new IllegalStateException(
          "%s: compatibility must be at most 500 characters".formatted(subject));
    }
    if (frontmatter.containsKey(METADATA)) {
      checkMetadata(subject, frontmatter.get(METADATA));
    }
  }

  /**
   * Returns the string at {@code key}, or null when the key is absent. A key written with no value
   * is present and null, which is not a string.
   */
  private static String optionalString(
      String subject, Map<String, Object> frontmatter, String key) {
    if (!frontmatter.containsKey(key)) {
      return null;
    }
    return string(subject, key, frontmatter.get(key));
  }

  /** Returns {@code value} as a string, never null. */
  private static String string(String subject, String key, Object value) {
    if (value instanceof String string) {
      return string;
    }
    if (key.equals(ALLOWED_TOOLS) && value instanceof List<?>) {
      throw new IllegalStateException(
          "%s: allowed-tools must be a string; write the tools on one line separated by spaces"
              .formatted(subject));
    }
    throw new IllegalStateException("%s: %s must be a string; quote it".formatted(subject, key));
  }

  /**
   * Whether {@code name} is 1 to 64 of a-z, 0-9 and '-', with no leading, trailing or doubled '-'.
   */
  private static boolean isName(String name) {
    int length = name.length();
    if (length == 0
        || length > MAX_NAME
        || name.charAt(0) == '-'
        || name.charAt(length - 1) == '-') {
      return false;
    }
    for (int i = 0; i < length; i++) {
      char c = name.charAt(i);
      boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
      if (!allowed || (c == '-' && name.charAt(i - 1) == '-')) {
        return false;
      }
    }
    return true;
  }

  private static void checkMetadata(String subject, Object metadata) {
    if (!(metadata instanceof Map<?, ?> map)) {
      throw notStringToString(subject);
    }
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key)) {
        throw notStringToString(subject);
      }
      if (!(entry.getValue() instanceof String)) {
        throw new IllegalStateException(
            "%s: metadata.%s must be a string; quote it".formatted(subject, safe(key)));
      }
      if (key.startsWith(RESERVED_PREFIX)) {
        warnReserved(subject, key);
      }
    }
  }

  private static void warnReserved(String subject, String key) {
    if (LOG.isWarnEnabled()) {
      LOG.warn(
          "{}: metadata key '{}' is reserved for MCP extensions, which define none yet",
          subject,
          safe(key));
    }
  }

  private static IllegalStateException notStringToString(String subject) {
    return new IllegalStateException(
        "%s: metadata must be a mapping of strings to strings".formatted(subject));
  }

  // ------------------------------------------------------------------ limits

  private static void checkLimits(SkillSource source) {
    int files = source.files().size();
    long bytes = 0;
    for (SkillFile file : source.files()) {
      bytes += file.content().length;
    }
    if (files > MAX_FILES || bytes > MAX_BYTES) {
      // Rounded up, so a skill a byte over the limit does not read as exactly 16.0 MiB.
      String mib = String.format(Locale.ROOT, "%.1f", Math.ceil(bytes * 10 / MIB) / 10);
      throw new IllegalStateException(
          ("%s: %d files and %s MiB, nested skills' files counted; a host loads at most 512 files"
                  + " and 16 MiB per skill; split it or remove files")
              .formatted(subject(source), files, mib));
    }
  }

  // ------------------------------------------------------------------ paths

  /** Each folder above the skill's own follows Apps' segment rule and does not start with '.'. */
  private static void checkNamespaces(SkillSource source) {
    String[] segments = source.path().split("/", -1);
    for (int i = 0; i < segments.length - 1; i++) {
      if (!isNamespaceFolder(segments[i])) {
        throw new IllegalStateException(
            ("%s: namespace folder '%s' must be lowercase letters, digits, '.', '_' and '-', and"
                    + " must not start with '.'; rename it")
                .formatted(subject(source), safe(segments[i])));
      }
    }
  }

  private static boolean isNamespaceFolder(String segment) {
    if (segment.isEmpty() || segment.charAt(0) == '.') {
      return false;
    }
    for (int i = 0; i < segment.length(); i++) {
      char c = segment.charAt(i);
      boolean allowed =
          (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
      if (!allowed) {
        return false;
      }
    }
    return true;
  }

  private static void checkFilePaths(SkillSource source) {
    for (SkillFile file : source.files()) {
      checkFilePath(source, file.path());
    }
  }

  /**
   * Requires every segment of {@code path} to be made of RFC 3986 unreserved and sub-delim
   * characters, non-empty, and neither {@code .} nor {@code ..}, so the skill URI is the path
   * itself and a host resolving a relative reference gets the same string.
   */
  private static void checkFilePath(SkillSource source, String path) {
    int start = 0;
    int slash;
    do {
      slash = path.indexOf('/', start);
      int end = slash < 0 ? path.length() : slash;
      checkFileSegment(source, path, start, end);
      start = end + 1;
    } while (slash >= 0);
  }

  /** Checks the segment of {@code path} from {@code start} to {@code end}, by code point. */
  private static void checkFileSegment(SkillSource source, String path, int start, int end) {
    for (int i = start; i < end; i += Character.charCount(path.codePointAt(i))) {
      int c = path.codePointAt(i);
      if (!isUriCharacter(c)) {
        throw badFileCharacter(source, path, display(c), path.codePointCount(0, i));
      }
    }
    if (start == end) {
      // An empty segment: name the '/' that ends it, or the one before it at the path's end.
      int slash = Math.max(end == path.length() ? end - 1 : end, 0);
      throw badFileCharacter(source, path, "/", path.codePointCount(0, slash));
    }
    if (isDots(path, start, end)) {
      throw badFileCharacter(source, path, ".", path.codePointCount(0, start));
    }
  }

  private static boolean isDots(String path, int start, int end) {
    int length = end - start;
    return (length == 1 && path.charAt(start) == '.')
        || (length == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.');
  }

  /** Whether {@code c} is an RFC 3986 unreserved or sub-delim character. */
  private static boolean isUriCharacter(int c) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9')
        || "-._~!$&'()*+,;=".indexOf(c) >= 0;
  }

  private static String display(int c) {
    return Character.isISOControl(c) ? "U+%04X".formatted(c) : Character.toString(c);
  }

  private static IllegalStateException badFileCharacter(
      SkillSource source, String path, String character, int index) {
    return new IllegalStateException(
        ("%s: file '%s' has a character a skill URI cannot carry unencoded ('%s' at index %d);"
                + " rename it using letters, digits and - . _ ~ ! $ & ' ( ) * + , ; =")
            .formatted(subject(source), safe(path), character, index));
  }

  // ------------------------------------------------------------------ across skills

  private static Map<String, SkillSource> byPath(List<SkillSource> sources) {
    Map<String, SkillSource> byPath = new HashMap<>();
    for (SkillSource source : sources) {
      SkillSource first = byPath.putIfAbsent(source.path(), source);
      if (first != null) {
        throw new IllegalStateException(
            "Skill path '%s' is served twice: %s and %s; keep one"
                .formatted(safe(source.path()), first.origin(), source.origin()));
      }
    }
    return byPath;
  }

  /**
   * Requires every skill that encloses {@code source} to list its {@code SKILL.md}, so the two come
   * from one location and the outer manifest is complete.
   */
  private static void checkNesting(SkillSource source, Map<String, SkillSource> byPath) {
    String path = source.path();
    for (int slash = path.lastIndexOf('/'); slash > 0; slash = path.lastIndexOf('/', slash - 1)) {
      SkillSource outer = byPath.get(path.substring(0, slash));
      String relative = path.substring(slash + 1) + "/" + SKILL_MD;
      if (outer != null && outer.files().stream().noneMatch(f -> f.path().equals(relative))) {
        throw new IllegalStateException(
            ("%s lies inside skill '%s' (%s) but is not among its files; keep a skill and the"
                    + " skills inside it in one location")
                .formatted(subject(source), safe(outer.path()), outer.origin()));
      }
    }
  }

  private static void warnSharedNames(List<SkillSource> sources) {
    Map<String, String> firstPathByName = new LinkedHashMap<>();
    for (SkillSource source : sources) {
      String name = (String) source.frontmatter().get(NAME);
      String first = firstPathByName.putIfAbsent(name, source.path());
      if (first != null) {
        LOG.warn(
            "Skills '{}' and '{}' share the name '{}'; hosts tell them apart by URI",
            first,
            source.path(),
            name);
      }
    }
  }

  // ------------------------------------------------------------------ helpers

  private static String subject(SkillSource source) {
    return "Skill '%s' (%s)".formatted(safe(source.path()), source.origin());
  }

  private static String lastSegment(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static int codePoints(String value) {
    return value.codePointCount(0, value.length());
  }

  /** Replaces control characters, so an author's file name cannot forge log lines. */
  private static String safe(String value) {
    return value.replaceAll("\\p{Cntrl}", "?");
  }
}
