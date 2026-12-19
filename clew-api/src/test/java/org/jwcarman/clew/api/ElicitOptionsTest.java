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
package org.jwcarman.clew.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitOptionsTest {

  private static final String CITY = "city";
  private static final Choice CLE = Choice.of("cle", "Cleveland");

  @Nested
  class Choices_of_one_value {

    @Test
    void a_choice_with_only_a_value_is_titled_with_it() {
      assertThat(Choice.of("Columbus")).isEqualTo(new Choice("Columbus", "Columbus"));
    }

    @Test
    void a_choice_has_a_value_and_a_title() {
      assertThat(CLE.value()).isEqualTo("cle");
      assertThat(CLE.title()).isEqualTo("Cleveland");
    }

    @Test
    void a_choice_needs_both_parts() {
      assertThatNullPointerException().isThrownBy(() -> Choice.of(null, "x"));
      assertThatNullPointerException().isThrownBy(() -> Choice.of("x", null));
    }
  }

  @Nested
  class Building {

    @Test
    void create_has_nothing_set() {
      ElicitOptions options = ElicitOptions.create();

      assertThat(options.isEmpty()).isTrue();
      assertThat(options.defaults()).isEmpty();
      assertThat(options.choices()).isEmpty();
    }

    @Test
    void each_call_returns_a_new_instance_and_leaves_the_old_one_alone() {
      ElicitOptions empty = ElicitOptions.create();

      ElicitOptions withDefault = empty.defaultValue("count", 3);
      ElicitOptions both = withDefault.choices(CITY, List.of(CLE));

      assertThat(empty.isEmpty()).isTrue();
      assertThat(withDefault.defaults()).isEqualTo(Map.of("count", 3));
      assertThat(withDefault.choices()).isEmpty();
      assertThat(both.defaults()).isEqualTo(Map.of("count", 3));
      assertThat(both.choices()).isEqualTo(Map.of(CITY, List.of(CLE)));
      assertThat(both.isEmpty()).isFalse();
    }

    @Test
    void a_later_call_for_the_same_component_replaces_the_earlier_one() {
      ElicitOptions options =
          ElicitOptions.create()
              .defaultValue("count", 3)
              .defaultValue("count", 4)
              .choices(CITY, List.of(CLE))
              .choices(CITY, List.of(Choice.of("cin")));

      assertThat(options.defaults()).containsEntry("count", 4);
      assertThat(options.choices().get(CITY)).containsExactly(Choice.of("cin"));
    }

    @Test
    void options_with_the_same_content_are_equal() {
      ElicitOptions first =
          ElicitOptions.create().defaultValue("count", 3).choices(CITY, List.of(CLE));
      ElicitOptions second =
          ElicitOptions.create().choices(CITY, List.of(CLE)).defaultValue("count", 3);

      assertThat(first)
          .isEqualTo(second)
          .hasSameHashCodeAs(second)
          .isNotEqualTo(first.defaultValue("count", 5));
    }

    @Test
    void the_lists_given_are_copied() {
      List<Choice> mine = new ArrayList<>(List.of(CLE));
      ElicitOptions options = ElicitOptions.create().choices(CITY, mine);

      mine.add(Choice.of("cin"));

      assertThat(options.choices().get(CITY)).containsExactly(CLE);
      Map<String, List<Choice>> choices = options.choices();
      Map<String, Object> defaults = options.defaults();
      List<Choice> none = List.of();

      assertThatThrownBy(() -> choices.put("x", none))
          .isInstanceOf(UnsupportedOperationException.class);
      assertThatThrownBy(() -> defaults.put("x", 1))
          .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void nothing_may_be_null() {
      ElicitOptions options = ElicitOptions.create();

      assertThatNullPointerException().isThrownBy(() -> options.defaultValue(null, 1));
      assertThatNullPointerException().isThrownBy(() -> options.defaultValue("x", null));
      assertThatNullPointerException().isThrownBy(() -> options.choices(null, List.of(CLE)));
      assertThatNullPointerException().isThrownBy(() -> options.choices(CITY, null));
    }

    @Test
    void the_constructor_rejects_a_choice_without_a_component() {
      Map<String, List<Choice>> choices = new HashMap<>();
      choices.put(null, List.of(CLE));

      assertThatNullPointerException()
          .isThrownBy(() -> new ElicitOptions(Map.of(), choices))
          .withMessage("component");
    }
  }
}
