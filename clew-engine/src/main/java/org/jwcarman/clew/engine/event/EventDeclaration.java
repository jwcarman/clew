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
package org.jwcarman.clew.engine.event;

import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Objects;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventSource;

/**
 * One {@code @ClewEvent} as an integration found it, with its text and durations resolved and its
 * beans matched. {@link EventCatalog#of} checks it.
 *
 * @param payloadType the annotated type
 * @param name the event's name
 * @param title the title, or null for none
 * @param description what the event reports
 * @param inputType the record a subscriber's arguments are read into, or {@code Void.class} for
 *     none
 * @param retention how long clew keeps an occurrence; null for an event with a source, unless the
 *     annotation sets it, which the catalog refuses
 * @param pollInterval how long a client waits between polls
 * @param access the bean that decides who may subscribe, or null
 * @param predicate the bean that filters occurrences, or null
 * @param source the bean that supplies the occurrences, or null when clew stores them
 * @param cursorType the type of the source's positions, or null without a source
 */
public record EventDeclaration(
    Class<?> payloadType,
    String name,
    String title,
    String description,
    Class<?> inputType,
    Duration retention,
    Duration pollInterval,
    EventBean<ClewEventAccess<?, ?>> access,
    EventBean<ClewEventPredicate<?, ?>> predicate,
    EventBean<ClewEventSource<?, ?, ?>> source,
    Type cursorType) {

  /** Requires what every event has, and a retention for an event clew stores. */
  public EventDeclaration {
    Objects.requireNonNull(payloadType, "payloadType");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(description, "description");
    Objects.requireNonNull(inputType, "inputType");
    Objects.requireNonNull(pollInterval, "pollInterval");
    if (source == null) {
      Objects.requireNonNull(retention, "retention");
    }
  }
}
