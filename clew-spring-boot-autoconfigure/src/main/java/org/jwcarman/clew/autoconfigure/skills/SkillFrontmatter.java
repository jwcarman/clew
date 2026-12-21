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

package org.jwcarman.clew.autoconfigure.skills;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.events.AliasEvent;
import org.snakeyaml.engine.v2.events.CollectionStartEvent;
import org.snakeyaml.engine.v2.events.Event;
import org.snakeyaml.engine.v2.events.NodeEvent;
import org.snakeyaml.engine.v2.events.ScalarEvent;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * Reads the YAML frontmatter of a {@code SKILL.md} so that every host reads it alike.
 *
 * <p>The YAML is read from SnakeYAML Engine's parse events, and plain scalars are resolved by the
 * YAML 1.2 core schema. Hosts differ: some read YAML 1.1, which turns {@code yes} into a boolean,
 * {@code 010} into 8 and {@code 2026-01-01} into a timestamp; some (Jackson's YAML module) read the
 * YAML 1.2 JSON schema, which turns {@code True}, {@code +3} and {@code .5} into strings. A plain
 * scalar must read the same under all three, so the only non-strings accepted are lowercase {@code
 * null}, {@code true} and {@code false}, JSON integers and JSON floats with a fraction. A plain
 * scalar that some host would read differently, a value that is not a finite number, and the YAML
 * features a host may not share (anchors, aliases, merge keys, tags, more than one document) are
 * refused with a message that says how to fix the file.
 */
public final class SkillFrontmatter {

  private static final String DELIMITER = "---";

  private static final Pattern CLOSING = Pattern.compile("---[ \t]*");

  /** The YAML 1.1 timestamp. */
  private static final Pattern DATE =
      Pattern.compile(
          "[0-9]{4}-[0-9]{2}-[0-9]{2}"
              + "|[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}([Tt]|[ \t]+)[0-9]{1,2}:[0-9]{2}:[0-9]{2}"
              + "(\\.[0-9]*)?([ \t]*(Z|[-+][0-9]{1,2}(:[0-9]{2})?))?");

  /** Plain scalars that YAML 1.1 and the YAML 1.2 core schema read differently. */
  private static final Pattern AMBIGUOUS =
      Pattern.compile(
          "y|Y|yes|Yes|YES|n|N|no|No|NO|on|On|ON|off|Off|OFF"
              + "|[-+]?0[0-9_]+"
              + "|0o[0-7]+"
              + "|[-+]?0b[01_]+"
              + "|[-+]0x[0-9a-fA-F_]+"
              + "|0x[0-9a-fA-F_]*_[0-9a-fA-F_]*"
              + "|[-+]?[0-9][0-9_]*_[0-9_]*(\\.[0-9_]*([eE][-+][0-9]+)?)?"
              + "|[-+]?[0-9][0-9_]*\\.[0-9_]*_[0-9_]*([eE][-+][0-9]+)?"
              + "|\\.[0-9][0-9_]*_[0-9_]*([eE][-+][0-9]+)?"
              + "|[-+]\\.[0-9]+([eE][-+]?[0-9]+)?"
              + "|[-+]?[0-9][0-9_]*(:[0-5]?[0-9])+(\\.[0-9_]*)?"
              + "|=");

  /**
   * The non-string plain scalars that the YAML 1.2 core schema, the YAML 1.2 JSON schema and YAML
   * 1.1 all read alike: empty, lowercase null and booleans, JSON integers, and JSON floats with a
   * fraction and, if any, a signed exponent.
   */
  private static final Pattern AGREED =
      Pattern.compile(
          "|null|true|false"
              + "|-?(0|[1-9][0-9]*)"
              + "|-?(0|[1-9][0-9]*)\\.[0-9]+([eE][-+][0-9]+)?");

  /** A float with a '.' and a signed exponent, which every host reads as a float. */
  private static final Pattern UNAMBIGUOUS_EXPONENT = Pattern.compile(".*\\..*[eE][-+][0-9]+");

  private static final Pattern NOT_FINITE =
      Pattern.compile("[-+]?\\.(inf|Inf|INF)|\\.(nan|NaN|NAN)");

  private static final Pattern NULL = Pattern.compile("null|Null|NULL|");
  private static final Pattern TRUE = Pattern.compile("true|True|TRUE");
  private static final Pattern FALSE = Pattern.compile("false|False|FALSE");
  private static final Pattern INT = Pattern.compile("[-+]?[0-9]+");
  private static final Pattern HEX = Pattern.compile("0x[0-9a-fA-F]+");
  private static final Pattern FLOAT =
      Pattern.compile("[-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?");

  /** Read as null by the YAML 1.2 core schema, but as the string "~" by Jackson's YAML module. */
  private static final String TILDE = "~";

  private static final String STANDARD_TAG_PREFIX = "tag:yaml.org,2002:";

  private SkillFrontmatter() {}

  /**
   * Reads the frontmatter of a {@code SKILL.md}.
   *
   * @param skillMd the whole {@code SKILL.md}
   * @param file the file, as messages name it
   * @return the frontmatter, keys in the author's order; values are {@code String}, {@code Long} or
   *     {@code BigInteger}, a finite {@code Double}, {@code Boolean}, {@code null}, or lists and
   *     maps of the same
   * @throws IllegalStateException if the frontmatter is missing, malformed, or could be read
   *     differently by another host
   */
  public static Map<String, Object> parse(String skillMd, String file) {
    String yaml = split(skillMd, file);
    Iterator<Event> events = new Parse(LoadSettings.builder().build()).parseString(yaml).iterator();
    return new Reader(file, yaml, events).read();
  }

  private static String split(String skillMd, String file) {
    if (skillMd.startsWith("﻿")) {
      throw new IllegalStateException(
          file + " starts with a byte order mark; save it as UTF-8 without one");
    }
    int start;
    if (skillMd.startsWith(DELIMITER + "\n")) {
      start = DELIMITER.length() + 1;
    } else if (skillMd.startsWith(DELIMITER + "\r\n")) {
      start = DELIMITER.length() + 2;
    } else {
      throw new IllegalStateException(
          file + " must begin with a '---' line, then YAML frontmatter, then a '---' line");
    }
    int lineStart = start;
    while (lineStart < skillMd.length()) {
      int newline = skillMd.indexOf('\n', lineStart);
      int lineEnd = newline < 0 ? skillMd.length() : newline;
      String line = skillMd.substring(lineStart, lineEnd);
      if (line.endsWith("\r")) {
        line = line.substring(0, line.length() - 1);
      }
      if (CLOSING.matcher(line).matches()) {
        return skillMd.substring(start, lineStart);
      }
      lineStart = lineEnd + 1;
    }
    throw new IllegalStateException(file + ": the frontmatter has no closing '---' line");
  }

  /** Builds the frontmatter tree from parse events, refusing what hosts could read differently. */
  private static final class Reader {

    private final String file;
    private final String yaml;
    private final Iterator<Event> events;

    private Reader(String file, String yaml, Iterator<Event> events) {
      this.file = file;
      this.yaml = yaml;
      this.events = events;
    }

    private Map<String, Object> read() {
      next(); // stream start
      Event first = next();
      if (first.getEventId() == Event.ID.StreamEnd) {
        throw new IllegalStateException(
            file + ": the frontmatter is empty; add name and description");
      }
      Event root = next();
      if (root.getEventId() != Event.ID.MappingStart) {
        throw new IllegalStateException(
            file + ": the frontmatter must be a mapping of keys to values");
      }
      checkNode(root);
      Map<String, Object> frontmatter = readMapping();
      next(); // document end
      if (next().getEventId() == Event.ID.DocumentStart) {
        throw new IllegalStateException(
            file + ": only one YAML document is allowed in the frontmatter");
      }
      return frontmatter;
    }

    private Map<String, Object> readMapping() {
      Map<String, Object> map = new LinkedHashMap<>();
      Event event = next();
      while (event.getEventId() != Event.ID.MappingEnd) {
        String key = readKey(event);
        if (map.containsKey(key)) {
          throw refused(event, "key '" + key + "' appears twice");
        }
        map.put(key, readValue(next(), key));
        event = next();
      }
      return map;
    }

    private List<Object> readSequence(String key) {
      List<Object> list = new ArrayList<>();
      Event event = next();
      while (event.getEventId() != Event.ID.SequenceEnd) {
        list.add(readValue(event, key));
        event = next();
      }
      return list;
    }

    private String readKey(Event event) {
      checkNode(event);
      if (!(event instanceof ScalarEvent scalar)) {
        int end = skipCollection();
        throw refused(event, "key " + written(event, end) + " is not a string; quote it");
      }
      String key = scalar.getValue();
      if (!scalar.isPlain()) {
        return key;
      }
      if (key.equals("<<")) {
        throw refused(event, "merge keys (<<) are not allowed; write the keys out");
      }
      if (key.equals(TILDE)) {
        throw refused(event, "key '~' is read differently by YAML hosts; quote it");
      }
      if (DATE.matcher(key).matches() || isAmbiguous(key)) {
        throw refused(
            event,
            "key '" + key + "' is read differently by YAML 1.1 and YAML 1.2 hosts; quote it");
      }
      if (isNotFinite(key)) {
        throw refused(event, "key " + key + " is not a string; quote it");
      }
      if (isDisputed(key)) {
        throw refused(event, "key '" + key + "' is read differently by YAML hosts; quote it");
      }
      if (!(resolve(key) instanceof String)) {
        throw refused(event, "key " + key + " is not a string; quote it");
      }
      return key;
    }

    private Object readValue(Event event, String key) {
      checkNode(event);
      return switch (event) {
        case ScalarEvent scalar when scalar.isPlain() -> readPlain(scalar, key);
        case ScalarEvent scalar -> scalar.getValue();
        case CollectionStartEvent collection
            when collection.getEventId() == Event.ID.SequenceStart ->
            readSequence(key);
        default -> readMapping();
      };
    }

    private Object readPlain(ScalarEvent scalar, String key) {
      String value = scalar.getValue();
      String written = "'" + key + ": " + value + "'";
      if (value.equals(TILDE)) {
        throw refused(
            scalar, written + " is read differently by YAML hosts; write null or quote it");
      }
      if (DATE.matcher(value).matches()) {
        throw refused(
            scalar,
            written + " is an unquoted date, which YAML 1.1 hosts read as a timestamp; quote it");
      }
      if (isAmbiguous(value)) {
        throw refused(
            scalar, written + " is read differently by YAML 1.1 and YAML 1.2 hosts; quote it");
      }
      if (isNotFinite(value)) {
        throw refused(scalar, written + " is not a finite number; quote it");
      }
      if (isDisputed(value)) {
        throw refused(scalar, written + " is read differently by YAML hosts; quote it");
      }
      return resolve(value);
    }

    private void checkNode(Event event) {
      if (event instanceof AliasEvent) {
        throw refused(event, "anchors and aliases are not allowed; write the value out");
      }
      NodeEvent node = (NodeEvent) event;
      if (node.getAnchor().isPresent()) {
        throw refused(event, "anchors and aliases are not allowed; write the value out");
      }
      Optional<String> tag =
          switch (node) {
            case ScalarEvent scalar -> scalar.getTag();
            case CollectionStartEvent collection -> collection.getTag();
            default -> Optional.empty();
          };
      if (tag.isPresent()) {
        throw refused(event, "the tag '" + shorthand(tag.get()) + "' is not allowed; remove it");
      }
    }

    /** Skips the rest of a collection whose start event was just read; returns its end index. */
    private int skipCollection() {
      int depth = 1;
      Event event = null;
      while (depth > 0) {
        event = next();
        switch (event.getEventId()) {
          case MappingStart, SequenceStart -> depth++;
          case MappingEnd, SequenceEnd -> depth--;
          default -> {
            // a scalar or alias inside the collection
          }
        }
      }
      return event.getEndMark().orElseThrow().getIndex();
    }

    /** The source text of a node, from its start to the given code point index. */
    private String written(Event event, int end) {
      int[] codePoints = yaml.codePoints().toArray();
      int start = event.getStartMark().orElseThrow().getIndex();
      return new String(codePoints, start, end - start);
    }

    private Event next() {
      try {
        return events.next();
      } catch (MarkedYamlEngineException e) {
        int line = e.getProblemMark().orElseThrow().getLine() + 2;
        throw new IllegalStateException(file + ": line " + line + ": " + e.getProblem(), e);
      } catch (YamlEngineException e) {
        throw new IllegalStateException(file + ": " + e.getMessage(), e);
      }
    }

    private IllegalStateException refused(Event event, String problem) {
      int line = event.getStartMark().orElseThrow().getLine() + 2;
      return new IllegalStateException(file + ": line " + line + ": " + problem);
    }
  }

  private static String shorthand(String tag) {
    return tag.startsWith(STANDARD_TAG_PREFIX)
        ? "!!" + tag.substring(STANDARD_TAG_PREFIX.length())
        : tag;
  }

  private static boolean isAmbiguous(String plain) {
    if (AMBIGUOUS.matcher(plain).matches()) {
      return true;
    }
    return FLOAT.matcher(plain).matches()
        && (plain.indexOf('e') >= 0 || plain.indexOf('E') >= 0)
        && !UNAMBIGUOUS_EXPONENT.matcher(plain).matches();
  }

  /**
   * Whether the core schema reads a plain scalar as a non-string that some host reads otherwise.
   */
  private static boolean isDisputed(String plain) {
    return !AGREED.matcher(plain).matches() && !(resolve(plain) instanceof String);
  }

  private static boolean isNotFinite(String plain) {
    return NOT_FINITE.matcher(plain).matches()
        || (FLOAT.matcher(plain).matches()
            && !INT.matcher(plain).matches()
            && Double.isInfinite(Double.parseDouble(plain)));
  }

  /** Resolves a plain scalar that passed the refusals by the YAML 1.2 core schema. */
  private static Object resolve(String plain) {
    if (NULL.matcher(plain).matches()) {
      return null;
    }
    if (TRUE.matcher(plain).matches()) {
      return Boolean.TRUE;
    }
    if (FALSE.matcher(plain).matches()) {
      return Boolean.FALSE;
    }
    if (INT.matcher(plain).matches()) {
      return integer(new BigInteger(plain));
    }
    if (HEX.matcher(plain).matches()) {
      return integer(new BigInteger(plain.substring(2), 16));
    }
    if (FLOAT.matcher(plain).matches()) {
      return Double.parseDouble(plain);
    }
    return plain;
  }

  private static Object integer(BigInteger value) {
    if (value.bitLength() < Long.SIZE) {
      return value.longValueExact();
    }
    return value;
  }
}
