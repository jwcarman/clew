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

import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerNamesTest {

  static class Handlers {
    public String getWeather() {
      return "";
    }

    public String getURLForId() {
      return "";
    }

    public String lookup() {
      return "";
    }
  }

  private static Method method(String name) throws NoSuchMethodException {
    return Handlers.class.getMethod(name);
  }

  @Nested
  class Default_name {

    @Test
    void default_name_is_kebab_case_of_method_name() throws NoSuchMethodException {
      assertThat(HandlerNames.defaultName(method("getWeather"))).isEqualTo("get-weather");
    }

    @Test
    void acronyms_become_one_kebab_word() throws NoSuchMethodException {
      assertThat(HandlerNames.defaultName(method("getURLForId"))).isEqualTo("get-url-for-id");
    }

    @Test
    void a_single_word_is_unchanged() throws NoSuchMethodException {
      assertThat(HandlerNames.defaultName(method("lookup"))).isEqualTo("lookup");
    }
  }

  @Nested
  class Declared_or_default {

    @Test
    void an_empty_declared_name_means_the_default() throws NoSuchMethodException {
      assertThat(HandlerNames.nameOrDefault("", method("getWeather"))).isEqualTo("get-weather");
    }

    @Test
    void a_declared_name_wins() throws NoSuchMethodException {
      assertThat(HandlerNames.nameOrDefault("explicit", method("getWeather")))
          .isEqualTo("explicit");
    }
  }
}
