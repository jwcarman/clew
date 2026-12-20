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
package org.jwcarman.clew.model.server;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import java.util.Map;

/**
 * Spec type {@code ServerCapabilities}: the {@code tools}, {@code prompts}, {@code resources} and
 * {@code completions} capabilities are exercised; {@code experimental} and {@code extensions} are
 * carried as given.
 *
 * <p>Build the {@code completions} capability with {@link Completions#of()}. The {@code logging}
 * capability is deliberately omitted because it is deprecated in 2026-07-28.
 */
@JsonInclude(Include.NON_NULL)
public record ServerCapabilities(
    Map<String, Map<String, Object>> experimental,
    Completions completions,
    Prompts prompts,
    Resources resources,
    Tools tools,
    Map<String, Map<String, Object>> extensions) {

  /** The {@code completions} capability: an empty object, since it has no settings. */
  @JsonInclude(Include.NON_NULL)
  public record Completions() {

    /** Returns the {@code completions} capability. */
    public static Completions of() {
      return new Completions();
    }
  }

  /**
   * The {@code prompts} capability.
   *
   * @param listChanged whether list-changed notifications are supported
   */
  @JsonInclude(Include.NON_NULL)
  public record Prompts(Boolean listChanged) {}

  /**
   * The {@code resources} capability.
   *
   * @param subscribe whether resource subscriptions are supported
   * @param listChanged whether list-changed notifications are supported
   */
  @JsonInclude(Include.NON_NULL)
  public record Resources(Boolean subscribe, Boolean listChanged) {}

  /**
   * The {@code tools} capability.
   *
   * @param listChanged whether list-changed notifications are supported
   */
  @JsonInclude(Include.NON_NULL)
  public record Tools(Boolean listChanged) {}
}
