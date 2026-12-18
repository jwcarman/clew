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
package org.jwcarman.clew.engine.tool;

import com.github.victools.jsonschema.generator.OptionPreset;
import com.github.victools.jsonschema.generator.SchemaBuilder;
import com.github.victools.jsonschema.generator.SchemaGenerator;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.generator.SchemaVersion;
import com.github.victools.jsonschema.module.jackson.JacksonOption;
import com.github.victools.jsonschema.module.jackson.JacksonSchemaModule;
import java.lang.reflect.Type;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ContentBlock;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Generates a tool's input and output JSON Schemas (draft 2020-12) from its {@link ToolSignature},
 * with shared and generic types described once under {@code $defs}.
 *
 * <p>Member names follow Jackson's annotations, as binding does: {@code @JsonProperty} names,
 * {@code @JsonIgnore}, {@code @JsonNaming} and enum constants' {@code @JsonProperty} or
 * {@code @JsonValue}. A {@code PropertyNamingStrategy} configured globally on the {@code
 * ObjectMapper}, rather than by {@code @JsonNaming}, is <em>not</em> reflected in the schema, so
 * the schema and binding would disagree; set naming by annotation instead.
 */
public final class ToolSchemaGenerator {

  private static final String DEFS = "$defs";

  private final ObjectMapper mapper;
  private final SchemaGenerator generator;

  /** Creates a generator whose schema nodes are built by {@code mapper}. */
  public ToolSchemaGenerator(ObjectMapper mapper) {
    this.mapper = mapper;
    this.generator =
        new SchemaGenerator(
            new SchemaGeneratorConfigBuilder(
                    mapper, SchemaVersion.DRAFT_2020_12, OptionPreset.PLAIN_JSON)
                .with(
                    new JacksonSchemaModule(
                        JacksonOption.FLATTENED_ENUMS_FROM_JSONVALUE,
                        JacksonOption.FLATTENED_ENUMS_FROM_JSONPROPERTY))
                .build());
  }

  /**
   * Returns the {@code inputSchema}: an object with one property per argument (a {@code
   * ClewContext} parameter is not one), the required arguments, and {@code $defs} when any type is
   * shared.
   */
  public ObjectNode inputSchema(ToolSignature sig) {
    SchemaBuilder builder = generator.buildMultipleSchemaDefinitions();
    Map<HandlerParameter, ObjectNode> references = new LinkedHashMap<>();
    for (HandlerParameter parameter : sig.parameters()) {
      if (parameter.isContext()) {
        continue;
      }
      references.put(parameter, builder.createSchemaReference(schemaType(parameter.type())));
    }
    ObjectNode defs = builder.collectDefinitions(DEFS);

    ObjectNode schema = mapper.createObjectNode();
    schema.put("type", "object");
    ObjectNode properties = schema.putObject("properties");
    ArrayNode required = mapper.createArrayNode();
    references.forEach((parameter, reference) -> {
      if (parameter.description() != null) {
        reference.put("description", parameter.description());
      }
      properties.set(parameter.name(), reference);
      if (parameter.required()) {
        required.add(parameter.name());
      }
    });
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return schema;
  }

  /**
   * Returns the {@code outputSchema} for the tool's result, or empty when the result is not
   * structured: {@code void}, text, content blocks, a {@code CallToolResult}, {@code Object} or a
   * raw {@code JsonNode}.
   */
  public Optional<ObjectNode> outputSchema(ToolSignature sig) {
    if (!isStructured(sig.resultType())) {
      return Optional.empty();
    }
    SchemaBuilder builder = generator.buildMultipleSchemaDefinitions();
    ObjectNode schema = builder.createSchemaReference(sig.resultType().type());
    ObjectNode defs = builder.collectDefinitions(DEFS);
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return Optional.of(schema);
  }

  private static boolean isStructured(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    return erasure != void.class
        && erasure != Object.class
        && !CharSequence.class.isAssignableFrom(erasure)
        && !ContentBlock.class.isAssignableFrom(erasure)
        && !CallToolResult.class.isAssignableFrom(erasure)
        && !JsonNode.class.isAssignableFrom(erasure);
  }

  /** An {@code Optional<T>} argument is described as its {@code T}, since absence is allowed. */
  private static Type schemaType(TypeRef<?> type) {
    if (type.erasure() == Optional.class) {
      return type.typeArgument(Optional.class, 0).map(TypeRef::type).orElse(Object.class);
    }
    return type.type();
  }
}
