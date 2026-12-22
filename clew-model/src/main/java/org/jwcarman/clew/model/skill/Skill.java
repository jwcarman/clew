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
package org.jwcarman.clew.model.skill;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

/**
 * Extension type {@code Skill} (ext-skills v0.1.0): one skill a server serves.
 *
 * @param uri the skill's {@code SKILL.md} URI, {@code skill://<skill-path>/SKILL.md}
 * @param frontmatter the {@code SKILL.md} YAML frontmatter, verbatim and in source order, explicit
 *     nulls included. The tree is held as given, not copied, so it must not be changed afterwards
 * @param resources the complete manifest: every file of the skill, {@code SKILL.md} and nested
 *     skills' files included, never split across pages. The spec also allows {@code "dynamic"}
 *     here; clew never sends it, and supporting dynamic skills later will change this component's
 *     type
 * @param meta the {@code _meta} member
 */
@JsonInclude(Include.NON_NULL)
public record Skill(
    String uri,
    ObjectNode frontmatter,
    List<SkillResource> resources,
    @JsonProperty("_meta") Map<String, Object> meta) {}
