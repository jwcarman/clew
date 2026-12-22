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

import java.util.Collection;
import java.util.function.Function;
import org.jwcarman.clew.api.ClewInteractiveContext;

/**
 * Choices and defaults known only when the handler runs, merged into the form of one elicit: the
 * customizer passed to the four-argument {@link ClewInteractiveContext} {@code elicit} receives
 * one. Components are named as the record names them.
 *
 * <pre>{@code
 * record Trip(String city, int count, List<String> extras) {}
 *
 * Trip trip =
 *     ctx.elicit("trip", "Plan your trip", Trip.class, form -> form
 *             .choose("city", cities, City::code, City::name)
 *             .choose("extras", List.of("bag", "meal"), extra -> extra)
 *             .defaultValue("count", 3))
 *         .orElseThrow();
 * }</pre>
 *
 * <p>Choices apply to a {@code String} or enum component (the user picks one) and to a {@code List}
 * or {@code Set} of strings or of an enum (the user picks any number), also inside an {@code
 * Optional}. On an enum component they offer a subset of its constants, by the values the
 * application's {@code JsonMapper} writes. An enum component with no choices offers every constant,
 * each titled by the Swagger {@code @Schema(title)} on the constant, or by its name. A {@code List}
 * or {@code Set} of strings is asked for only with choices. An answer outside the choices is
 * rejected like any other invalid answer.
 *
 * <p>Everything is checked when the elicit asks or takes the answer: a component the record does
 * not have, choices on another kind of component, no choices or repeated values, or a default that
 * does not fit fail with an {@link IllegalArgumentException} naming the record and the component. A
 * later call for the same component replaces an earlier one.
 *
 * <p>Values and defaults are written with the application's {@code JsonMapper}, as the answer is
 * read, so a {@code LocalDate} default or an enum constant is written as that mapper writes it. The
 * form is built per call, so choices and defaults may differ from one round of a request to the
 * next. An answer is checked against the choices of the round that receives it; once recorded, it
 * stands, and a later round replays it without building the form.
 *
 * <p>Clew implements this interface; do not implement it yourself.
 */
public interface ElicitForm {

  /**
   * Offers {@code items} as the choices of {@code component}, each shown with its title.
   *
   * <pre>{@code
   * form.choose("city", cities, City::code, City::name)
   * }</pre>
   *
   * @param component the record component's name
   * @param items the items offered: at least one, with distinct values
   * @param value the value of an item: what the answer carries and the record receives, written by
   *     the application's {@code JsonMapper} as a string (a {@code String} or an enum constant)
   * @param title the text the form shows for an item
   * @param <T> the item type
   * @return this form
   */
  <T> ElicitForm choose(
      String component, Collection<T> items, Function<T, ?> value, Function<T, String> title);

  /**
   * Offers {@code items} as the choices of {@code component}, each titled by its value's text, as
   * the application's {@code JsonMapper} writes it.
   *
   * <pre>{@code
   * form.choose("extras", List.of("bag", "meal"), extra -> extra)
   * }</pre>
   *
   * @param component the record component's name
   * @param items the items offered: at least one, with distinct values
   * @param value the value of an item, as for {@link #choose(String, Collection, Function,
   *     Function)}
   * @param <T> the item type
   * @return this form
   */
  <T> ElicitForm choose(String component, Collection<T> items, Function<T, ?> value);

  /**
   * Offers {@code value} as the default of {@code component}, overriding a static Swagger
   * {@code @Schema(defaultValue)}.
   *
   * <pre>{@code
   * form.defaultValue("count", 3)
   * }</pre>
   *
   * @param component the record component's name
   * @param value the default: it must fit the component's type and its constraints (such as
   *     {@code @Size}), and be one of the choices if the component has choices; a multi-select
   *     takes a collection
   * @return this form
   */
  ElicitForm defaultValue(String component, Object value);
}
