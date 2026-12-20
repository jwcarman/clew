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
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * Spec type {@code ElicitRequestFormParams}: the parameters of a form-mode elicitation request.
 *
 * <p>Build one with {@link #of}, which leaves {@code mode} absent (the spec's default, a form), and
 * add {@code _meta} with {@link #withMeta}, which returns a copy. The canonical constructor gains a
 * parameter whenever the spec adds a field.
 */
@JsonInclude(Include.NON_NULL)
public record ElicitRequestFormParams(
    @JsonProperty("_meta") Map<String, Object> meta,
    String mode,
    String message,
    Map<String, Object> requestedSchema) {

  /** Returns form parameters that show the message and collect the requested schema. */
  public static ElicitRequestFormParams of(String message, Map<String, Object> requestedSchema) {
    return new ElicitRequestFormParams(null, null, message, requestedSchema);
  }

  /** Returns a copy with the given {@code _meta}. */
  public ElicitRequestFormParams withMeta(Map<String, Object> meta) {
    return new ElicitRequestFormParams(meta, mode, message, requestedSchema);
  }
}
