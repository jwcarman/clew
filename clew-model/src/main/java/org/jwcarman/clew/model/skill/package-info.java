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
 * The Skills extension ({@code io.modelcontextprotocol/skills}, ext-skills v0.1.0): skills, their
 * resource manifests, and the {@code skills/list}, {@code skills/get} and {@code
 * resources/directory/read} results.
 *
 * <p>These types mirror ext-skills v0.1.0 and follow the extension as it changes. In particular,
 * {@link org.jwcarman.clew.model.skill.Skill#resources()} is a list of files today and will change
 * shape when dynamic skills ({@code "resources": "dynamic"}) are supported.
 */
package org.jwcarman.clew.model.skill;
