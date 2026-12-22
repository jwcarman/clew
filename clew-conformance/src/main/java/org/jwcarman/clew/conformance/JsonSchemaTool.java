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

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Optional;
import org.jwcarman.clew.api.tool.ClewTool;

/**
 * The tool for the {@code json-schema-2020-12} scenario. Its input schema uses keywords no Java
 * signature produces ({@code allOf}, {@code if}/{@code then}/{@code else}, {@code $anchor}), so
 * {@code @ClewTool(inputSchema)} reads it from {@code json-schema-2020-12-tool.json}; the scenario
 * checks that clew advertises it unchanged.
 */
public class JsonSchemaTool {

  /** A postal address. */
  public record Address(
      @Schema(description = "The street") String street,
      @Schema(description = "The city") String city) {}

  @ClewTool(
      name = "json_schema_2020_12_tool",
      description = "Tool with JSON Schema 2020-12 features",
      inputSchema = "org/jwcarman/clew/conformance/json-schema-2020-12-tool.json")
  public String register(
      @Schema(description = "The name") Optional<String> name,
      @Schema(description = "The address") Optional<Address> address,
      @Schema(description = "The contact method") Optional<String> contactMethod,
      @Schema(description = "The phone") Optional<String> phone,
      @Schema(description = "The email") Optional<String> email) {
    return "Registered " + name.orElse("anonymous");
  }
}
