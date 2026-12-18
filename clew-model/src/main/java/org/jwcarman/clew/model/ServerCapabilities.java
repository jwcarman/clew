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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import java.util.Map;

/**
 * Spec type {@code ServerCapabilities}; only the tools capability is exercised so far.
 *
 * <p>The {@code logging} capability is deliberately omitted because it is deprecated in 2026-07-28.
 */
@JsonInclude(Include.NON_NULL)
public record ServerCapabilities(
    Map<String, Map<String, Object>> experimental,
    Map<String, Object> completions,
    Prompts prompts,
    Resources resources,
    Tools tools,
    Map<String, Map<String, Object>> extensions) {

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
