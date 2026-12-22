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
 * MCP Skills: the {@code io.modelcontextprotocol/skills} extension. {@link SkillSource} is a skill
 * as autoconfigure hands it over, {@link SkillFile} one of its files, {@link SkillMimeTypes} labels
 * each file, and {@link SkillCatalog} holds what the server serves: manifests, files and folders.
 *
 * <p><strong>Internal.</strong> This package is not part of clew's API: it may change in any minor
 * version, without notice. Write against {@code clew-api} and {@code clew-model} instead.
 */
package org.jwcarman.clew.engine.skill;
