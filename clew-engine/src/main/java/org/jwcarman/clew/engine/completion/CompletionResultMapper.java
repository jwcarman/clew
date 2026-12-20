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
package org.jwcarman.clew.engine.completion;

import java.util.ArrayList;
import java.util.List;
import org.jwcarman.clew.engine.handler.internal.UserValues;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.completion.CompleteResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Maps a completer's return value to the {@link CompleteResult} sent to the client, enforcing the
 * spec's limit of {@value #MAX_VALUES} values: a longer list is cut to its first {@value
 * #MAX_VALUES}, with {@code hasMore} true and {@code total} the number of values there were (or the
 * result's own {@code total}, if larger). The values of the result's {@code _meta} are written to
 * JSON trees by the binding mapper.
 */
public final class CompletionResultMapper {

  private final UserValues userValues;

  /** Creates a mapper whose user values inside the result are written by {@code binding}. */
  public CompletionResultMapper(ObjectMapper binding) {
    this.userValues = new UserValues(binding);
  }

  /** The most values a {@code CompleteResult} may carry (spec {@code CompleteResult.values}). */
  public static final int MAX_VALUES = 100;

  /**
   * Maps a completer's non-null return value, a list of strings or a {@link CompleteResult}; a
   * result's null {@code resultType} becomes {@code complete}.
   *
   * @throws IllegalArgumentException if the value is not of a type a completer may return, or a
   *     list holds anything but strings
   */
  public CompleteResult map(Object value) {
    return switch (value) {
      case CompleteResult result ->
          capped(withResultType(result.withMeta(userValues.meta(result.meta()))));
      case List<?> values -> capped(CompleteResult.of(strings(values)));
      default ->
          throw new IllegalArgumentException(
              "A completer cannot return a " + value.getClass().getName());
    };
  }

  private static CompleteResult withResultType(CompleteResult result) {
    return result.resultType() == null
        ? new CompleteResult(result.meta(), ResultType.COMPLETE, result.completion())
        : result;
  }

  private static CompleteResult capped(CompleteResult result) {
    CompleteResult.Completion completion = result.completion();
    List<String> values = completion.values();
    if (values.size() <= MAX_VALUES) {
      return result;
    }
    Integer total = completion.total();
    int reported = total == null ? values.size() : Math.max(total, values.size());
    return new CompleteResult(
        result.meta(),
        result.resultType(),
        new CompleteResult.Completion(List.copyOf(values.subList(0, MAX_VALUES)), reported, true));
  }

  private static List<String> strings(List<?> values) {
    List<String> strings = new ArrayList<>(values.size());
    for (Object value : values) {
      if (!(value instanceof String string)) {
        throw new IllegalArgumentException(
            "A completer's list holds a "
                + (value == null ? "null" : value.getClass().getName())
                + ", not a String");
      }
      strings.add(string);
    }
    return strings;
  }
}
