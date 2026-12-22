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

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds skill sources for tests. */
final class SkillFixtures {

  private SkillFixtures() {}

  /** A source at {@code path} whose origin is {@code file:/fixtures/<path>/}. */
  static SkillSource source(String path, Map<String, Object> frontmatter, SkillFile... files) {
    return source("file:/fixtures/" + path + "/", path, frontmatter, files);
  }

  /** A source at {@code path} with the given origin. */
  static SkillSource source(
      String origin, String path, Map<String, Object> frontmatter, SkillFile... files) {
    return new SkillSource(path, frontmatter, List.of(files), origin);
  }

  /** A file holding {@code text} as UTF-8. */
  static SkillFile file(String path, String text) {
    return file(path, text.getBytes(StandardCharsets.UTF_8));
  }

  /** A file holding {@code bytes}. */
  static SkillFile file(String path, byte[] bytes) {
    return new SkillFile(path, bytes);
  }

  /** A mutable frontmatter, in author order, with {@code name} and {@code description}. */
  static Map<String, Object> frontmatter(String name, String description) {
    Map<String, Object> frontmatter = new LinkedHashMap<>();
    frontmatter.put("name", name);
    frontmatter.put("description", description);
    return frontmatter;
  }
}
