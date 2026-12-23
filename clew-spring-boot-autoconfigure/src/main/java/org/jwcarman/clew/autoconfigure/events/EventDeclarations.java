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
package org.jwcarman.clew.autoconfigure.events;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;

/**
 * Turns the {@code @ClewEvent} types into declarations: resolves the placeholders of their texts
 * and durations, falls back to the {@code clew.events} durations, and adds each event's beans.
 */
final class EventDeclarations {

  private final Environment environment;
  private final ClewProperties.Events defaults;

  EventDeclarations(Environment environment, ClewProperties.Events defaults) {
    this.environment = environment;
    this.defaults = defaults;
  }

  /**
   * Returns the declaration of each type.
   *
   * @throws IllegalStateException if an annotation lacks a name or a description, or has a
   *     placeholder that does not resolve or a duration that is not positive, or if {@link
   *     EventBeanResolver} refuses a bean
   */
  List<EventDeclaration> of(List<Class<?>> types, ConfigurableListableBeanFactory beanFactory) {
    Map<Class<?>, String> names =
        types.stream().collect(Collectors.toMap(Function.identity(), EventDeclarations::name));
    EventBeanResolver beans = new EventBeanResolver(beanFactory, names);
    return types.stream().map(type -> declaration(type, beans.beansOf(type))).toList();
  }

  private static String name(Class<?> type) {
    String name = type.getAnnotation(ClewEvent.class).name();
    if (name.isEmpty()) {
      throw missing("name", type);
    }
    return name;
  }

  private EventDeclaration declaration(Class<?> type, EventBeanResolver.Beans beans) {
    ClewEvent event = type.getAnnotation(ClewEvent.class);
    String subject = "Event '%s' (%s)".formatted(event.name(), type.getName());
    String title = text(subject, "title", event.title());
    String description = text(subject, "description", event.description());
    if (description.isBlank()) {
      throw missing("description", type);
    }
    return new EventDeclaration(
        type,
        event.name(),
        title.isEmpty() ? null : title,
        description,
        event.input(),
        duration(
            subject,
            "retention",
            event.retention(),
            beans.source() == null ? defaults.retention() : null),
        duration(subject, "pollInterval", event.pollInterval(), defaults.pollInterval()),
        beans.access(),
        beans.predicate(),
        beans.source(),
        beans.cursorType());
  }

  private String text(String subject, String attribute, String raw) {
    return AnnotationText.resolve(
        environment::resolveRequiredPlaceholders, subject, "@ClewEvent " + attribute, raw);
  }

  private Duration duration(String subject, String attribute, String raw, Duration fallback) {
    if (raw.isEmpty()) {
      return fallback;
    }
    String text = raw;
    IllegalArgumentException cause = null;
    try {
      text = environment.resolveRequiredPlaceholders(raw);
      Duration duration = DurationStyle.detectAndParse(text);
      if (duration.isPositive()) {
        return duration;
      }
    } catch (IllegalArgumentException e) {
      cause = e;
    }
    throw new IllegalStateException(
        "%s: %s '%s' is not a positive duration".formatted(subject, attribute, text), cause);
  }

  private static IllegalStateException missing(String attribute, Class<?> type) {
    return new IllegalStateException(
        "add %s = \"…\" to @ClewEvent on %s".formatted(attribute, type.getName()));
  }
}
