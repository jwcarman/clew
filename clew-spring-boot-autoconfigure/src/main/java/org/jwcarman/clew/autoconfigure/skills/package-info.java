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

/**
 * MCP Skills loaded from the classpath and the file system: {@link
 * org.jwcarman.clew.autoconfigure.skills.SkillLocations} finds the skill folders under {@code
 * clew.skills.locations}, {@link org.jwcarman.clew.autoconfigure.skills.SkillFrontmatter} reads
 * each {@code SKILL.md}'s YAML frontmatter so that every host reads it alike, and {@link
 * org.jwcarman.clew.autoconfigure.skills.SkillLoader} reads the found skills into the catalog.
 */
package org.jwcarman.clew.autoconfigure.skills;
