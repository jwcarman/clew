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
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.model.elicitation.ElicitRequest;

/**
 * Spec type {@code InputRequiredResult}: a result telling the client that more input is needed
 * before the request can complete.
 *
 * <p>Only elicitation requests are modelled as input requests; the spec's sampling and roots
 * request kinds are deprecated and not supported. Build one with {@link #of}, which requires both
 * the requests and the request state, sets {@code resultType} to {@link ResultType#INPUT_REQUIRED}
 * and keeps the requests in order, and add {@code _meta} with {@link #withMeta}, which returns a
 * copy. The canonical constructor requires at least one of {@code inputRequests} and {@code
 * requestState}, as the spec does.
 */
@JsonInclude(Include.NON_NULL)
public record InputRequiredResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    Map<String, ElicitRequest> inputRequests,
    String requestState) {

  /** Rejects a result that has neither input requests nor request state. */
  public InputRequiredResult {
    if (inputRequests == null && requestState == null) {
      throw new IllegalArgumentException(
          "At least one of inputRequests or requestState must be present");
    }
  }

  /** Returns an input-required result with the given requests, in order, and request state. */
  public static InputRequiredResult of(
      Map<String, ElicitRequest> inputRequests, String requestState) {
    Objects.requireNonNull(inputRequests, "inputRequests");
    Objects.requireNonNull(requestState, "requestState");
    return new InputRequiredResult(
        null,
        ResultType.INPUT_REQUIRED,
        Collections.unmodifiableMap(new LinkedHashMap<>(inputRequests)),
        requestState);
  }

  /** Returns a copy with the given {@code _meta}. */
  public InputRequiredResult withMeta(Map<String, Object> meta) {
    return new InputRequiredResult(meta, resultType, inputRequests, requestState);
  }
}
