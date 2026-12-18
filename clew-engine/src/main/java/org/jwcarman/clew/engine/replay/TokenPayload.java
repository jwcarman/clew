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
package org.jwcarman.clew.engine.replay;

import java.time.Instant;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * What a {@code requestState} token carries between rounds.
 *
 * @param method the JSON-RPC method of the original request
 * @param target the tool or prompt name, or the resource URI
 * @param arguments the original arguments object ({@code {}} when absent)
 * @param principal the caller's principal name, or {@code null} when anonymous
 * @param issuedAt when the token was issued; the wire keeps millisecond precision
 * @param executionId the execution this token continues
 * @param journal the journal recorded so far
 */
record TokenPayload(
    String method,
    String target,
    JsonNode arguments,
    String principal,
    Instant issuedAt,
    String executionId,
    Journal journal) {

  TokenPayload {
    Objects.requireNonNull(method, "method");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(arguments, "arguments");
    Objects.requireNonNull(issuedAt, "issuedAt");
    Objects.requireNonNull(executionId, "executionId");
    Objects.requireNonNull(journal, "journal");
  }
}
