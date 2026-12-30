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

import com.github.victools.jsonschema.generator.MemberScope;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Adds {@code @Schema(example)} as {@code examples}, which the victools Swagger module does not
 * map. The annotation's example is text: a numeric or boolean field reads it as that JSON value
 * when it parses as one, and any other field keeps it as a string.
 *
 * <p>Kept apart from {@link AnnotationModules} so the Swagger classes load only once the Swagger
 * jar is known to be present.
 */
final class SwaggerExamples {

  private SwaggerExamples() {}

  static void register(SchemaGeneratorConfigBuilder config, ObjectMapper mapper) {
    config
        .forFields()
        .withInstanceAttributeOverride((node, field, _) -> addExample(node, field, mapper));
    config
        .forMethods()
        .withInstanceAttributeOverride((node, getter, _) -> addExample(node, getter, mapper));
  }

  private static void addExample(ObjectNode node, MemberScope<?, ?> member, ObjectMapper mapper) {
    Schema schema = member.getAnnotationConsideringFieldAndGetter(Schema.class);
    if (schema == null || schema.example().isEmpty()) {
      return;
    }
    node.putArray("examples")
        .add(typed(isNumberOrBoolean(member.getType().getErasedType()), schema.example(), mapper));
  }

  private static JsonNode typed(boolean scalar, String example, ObjectMapper mapper) {
    if (scalar) {
      try {
        JsonNode parsed = mapper.readTree(example);
        if (parsed.isNumber() || parsed.isBoolean()) {
          return parsed;
        }
      } catch (JacksonException _) {
        // Not a JSON value, so it stays text.
      }
    }
    return mapper.valueToTree(example);
  }

  private static boolean isNumberOrBoolean(Class<?> type) {
    return Number.class.isAssignableFrom(type)
        || Boolean.class == type
        || (type.isPrimitive() && type != char.class);
  }
}
