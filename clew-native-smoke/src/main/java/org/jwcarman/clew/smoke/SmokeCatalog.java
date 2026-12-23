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

package org.jwcarman.clew.smoke;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.springframework.stereotype.Component;

/**
 * A tool declared on a generic superclass: the handler's parameter and return types are a type
 * variable, which only the subclass bean resolves. The catalog files its own {@link Entry}, so no
 * handler signature names {@link SmokeTools.Receipt}, which stays body-only.
 */
public final class SmokeCatalog {

  private SmokeCatalog() {}

  /**
   * A catalog entry.
   *
   * @param id the entry's identifier
   * @param total the entry's total
   */
  public record Entry(
      @Schema(description = "The entry's identifier") String id,
      @Schema(description = "The entry's total") int total) {}

  /** Files an item and hands it back. */
  public abstract static class Catalog<T> {

    @ClewTool(name = "catalog", description = "Files an item and returns it")
    public T file(@Schema(description = "The item to file") T item) {
      return item;
    }
  }

  /** The bean: a catalog of {@link Entry}s. */
  @Component
  public static class EntryCatalog extends Catalog<Entry> {}
}
