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

package org.jwcarman.clew.conformance;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolSignature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool for the {@code json-schema-2020-12} scenario. Its input schema uses keywords no Java
 * signature produces ({@code allOf}, {@code if}/{@code then}/{@code else}, {@code $anchor}), so it
 * is read from {@code json-schema-2020-12-tool.json}; the scenario checks that clew advertises it
 * unchanged.
 */
public class JsonSchemaTool {

  static final String SCHEMA_RESOURCE = "json-schema-2020-12-tool.json";

  /** A postal address. */
  public record Address(String street, String city) {}

  @ClewTool(
      name = "json_schema_2020_12_tool",
      description = "Tool with JSON Schema 2020-12 features")
  public String register(
      Optional<String> name,
      Optional<Address> address,
      Optional<String> contactMethod,
      Optional<String> phone,
      Optional<String> email) {
    return "Registered " + name.orElse("anonymous");
  }

  /** Builds the tool with its hand-written input schema. */
  static RegisteredTool registeredTool(ObjectMapper json) {
    Method method =
        Arrays.stream(JsonSchemaTool.class.getMethods())
            .filter(m -> m.isAnnotationPresent(ClewTool.class))
            .findFirst()
            .orElseThrow();
    ToolSignature signature = ToolSignature.of(method, JsonSchemaTool.class);
    return new RegisteredTool(
        signature,
        inputSchema(json),
        null,
        new HandlerInvoker(signature.handler(), new JsonSchemaTool(), json));
  }

  private static ObjectNode inputSchema(ObjectMapper json) {
    try (InputStream in = JsonSchemaTool.class.getResourceAsStream(SCHEMA_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("Missing classpath resource " + SCHEMA_RESOURCE);
      }
      return (ObjectNode) json.readTree(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
