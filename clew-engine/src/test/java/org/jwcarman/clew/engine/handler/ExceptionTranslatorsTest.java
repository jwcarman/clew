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

package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.error.TranslatedError;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ExceptionTranslatorsTest {

  static class Parent extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;
  }

  static class Child extends Parent {
    @Serial private static final long serialVersionUID = 1L;
  }

  static class Grandchild extends Child {
    @Serial private static final long serialVersionUID = 1L;
  }

  private final ClewExceptionTranslator<Parent> forParent =
      ClewExceptionTranslator.of(Parent.class, e -> ToolError.of("parent"));
  private final ClewExceptionTranslator<Child> forChild =
      ClewExceptionTranslator.of(Child.class, e -> ToolError.of("child"));
  private final ClewExceptionTranslator<Child> secondForChild =
      ClewExceptionTranslator.of(Child.class, e -> ToolError.of("second child"));

  @Nested
  class Resolution {

    @Test
    void an_exact_match_is_found() {
      var translators = new ExceptionTranslators(List.of(forParent));

      assertThat(translators.find(Parent.class).orElseThrow()).isSameAs(forParent);
    }

    @Test
    void the_nearest_superclass_wins_over_a_farther_one() {
      var translators = new ExceptionTranslators(List.of(forParent, forChild));

      assertThat(translators.find(Grandchild.class).orElseThrow()).isSameAs(forChild);
    }

    @Test
    void the_nearest_superclass_wins_regardless_of_list_order() {
      var translators = new ExceptionTranslators(List.of(forChild, forParent));

      assertThat(translators.find(Grandchild.class).orElseThrow()).isSameAs(forChild);
    }

    @Test
    void for_the_same_type_the_first_in_the_list_wins() {
      var translators = new ExceptionTranslators(List.of(forChild, secondForChild));

      assertThat(translators.find(Child.class).orElseThrow()).isSameAs(forChild);
    }

    @Test
    void no_match_is_empty() {
      var translators = new ExceptionTranslators(List.of(forChild));

      assertThat(translators.find(Parent.class)).isEmpty();
    }

    @Test
    void an_empty_registry_is_valid() {
      var translators = new ExceptionTranslators(List.of());

      assertThat(translators.find(RuntimeException.class)).isEmpty();
      assertThat(translators.translate(new RuntimeException())).isEmpty();
    }

    @Test
    void a_translator_for_runtime_exception_catches_subclasses() {
      var catchAll =
          ClewExceptionTranslator.of(RuntimeException.class, e -> ToolError.of("any runtime"));
      var translators = new ExceptionTranslators(List.of(catchAll));

      assertThat(translators.find(IllegalArgumentException.class).orElseThrow()).isSameAs(catchAll);
      assertThat(translators.find(Exception.class)).isEmpty();
    }

    @Test
    void repeated_lookups_are_stable() {
      var translators = new ExceptionTranslators(List.of(forParent, forChild));

      var first = translators.find(Grandchild.class).orElseThrow();
      var second = translators.find(Grandchild.class).orElseThrow();

      assertThat(second).isSameAs(first).isSameAs(forChild);
      assertThat(translators.find(Parent.class).orElseThrow()).isSameAs(forParent);
    }

    @Test
    void a_later_change_to_the_given_list_does_not_affect_the_registry() {
      var given = new ArrayList<ClewExceptionTranslator<?>>(List.of(forParent));
      var translators = new ExceptionTranslators(given);
      given.clear();

      assertThat(translators.find(Parent.class)).isPresent();
    }
  }

  @Nested
  class Construction {

    @Test
    void a_null_element_is_rejected() {
      List<ClewExceptionTranslator<?>> given = Arrays.asList(forParent, null);

      assertThatThrownBy(() -> new ExceptionTranslators(given))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void a_null_exception_type_is_rejected() {
      ClewExceptionTranslator<RuntimeException> typeless =
          new ClewExceptionTranslator<>() {
            @Override
            public Class<RuntimeException> exceptionType() {
              return null;
            }

            @Override
            public TranslatedError translate(RuntimeException exception) {
              return ToolError.of("x");
            }
          };
      List<ClewExceptionTranslator<?>> given = List.of(typeless);

      assertThatThrownBy(() -> new ExceptionTranslators(given))
          .isInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Translating {

    @Test
    void translate_applies_the_matching_translator() {
      var translators = new ExceptionTranslators(List.of(forParent, forChild));

      TranslatedError translated = translators.translate(new Grandchild()).orElseThrow();

      assertThat(translated).isEqualTo(ToolError.of("child"));
    }

    @Test
    void translate_is_empty_when_nothing_matches() {
      var translators = new ExceptionTranslators(List.of(forChild));

      assertThat(translators.translate(new Parent())).isEmpty();
    }
  }
}
