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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.completion.CompleteResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CompletionResultMapperTest {

  private final JsonMapper json = JsonMapper.builder().build();
  private final CompletionResultMapper mapper = new CompletionResultMapper(json);

  private JsonNode tree(Object value) {
    return json.valueToTree(value);
  }

  private static List<String> values(int count) {
    return IntStream.range(0, count).mapToObj(i -> "v" + i).toList();
  }

  @Nested
  class Lists {

    @Test
    void a_list_becomes_a_complete_result_without_paging_hints() {
      CompleteResult result = mapper.map(List.of("paris", "park"));

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.completion().values()).containsExactly("paris", "park");
      assertThat(result.completion().total()).isNull();
      assertThat(result.completion().hasMore()).isNull();
    }

    @Test
    void exactly_one_hundred_values_are_sent_whole() {
      CompleteResult result = mapper.map(values(100));

      assertThat(result.completion().values()).hasSize(100);
      assertThat(result.completion().hasMore()).isNull();
      assertThat(result.completion().total()).isNull();
    }

    @Test
    void over_one_hundred_values_are_cut_with_has_more() {
      CompleteResult result = mapper.map(values(101));

      assertThat(result.completion().values()).isEqualTo(values(100));
      assertThat(result.completion().hasMore()).isTrue();
      assertThat(result.completion().total()).isEqualTo(101);
    }

    @Test
    void an_empty_list_is_an_empty_result() {
      assertThat(mapper.map(List.of()).completion().values()).isEmpty();
    }

    @Test
    void a_list_holding_a_non_string_is_rejected() {
      List<Object> mixed = List.of("a", 1);

      assertThatThrownBy(() -> mapper.map(mixed)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Results {

    @Test
    void passthrough_keeps_total_and_has_more() {
      CompleteResult given =
          CompleteResult.of(List.of("paris", "park", "party"))
              .withTotal(150)
              .withHasMore(false)
              .withMeta(Map.of("k", "v"));

      CompleteResult result = mapper.map(given);

      assertThat(tree(result)).isEqualTo(tree(given));
    }

    @Test
    void a_null_result_type_becomes_complete() {
      CompleteResult given =
          new CompleteResult(null, null, new CompleteResult.Completion(List.of("a"), 3, true));

      CompleteResult result = mapper.map(given);

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.completion()).isEqualTo(given.completion());
    }

    @Test
    void an_oversized_result_is_cut_with_has_more_and_its_size_as_total() {
      CompleteResult given = CompleteResult.of(values(250)).withMeta(Map.of("k", "v"));

      CompleteResult result = mapper.map(given);

      assertThat(result.completion().values()).isEqualTo(values(100));
      assertThat(result.completion().hasMore()).isTrue();
      assertThat(result.completion().total()).isEqualTo(250);
      assertThat(tree(result.meta())).isEqualTo(tree(Map.of("k", "v")));
    }

    @Test
    void an_oversized_result_keeps_a_larger_total_of_its_own() {
      CompleteResult given = CompleteResult.of(values(120)).withTotal(5000).withHasMore(false);

      CompleteResult result = mapper.map(given);

      assertThat(result.completion().values()).hasSize(100);
      assertThat(result.completion().hasMore()).isTrue();
      assertThat(result.completion().total()).isEqualTo(5000);
    }

    @Test
    void an_oversized_result_with_a_smaller_total_reports_its_size() {
      CompleteResult given = CompleteResult.of(values(120)).withTotal(7);

      assertThat(mapper.map(given).completion().total()).isEqualTo(120);
    }
  }

  @Test
  void any_other_value_is_rejected() {
    assertThatThrownBy(() -> mapper.map("paris")).isInstanceOf(IllegalArgumentException.class);
  }

  /** A user value with a camelCase component. */
  record Origin(String sourceSystem) {}

  @Nested
  class User_values {

    private final JsonMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    @Test
    void meta_in_the_result_is_written_by_the_binding_mapper() {
      var result =
          CompleteResult.of(List.of("a"))
              .withHasMore(true)
              .withMeta(Map.of("origin", new Origin("db")));

      JsonNode wire = tree(new CompletionResultMapper(snakeCase).map(result));

      assertThat(wire.at("/_meta/origin/source_system").asString()).isEqualTo("db");
      assertThat(wire.at("/completion/hasMore").asBoolean()).isTrue();
      assertThat(wire.has("resultType")).isTrue();
    }
  }
}
