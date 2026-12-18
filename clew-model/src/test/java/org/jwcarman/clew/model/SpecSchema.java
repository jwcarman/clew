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
package org.jwcarman.clew.model;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

/**
 * Test support: the MCP 2026-07-28 spec's {@code schema.json}, shared through clew-model's test-jar
 * so no other module reaches into this module's test resources.
 */
public final class SpecSchema {

  private static final String DEFINITIONS = "classpath:mcp/schema.json#/$defs/";
  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private SpecSchema() {}

  /** The spec's definition with the given name, for example {@code "TextContent"}. */
  public static Schema definition(String name) {
    return REGISTRY.getSchema(SchemaLocation.of(DEFINITIONS + name));
  }
}
