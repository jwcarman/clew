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
package org.jwcarman.clew.engine.event;

import java.time.Duration;

/** Hears what a node's streams do, to count it. It is called on the threads of the streams. */
public interface StreamListener {

  /** Hears nothing. */
  StreamListener NONE =
      new StreamListener() {
        @Override
        public void opened(String event) {
          // Nobody counts.
        }

        @Override
        public void pushed(String event) {
          // Nobody counts.
        }

        @Override
        public void ended(String event, StreamEnd end, Duration lasted) {
          // Nobody counts.
        }
      };

  /** A stream of the event has opened. */
  void opened(String event);

  /** An occurrence of the event was sent on a stream. */
  void pushed(String event);

  /** A stream that had opened has ended. */
  void ended(String event, StreamEnd end, Duration lasted);
}
