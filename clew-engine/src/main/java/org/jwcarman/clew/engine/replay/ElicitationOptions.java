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
package org.jwcarman.clew.engine.replay;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jwcarman.clew.api.elicit.ElicitForm;

/**
 * The choices and defaults one elicit's customizer gave, by component name, which {@link
 * ElicitationShape} merges into the form and checks. Nothing is checked against the record here:
 * the shape does that, naming the record and the component.
 */
final class ElicitationOptions implements ElicitForm {

  private static final String COMPONENT = "component";

  /**
   * One choice as the customizer gave it.
   *
   * @param value the value, which the binding mapper must write as a string
   * @param title the title the form shows, or null for the value's written text
   */
  record Choice(Object value, String title) {}

  private final Map<String, Object> defaults = new LinkedHashMap<>();
  private final Map<String, List<Choice>> choices = new LinkedHashMap<>();

  private ElicitationOptions() {}

  /** No choices and no defaults. */
  static ElicitationOptions none() {
    return new ElicitationOptions();
  }

  /** The options {@code form} gives. */
  static ElicitationOptions of(Consumer<ElicitForm> form) {
    ElicitationOptions options = new ElicitationOptions();
    form.accept(options);
    return options;
  }

  @Override
  public <T> ElicitForm choose(
      String component, Collection<T> items, Function<T, ?> value, Function<T, String> title) {
    Objects.requireNonNull(title, "title");
    return choices(component, items, value, title);
  }

  @Override
  public <T> ElicitForm choose(String component, Collection<T> items, Function<T, ?> value) {
    return choices(component, items, value, null);
  }

  private <T> ElicitForm choices(
      String component, Collection<T> items, Function<T, ?> value, Function<T, String> title) {
    Objects.requireNonNull(component, COMPONENT);
    Objects.requireNonNull(items, "items");
    Objects.requireNonNull(value, "value");
    List<Choice> list = new ArrayList<>(items.size());
    for (T item : items) {
      Object chosen = Objects.requireNonNull(value.apply(item), "value of a choice");
      String shown =
          title == null ? null : Objects.requireNonNull(title.apply(item), "title of a choice");
      list.add(new Choice(chosen, shown));
    }
    choices.put(component, List.copyOf(list));
    return this;
  }

  @Override
  public ElicitForm defaultValue(String component, Object value) {
    Objects.requireNonNull(component, COMPONENT);
    Objects.requireNonNull(value, "value");
    defaults.put(component, value);
    return this;
  }

  /** The defaults, by component name. */
  Map<String, Object> defaults() {
    return defaults;
  }

  /** The choices, by component name. */
  Map<String, List<Choice>> choices() {
    return choices;
  }

  /** Whether the customizer gave nothing. */
  boolean isEmpty() {
    return defaults.isEmpty() && choices.isEmpty();
  }
}
