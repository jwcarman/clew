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
 * Thrown by a {@link Round} that hands off to a task when it reaches its first step that is not
 * already journaled, to unwind the handler before the step runs.
 *
 * <p>It is control flow, not an error: it has no message, no stack trace and no suppressed
 * exceptions. The round itself records the handoff, so a handler that catches and swallows the
 * signal still hands off when the round is settled.
 */
final class TaskHandoffSignal extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  TaskHandoffSignal() {
    super(null, null, false, false);
  }
}
