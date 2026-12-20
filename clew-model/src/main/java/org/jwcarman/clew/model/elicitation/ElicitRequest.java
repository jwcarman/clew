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
package org.jwcarman.clew.model.elicitation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

/**
 * Spec type {@code ElicitRequest}: a server request to elicit information from the user via the
 * client.
 *
 * <p>Build one with {@link #of}, which sets {@code method} to {@code elicitation/create}.
 */
@JsonInclude(Include.NON_NULL)
public record ElicitRequest(String method, ElicitRequestFormParams params) {

  /** The {@code method} of every elicitation request. */
  public static final String METHOD_NAME = "elicitation/create";

  /** Returns an elicitation request carrying the given form parameters. */
  public static ElicitRequest of(ElicitRequestFormParams params) {
    return new ElicitRequest(METHOD_NAME, params);
  }
}
