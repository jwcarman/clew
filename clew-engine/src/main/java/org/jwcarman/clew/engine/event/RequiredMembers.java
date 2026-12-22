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
import java.util.Set;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the stored JSON of an event's occurrence must have at its root to be read as the present
 * payload record: the members that record always has, and no null for a primitive component.
 *
 * <p>An occurrence that lacks a member was stored before the record got the component. The mapper
 * would read the component as null, which the payload schema rules out and the application's
 * predicate does not expect.
 *
 * <p>A null for a primitive was stored when the component had another type. The mapper would read
 * it as 0 or false, which nobody published. It counts for every payload type: a null that is there
 * was not left out.
 *
 * <p>Only the root's members count, and only those the mapper is certain to write; see {@link
 * ToolSchemaGenerator#alwaysWritten}. Any other missing member is not checked: that lets an old
 * occurrence through, where a wrong check would drop good ones. There is none for a payload type
 * with a serializer of its own, which may leave out what it likes. So a primitive component that is
 * nested, or in a type whose missing members are not checked, reads as 0 or false from an
 * occurrence stored before the record got it; a boxed or {@code Optional} type tells the two apart.
 */
public final class RequiredMembers {

  /** The names each member may be stored under. */
  private final List<Set<String>> members;

  /** The names each primitive component is read by. */
  private final List<Set<String>> primitives;

  private RequiredMembers(List<Set<String>> members, List<Set<String>> primitives) {
    this.members = members;
    this.primitives = primitives;
  }

  /**
   * Works the members out, once per event.
   *
   * @param payloadType the event's payload record
   * @param payloadSchema its schema, whose {@code required} leaves out what may be omitted when it
   *     is null or empty
   * @param schemas made the schema, and says what the binding mapper writes and reads
   */
  static RequiredMembers of(
      Class<?> payloadType, ObjectNode payloadSchema, ToolSchemaGenerator schemas) {
    List<String> required =
        payloadSchema.path("required").valueStream().map(JsonNode::asString).toList();
    return new RequiredMembers(
        schemas.alwaysWritten(payloadType).stream()
            .filter(names -> required.stream().anyMatch(names::contains))
            .toList(),
        schemas.primitivesRead(payloadType));
  }

  /**
   * Returns whether there is nothing to check, so that the stored JSON need not be parsed for it.
   */
  boolean isEmpty() {
    return members.isEmpty() && primitives.isEmpty();
  }

  /**
   * Returns whether {@code stored}, an occurrence's payload as stored, has every member and no null
   * for a primitive.
   */
  boolean metBy(JsonNode stored) {
    return members.stream().allMatch(names -> names.stream().anyMatch(stored::has))
        && primitives.stream().flatMap(Set::stream).noneMatch(name -> stored.path(name).isNull());
  }
}
