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

import java.util.List;
import java.util.Map;

/**
 * A skill as found at startup: its path, its frontmatter and every file below its folder.
 *
 * @param path the skill path, as {@code acme/billing/refunds}; its last segment is the folder name
 * @param frontmatter the parsed frontmatter of its {@code SKILL.md}, every key in author order
 * @param files every file below the skill folder, with paths relative to it and separated by {@code
 *     /}: {@code SKILL.md} and the files of nested skills included
 * @param origin the URL of the skill folder, as logged
 */
public record SkillSource(
    String path, Map<String, Object> frontmatter, List<SkillFile> files, String origin) {}
