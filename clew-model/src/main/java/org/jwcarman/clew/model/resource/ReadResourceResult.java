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
package org.jwcarman.clew.model.resource;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;

/**
 * Spec type {@code ReadResourceResult}: the result of {@code resources/read}.
 *
 * <p>Build one with {@link #of}, which sets {@code resultType} to {@link ResultType#COMPLETE},
 * {@code ttlMs} to 0 and {@code cacheScope} to {@link CacheScope#PRIVATE}, and change those or add
 * {@code _meta} with the {@code with} methods, which return a copy. The canonical constructor gains
 * a parameter whenever the spec adds a field.
 */
@JsonInclude(Include.NON_NULL)
public record ReadResourceResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    long ttlMs,
    CacheScope cacheScope,
    List<ResourceContents> contents) {

  /** Returns a complete, uncached, private result with the given contents. */
  public static ReadResourceResult of(ResourceContents... contents) {
    return of(List.of(contents));
  }

  /** Returns a complete, uncached, private result with the given contents. */
  public static ReadResourceResult of(List<? extends ResourceContents> contents) {
    return new ReadResourceResult(
        null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, List.copyOf(contents));
  }

  /** Returns a copy with the given cache lifetime hint, in milliseconds. */
  public ReadResourceResult withTtlMs(long ttlMs) {
    return new ReadResourceResult(meta, resultType, ttlMs, cacheScope, contents);
  }

  /** Returns a copy with the given cache scope. */
  public ReadResourceResult withCacheScope(CacheScope cacheScope) {
    return new ReadResourceResult(meta, resultType, ttlMs, cacheScope, contents);
  }

  /** Returns a copy with the given {@code _meta}. */
  public ReadResourceResult withMeta(Map<String, Object> meta) {
    return new ReadResourceResult(meta, resultType, ttlMs, cacheScope, contents);
  }
}
