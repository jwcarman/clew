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

import java.util.List;
import java.util.Optional;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.engine.internal.SchemaViolation;
import tools.jackson.databind.JsonNode;

/**
 * Checks a tool's arguments, as the client sent them, against the input schema the tool advertises
 * (generated or supplied), before anything binds them. Compiled once per tool, at startup.
 */
final class ToolInputValidator {

  private final SchemaValidator schema;

  private ToolInputValidator(SchemaValidator schema) {
    this.schema = schema;
  }

  /**
   * Compiles the tool's advertised input schema.
   *
   * @throws IllegalStateException naming the tool, if the validator rejects its schema
   */
  static ToolInputValidator of(RegisteredTool tool) {
    return new ToolInputValidator(compile(tool, "input", tool.inputSchema()));
  }

  /**
   * Compiles one of the tool's schemas.
   *
   * @param which {@code input} or {@code output}, for the message
   * @throws IllegalStateException naming the tool, if the validator rejects the schema
   */
  static SchemaValidator compile(RegisteredTool tool, String which, JsonNode schema) {
    try {
      return SchemaValidator.compile(schema);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "Tool '%s' (%s): its %s schema cannot be used for validation: %s"
              .formatted(
                  tool.signature().name(), tool.signature().subject(), which, e.getMessage()),
          e);
    }
  }

  /**
   * The text of the {@code isError} result that answers arguments breaking the schema, one line per
   * violation (see {@link SchemaValidator#describe(List)}); empty when they are valid.
   */
  Optional<String> check(JsonNode arguments) {
    List<SchemaViolation> violations = schema.validate(arguments);
    return violations.isEmpty()
        ? Optional.empty()
        : Optional.of(SchemaValidator.describe(violations));
  }
}
