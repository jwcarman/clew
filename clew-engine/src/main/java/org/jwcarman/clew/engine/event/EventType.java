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

import java.util.Objects;
import org.jwcarman.clew.engine.access.HandlerGate;
import tools.jackson.databind.node.ObjectNode;

/**
 * An event ready to serve: its checked declaration, its schemas (computed once) and its gate.
 *
 * @param declaration the event as declared
 * @param inputSchema the JSON Schema of a subscriber's arguments
 * @param payloadSchema the JSON Schema of an occurrence's data
 * @param requiredMembers what a stored occurrence must have to be one of the present payload record
 * @param autoFilter clew's equality filter; null when there is nothing for it to do: the event
 *     takes no arguments, or a predicate or source decides what they mean
 * @param gate who may see the event and subscribe to it, as far as that is decided without the
 *     arguments
 */
public record EventType(
    EventDeclaration declaration,
    ObjectNode inputSchema,
    ObjectNode payloadSchema,
    RequiredMembers requiredMembers,
    AutoFilter autoFilter,
    HandlerGate gate) {

  /** Requires every component except the filter. */
  public EventType {
    Objects.requireNonNull(declaration, "declaration");
    Objects.requireNonNull(inputSchema, "inputSchema");
    Objects.requireNonNull(payloadSchema, "payloadSchema");
    Objects.requireNonNull(requiredMembers, "requiredMembers");
    Objects.requireNonNull(gate, "gate");
  }

  /** Returns whether clew stores the event's occurrences, rather than a source supplying them. */
  public boolean hosted() {
    return declaration.source() == null;
  }
}
