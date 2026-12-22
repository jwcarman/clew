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
package org.jwcarman.clew.api.elicit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitResultTest {

  private static final String YES = "yes";

  private static String describe(ElicitResult<String> result) {
    return switch (result) {
      case ElicitResult.Accepted<String> accepted -> "accepted " + accepted.value();
      case ElicitResult.Declined<String> _ -> "declined";
      case ElicitResult.Cancelled<String> _ -> "cancelled";
    };
  }

  @Nested
  class Accepted {

    @Test
    void accepted_requires_a_value() {
      assertThatThrownBy(() -> new ElicitResult.Accepted<String>(null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("value");
    }

    @Test
    void accepted_carries_its_value() {
      assertThat(new ElicitResult.Accepted<>(YES).value()).isEqualTo(YES);
    }
  }

  @Nested
  class The_accepted_value {

    @Test
    void is_present_when_the_user_accepted() {
      ElicitResult<String> result = new ElicitResult.Accepted<>(YES);

      assertThat(result.accepted()).contains(YES);
    }

    @Test
    void is_empty_when_the_user_declined() {
      ElicitResult<String> result = new ElicitResult.Declined<>();

      assertThat(result.accepted()).isEmpty();
    }

    @Test
    void is_empty_when_the_user_cancelled() {
      ElicitResult<String> result = new ElicitResult.Cancelled<>();

      assertThat(result.accepted()).isEmpty();
    }
  }

  @Nested
  class Or_else_throw {

    @Test
    void or_else_throw_returns_the_accepted_value() {
      ElicitResult<String> result = new ElicitResult.Accepted<>(YES);

      assertThat(result.orElseThrow()).isEqualTo(YES);
    }

    @Test
    void or_else_throw_throws_declined() {
      ElicitResult<String> result = new ElicitResult.Declined<>();

      assertThatThrownBy(result::orElseThrow)
          .isExactlyInstanceOf(ClewElicitationDeclinedException.class)
          .hasMessage("The user declined the request")
          .extracting(e -> ((ClewElicitationDeclinedException) e).isCancelled())
          .isEqualTo(false);
    }

    @Test
    void or_else_throw_throws_cancelled() {
      ElicitResult<String> result = new ElicitResult.Cancelled<>();

      assertThatThrownBy(result::orElseThrow)
          .isExactlyInstanceOf(ClewElicitationDeclinedException.class)
          .hasMessage("The user cancelled the request")
          .extracting(e -> ((ClewElicitationDeclinedException) e).isCancelled())
          .isEqualTo(true);
    }
  }

  @Nested
  class Switching {

    @Test
    void a_switch_over_the_three_results_compiles_without_default() {
      assertThat(describe(new ElicitResult.Accepted<>("x"))).isEqualTo("accepted x");
      assertThat(describe(new ElicitResult.Declined<>())).isEqualTo("declined");
      assertThat(describe(new ElicitResult.Cancelled<>())).isEqualTo("cancelled");
    }
  }
}
