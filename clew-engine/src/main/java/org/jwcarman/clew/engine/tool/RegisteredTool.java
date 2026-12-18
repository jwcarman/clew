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

import java.util.Objects;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A tool ready to serve: its signature, schemas (computed once) and invoker.
 *
 * @param signature the tool's derived signature
 * @param inputSchema the JSON Schema of the tool's arguments
 * @param outputSchema the JSON Schema of the tool's structured result, or null for none
 * @param invoker binds arguments and invokes the tool
 */
public record RegisteredTool(
    ToolSignature signature,
    ObjectNode inputSchema,
    ObjectNode outputSchema,
    HandlerInvoker invoker) {

  /** Requires everything except the output schema. */
  public RegisteredTool {
    Objects.requireNonNull(signature, "signature");
    Objects.requireNonNull(inputSchema, "inputSchema");
    Objects.requireNonNull(invoker, "invoker");
  }

  /**
   * Builds a tool whose schemas and invoker all derive from {@code signature}, so they cannot
   * disagree about the method's parameters.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   */
  public static RegisteredTool of(
      ToolSignature signature, ToolSchemaGenerator schemas, Object bean, ObjectMapper json) {
    return new RegisteredTool(
        signature,
        schemas.inputSchema(signature),
        schemas.outputSchema(signature).orElse(null),
        new HandlerInvoker(signature.handler(), bean, json));
  }
}
