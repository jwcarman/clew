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

/**
 * Extension type {@code SkillResource} (ext-skills v0.1.0): one entry of a skill's manifest.
 *
 * @param uri the file's URI, {@code skill://<skill-path>/<file-path>}
 * @param digest {@code sha256:} followed by 64 lowercase hex digits, over the file's raw bytes
 * @param size the file's raw byte count
 */
@JsonInclude(Include.NON_NULL)
public record SkillResource(String uri, String digest, long size) {}
