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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.prompt.ClewPromptContext;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StringSourcedTest {

  enum Color {
    RED,
    GREEN
  }

  record Person(String name) {}

  static class Handlers {
    public String scalars(
        String name, int count, Optional<Color> color, UUID id, ClewPromptContext ctx) {
      return name + count + color + id + ctx;
    }

    public String withRecord(String name, Person person) {
      return name + person;
    }

    public String headed(String name, @ClewParam(header = "Tone") String tone) {
      return name + tone;
    }
  }

  /** Converts to a {@link Person} as well, as an application converter would. */
  static final class PersonConverter implements StringConverter {
    @Override
    public boolean canConvert(Type target) {
      return target == String.class || target == Person.class;
    }

    @Override
    public Object convert(String value, Type target) {
      return target == Person.class ? new Person(value) : value;
    }
  }

  private static HandlerMethod handler(String name) {
    Method method =
        Arrays.stream(Handlers.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return HandlerMethod.of(method, Handlers.class, "Prompt method", HandlerKind.PROMPT);
  }

  @Test
  void accepts_convertible_parameters_and_skips_the_context() {
    HandlerMethod handler = handler("scalars");
    StringConverter converter = new DefaultStringConverter();

    assertThatCode(() -> StringSourced.requireConvertible(handler, "Prompt method", converter))
        .doesNotThrowAnyException();
  }

  @Test
  void an_unconvertible_parameter_fails_startup_naming_the_method_and_the_parameter() {
    HandlerMethod handler = handler("withRecord");
    StringConverter converter = new DefaultStringConverter();

    assertThatThrownBy(() -> StringSourced.requireConvertible(handler, "Prompt method", converter))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("Prompt method " + Handlers.class.getName() + ".withRecord")
        .hasMessageContaining("'person'")
        .hasMessageContaining(Person.class.getName())
        .hasMessageContaining(DefaultStringConverter.class.getName());
  }

  @Test
  void a_header_parameter_fails_startup_naming_the_method_and_the_parameter() {
    HandlerMethod handler = handler("headed");
    StringConverter converter = new DefaultStringConverter();

    assertThatThrownBy(() -> StringSourced.requireConvertible(handler, "Prompt method", converter))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("Prompt method " + Handlers.class.getName() + ".headed")
        .hasMessageContaining("'tone'")
        .hasMessageContaining("@ClewParam(header = \"Tone\")")
        .hasMessageContaining("tool parameters only");
  }

  @Test
  void the_converter_in_use_decides() {
    HandlerMethod handler = handler("withRecord");
    StringConverter converter = new PersonConverter();

    assertThatCode(() -> StringSourced.requireConvertible(handler, "Prompt method", converter))
        .doesNotThrowAnyException();
  }
}
