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

import java.util.List;
import org.springframework.core.io.Resource;

/**
 * A skill folder found under a configured location: a folder holding {@code SKILL.md}.
 *
 * @param path the folder's path relative to the location's root, {@code /}-joined ({@code
 *     acme/billing/refunds})
 * @param origin the folder's URL, for logs and error messages
 * @param files every file below the folder, nested skills' files included, ordered by path
 */
public record FoundSkill(String path, String origin, List<Entry> files) {

  public FoundSkill {
    files = List.copyOf(files);
  }

  /**
   * One file of a skill.
   *
   * @param path the file's path relative to the skill folder, {@code /}-joined from the names as
   *     listed: never a platform separator, never percent-encoded
   * @param resource the file
   * @param classpathPath the file's path from the classpath root for a {@code classpath:} or {@code
   *     classpath*:} location ({@code labyrinth-skills/labyrinth-guide/SKILL.md}), otherwise null
   */
  public record Entry(String path, Resource resource, String classpathPath) {}
}
