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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Defaults and choices for an elicitation form that are known only when the handler runs, passed to
 * {@link ClewContext#elicit(String, String, Class, ElicitOptions)} or {@link
 * ClewContext#elicitOrThrow(String, String, Class, ElicitOptions)}. They are merged into the form
 * the record's type gives, per call. A default here overrides one from a Swagger
 * {@code @Schema(defaultValue)}.
 *
 * <p>Options are immutable: each method returns a new instance. Two options with the same defaults
 * and choices are equal. Components are named as the record names them.
 *
 * <pre>{@code
 * record Trip(String city, int count, List<String> extras) {}
 *
 * ElicitOptions options =
 *     ElicitOptions.create()
 *         .defaultValue("count", 3)
 *         .choices("city", List.of(Choice.of("cle", "Cleveland"), Choice.of("cin", "Cincinnati")))
 *         .choices("extras", List.of(Choice.of("bag"), Choice.of("meal")));
 * Trip trip = ctx.elicitOrThrow("trip", "Plan your trip", Trip.class, options);
 * }</pre>
 *
 * <p>Choices apply to a {@code String} component (the user picks one) and to a {@code List<String>}
 * or {@code Set<String>} component (the user picks any number), also inside an {@code Optional}. An
 * answer outside the choices is rejected like any other invalid answer. Options are checked when
 * the elicit runs: a component that does not exist, choices on another kind of component, or a
 * default that does not fit the component fail with an {@link IllegalArgumentException} naming the
 * record and the component.
 *
 * <p>A default is held by the options as given, so use immutable values (strings, numbers, enum
 * constants, dates, {@code List.of} and the like): a value changed after it is set changes the
 * form. Each distinct options value costs one schema compile in the elicit it is passed to, so
 * options built from per-call data (a different default for every request) are compiled each time;
 * the engine keeps only the latest few.
 *
 * <p>Options are not part of the elicit's identity, so they may differ from one round of a request
 * to the next: an answer already recorded stands.
 *
 * <p>A default is converted with the application's {@code JsonMapper}, as the answer is, so a
 * {@code LocalDate} default or an enum constant default is written as that mapper writes it.
 *
 * @param defaults the default of each component named, by component name
 * @param choices the choices of each component named, by component name
 */
public record ElicitOptions(Map<String, Object> defaults, Map<String, List<Choice>> choices) {

  private static final String COMPONENT = "component";
  private static final ElicitOptions EMPTY = new ElicitOptions(Map.of(), Map.of());

  /** Copies both maps, so the options cannot change under the caller. Prefer {@link #create()}. */
  public ElicitOptions {
    defaults = Collections.unmodifiableMap(new LinkedHashMap<>(defaults));
    Map<String, List<Choice>> copy = new LinkedHashMap<>();
    choices.forEach((component, list) ->
        copy.put(Objects.requireNonNull(component, COMPONENT), List.copyOf(list)));
    choices = Collections.unmodifiableMap(copy);
    defaults.forEach((component, value) -> {
      Objects.requireNonNull(component, COMPONENT);
      Objects.requireNonNull(value, "default of " + component);
    });
  }

  /**
   * Returns options with no defaults and no choices, the starting point for the {@code with}-style
   * methods.
   *
   * <pre>{@code
   * ElicitOptions options = ElicitOptions.create().defaultValue("count", 3);
   * }</pre>
   *
   * @return empty options
   */
  public static ElicitOptions create() {
    return EMPTY;
  }

  /**
   * Returns a copy that offers {@code value} as the default of {@code component}; a default set
   * earlier for the same component is replaced.
   *
   * <pre>{@code
   * ElicitOptions.create().defaultValue("count", 3).defaultValue("flag", true)
   * }</pre>
   *
   * @param component the record component's name
   * @param value the default, which should be an immutable value; it must fit the component's type
   *     and its constraints (such as {@code @Size}), and be one of the choices if the component has
   *     choices; a multi-select takes a collection of strings
   * @return the new options
   */
  public ElicitOptions defaultValue(String component, Object value) {
    Objects.requireNonNull(component, COMPONENT);
    Objects.requireNonNull(value, "value");
    Map<String, Object> next = new LinkedHashMap<>(defaults);
    next.put(component, value);
    return new ElicitOptions(next, choices);
  }

  /**
   * Returns a copy that limits {@code component} to {@code options}, shown with their titles; a set
   * of choices given earlier for the same component is replaced. On a {@code String} component the
   * user picks one, on a {@code List<String>} or {@code Set<String>} any number.
   *
   * <pre>{@code
   * ElicitOptions.create()
   *     .choices("city", List.of(Choice.of("cle", "Cleveland"), Choice.of("cin", "Cincinnati")))
   * }</pre>
   *
   * @param component the record component's name
   * @param options the choices: at least one, with distinct values
   * @return the new options
   */
  public ElicitOptions choices(String component, List<Choice> options) {
    Objects.requireNonNull(component, COMPONENT);
    Objects.requireNonNull(options, "options");
    Map<String, List<Choice>> next = new LinkedHashMap<>(choices);
    next.put(component, options);
    return new ElicitOptions(defaults, next);
  }

  /**
   * Whether there are no defaults and no choices.
   *
   * <pre>{@code
   * ElicitOptions.create().isEmpty() // true
   * }</pre>
   *
   * @return true if nothing is set
   */
  public boolean isEmpty() {
    return defaults.isEmpty() && choices.isEmpty();
  }
}
