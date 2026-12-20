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
 * The MCP 2026-07-28 wire types, one record per type of the spec's schema, in one subpackage per
 * spec area: {@code server}, {@code content}, {@code tool}, {@code prompt}, {@code resource},
 * {@code completion}, {@code elicitation} and {@code task}. This package holds the types the areas
 * share: annotations, icons, roles, result types, cache scopes, the input-required result and
 * progress notifications.
 *
 * <p><strong>Public API.</strong> Together with {@code clew-api} these packages are clew's semver
 * contract. Tools, prompts, resources and completers return their content and result types; build
 * them with the static factories (such as {@code TextContent.of}, {@code CallToolResult.of} and
 * {@code GetPromptResult.of}) rather than the canonical constructors, which gain a parameter
 * whenever the spec adds a field. A factory takes the required fields only; each optional field has
 * a {@code with} method that returns a copy.
 */
package org.jwcarman.clew.model;
