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
package org.jwcarman.clew.model.completion;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.model.ResultType;

/**
 * Spec type {@code CompleteResult}: the result of {@code completion/complete}.
 *
 * <p>Build one with {@link #of(List)}, which sets {@code resultType} to {@link
 * ResultType#COMPLETE}, and add the optional fields with the {@code with} methods, which return a
 * copy. The canonical constructor gains a parameter whenever the spec adds a field.
 */
@JsonInclude(Include.NON_NULL)
public record CompleteResult(
    @JsonProperty("_meta") Map<String, Object> meta, String resultType, Completion completion) {

  /** Spec {@code CompleteResult.completion}: the completion values and paging hints. */
  @JsonInclude(Include.NON_NULL)
  public record Completion(List<String> values, Integer total, Boolean hasMore) {}

  /** Returns a complete result with the given values (the spec allows at most 100). */
  public static CompleteResult of(List<String> values) {
    return new CompleteResult(
        null, ResultType.COMPLETE, new Completion(List.copyOf(values), null, null));
  }

  /** Returns a copy with the given total number of available values. */
  public CompleteResult withTotal(int total) {
    return new CompleteResult(
        meta, resultType, new Completion(completion.values(), total, completion.hasMore()));
  }

  /** Returns a copy saying whether more values exist beyond those returned. */
  public CompleteResult withHasMore(boolean hasMore) {
    return new CompleteResult(
        meta, resultType, new Completion(completion.values(), completion.total(), hasMore));
  }

  /** Returns a copy with the given {@code _meta}. */
  public CompleteResult withMeta(Map<String, Object> meta) {
    return new CompleteResult(meta, resultType, completion);
  }
}
