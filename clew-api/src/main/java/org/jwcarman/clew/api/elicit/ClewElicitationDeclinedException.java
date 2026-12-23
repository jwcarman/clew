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
package org.jwcarman.clew.api.elicit;

import java.io.Serial;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ToolError;

/**
 * Thrown to fail a tool call because the user declined or cancelled an elicitation.
 *
 * <p>In a tool call it is a tool error the model sees, with the code {@code ELICITATION_DECLINED}
 * or {@code ELICITATION_CANCELLED}. In a prompt or a resource it becomes an internal error (-32603)
 * for the client, logged at DEBUG, since a user's decline is not a server fault. Create one with
 * {@link #declined()} or {@link #cancelled()}.
 */
public final class ClewElicitationDeclinedException extends ClewToolException {

  @Serial private static final long serialVersionUID = 1L;

  private final boolean cancelled;

  private ClewElicitationDeclinedException(ToolError error, boolean cancelled) {
    super(error);
    this.cancelled = cancelled;
  }

  /** Returns the exception for a user who declined. */
  public static ClewElicitationDeclinedException declined() {
    return new ClewElicitationDeclinedException(
        ToolError.of("The user declined the request").withCode("ELICITATION_DECLINED"), false);
  }

  /** Returns the exception for a user who cancelled. */
  public static ClewElicitationDeclinedException cancelled() {
    return new ClewElicitationDeclinedException(
        ToolError.of("The user cancelled the request").withCode("ELICITATION_CANCELLED"), true);
  }

  /** Returns true if the user cancelled, false if the user declined. */
  public boolean isCancelled() {
    return cancelled;
  }
}
