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

import java.io.Serial;

/**
 * A {@code requestState} token that could not be opened. The message is always {@code Invalid
 * requestState}, whatever went wrong, so a client learns nothing from it; {@link #reason()} says
 * what went wrong for the server's DEBUG log, and never quotes the token. It carries no stack
 * trace, since clients can trigger it at will.
 */
final class InvalidRequestState extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final String reason;

  InvalidRequestState(String reason) {
    super("Invalid requestState", null, false, false);
    this.reason = reason;
  }

  /** Why the token was rejected, for the server's DEBUG log only. */
  String reason() {
    return reason;
  }
}
