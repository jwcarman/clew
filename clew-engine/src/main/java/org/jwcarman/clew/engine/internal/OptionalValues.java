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
package org.jwcarman.clew.engine.internal;

import com.fasterxml.classmate.ResolvedType;
import com.fasterxml.classmate.TypeResolver;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * How a schema describes an {@code Optional} of any kind: as the value inside, or {@code null},
 * which is what the binding mapper reads and writes for an empty one. Internal; not part of clew's
 * API.
 */
public final class OptionalValues {

  private static final String NULL = "null";
  private static final String ANY_OF = "anyOf";

  /** The keywords after which a schema's own {@code type} cannot simply be widened to null. */
  private static final List<String> CONSTRAINING =
      List.of("$ref", "allOf", ANY_OF, "oneOf", SchemaKeywords.ENUM, SchemaKeywords.CONST);

  private static final TypeResolver TYPES = new TypeResolver();

  /** The value inside each kind that has no type argument. */
  private static final Map<Class<?>, ResolvedType> PRIMITIVES =
      Map.of(
          OptionalInt.class, TYPES.resolve(Integer.class),
          OptionalLong.class, TYPES.resolve(Long.class),
          OptionalDouble.class, TYPES.resolve(Double.class));

  private OptionalValues() {}

  /**
   * The type of the value one {@code Optional} holds ({@code Object} for a raw one), or empty when
   * {@code type} is not an {@code Optional} of any kind.
   */
  public static Optional<ResolvedType> valueType(ResolvedType type) {
    if (type.getErasedType() == Optional.class) {
      List<ResolvedType> arguments = type.typeParametersFor(Optional.class);
      return Optional.of(arguments.isEmpty() ? TYPES.resolve(Object.class) : arguments.get(0));
    }
    return Optional.ofNullable(PRIMITIVES.get(type.getErasedType()));
  }

  /**
   * {@code schema} admitting {@code null} too, by victools' own rule: {@code "type": [<t>, "null"]}
   * when it states its type and none of {@code $ref}, {@code allOf}, {@code anyOf}, {@code oneOf},
   * {@code enum} or {@code const}; else {@code anyOf} the schema and {@code null}. A type that
   * lists {@code null} already is left as it is.
   *
   * @param schema the schema; one still empty, as a reference the generator fills in later is, is
   *     wrapped
   */
  public static ObjectNode orNull(ObjectNode schema) {
    JsonNode type = schema.get(SchemaKeywords.TYPE);
    if (type != null && CONSTRAINING.stream().noneMatch(schema::has)) {
      if (type.isString()) {
        schema.putArray(SchemaKeywords.TYPE).add(type.asString()).add(NULL);
        return schema;
      }
      if (type.valueStream().map(JsonNode::asString).anyMatch(NULL::equals)) {
        return schema;
      }
    }
    ObjectNode wrapped = JsonNodeFactory.instance.objectNode();
    ArrayNode anyOf = wrapped.putArray(ANY_OF);
    anyOf.add(schema);
    anyOf.addObject().put(SchemaKeywords.TYPE, NULL);
    return wrapped;
  }

  /**
   * Whether a finished {@code schema} says nothing of the value's type, such as one for {@code
   * Object}, so admits {@code null} already.
   */
  public static boolean admitsAnyType(ObjectNode schema) {
    return !schema.has(SchemaKeywords.TYPE) && CONSTRAINING.stream().noneMatch(schema::has);
  }
}
