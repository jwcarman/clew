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

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.tool.ToolSchemaRequiredTest.Address;

/**
 * Tools and types carrying Jakarta's {@code @Nullable}, a declaration annotation, kept apart from
 * the JSpecify one {@link ToolSchemaRequiredTest} imports.
 */
class JakartaTools {

  record Declared(
      @Schema(description = "The note") @Nullable String note,
      @Schema(description = "The plain") String plain) {}

  abstract static class AddressMixin {
    @Nullable String city;
  }

  @ClewTool(description = "Declared")
  public Declared declared(@Schema(description = "The declared") Declared declared) {
    return declared;
  }

  @ClewTool(description = "Params")
  public String params(
      @Schema(description = "The home") @Nullable Address home,
      @Schema(description = "The count") int count) {
    return "";
  }
}
