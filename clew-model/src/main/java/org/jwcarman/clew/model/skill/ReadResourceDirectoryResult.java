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
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.resource.Resource;

/**
 * Extension type {@code ReadResourceDirectoryResult} (ext-skills v0.1.0): the result of {@code
 * resources/directory/read}, the entries of one skill directory.
 */
@JsonInclude(Include.NON_NULL)
public record ReadResourceDirectoryResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    long ttlMs,
    CacheScope cacheScope,
    List<Resource> resources,
    String nextCursor) {}
