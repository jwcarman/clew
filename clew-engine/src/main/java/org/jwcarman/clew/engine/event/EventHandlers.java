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

import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.VisibleList;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventDescriptor;
import org.jwcarman.clew.model.event.ListEventsResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The Events extension's methods: {@code events/list}. */
public final class EventHandlers {

  /** The delivery modes of every event: clew serves polls only. */
  private static final List<String> DELIVERY = List.of("poll");

  private final EventCatalog events;
  private final ObjectMapper wire;

  /** Creates the handlers over {@code events}; {@code wire} writes the results. */
  public EventHandlers(EventCatalog events, ObjectMapper wire) {
    this.events = Objects.requireNonNull(events, "events");
    this.wire = Objects.requireNonNull(wire, "wire");
  }

  /**
   * Registers {@code events/list}, or nothing when there is no event, so a server without events
   * answers it with method not found.
   *
   * <p>The result is built here, once: events do not change after startup. An event is left out for
   * a caller its gate does not permit.
   */
  public void registerWith(MethodRegistry registry) {
    if (events.isEmpty()) {
      return;
    }
    // One node is handed to every events/list request. Nothing downstream mutates a result node
    // (the codec only wraps it), so sharing is safe; keep it that way or deep-copy per request.
    JsonNode listResult = wire.valueToTree(listEventsResult());
    List<VisibleList.Entry> entries =
        events.all().stream().map(event -> VisibleList.Entry.of(event.gate())).toList();
    registry.register("events/list", VisibleList.handler(listResult, "events", entries));
  }

  private ListEventsResult listEventsResult() {
    List<EventDescriptor> descriptors =
        events.all().stream().map(EventHandlers::descriptor).toList();
    return new ListEventsResult(null, ResultType.COMPLETE, descriptors, null);
  }

  private static EventDescriptor descriptor(EventType event) {
    EventDeclaration declaration = event.declaration();
    return new EventDescriptor(
        declaration.name(),
        declaration.title(),
        declaration.description(),
        DELIVERY,
        event.inputSchema(),
        event.payloadSchema(),
        null);
  }
}
