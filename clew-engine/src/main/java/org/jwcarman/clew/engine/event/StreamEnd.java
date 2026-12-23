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

/** Why a stream ended. */
public enum StreamEnd {

  /** The client went away or cancelled the stream. */
  CLIENT,

  /** The caller may no longer subscribe. */
  REVOKED,

  /** The server is stopping. */
  SHUTDOWN,

  /** The stream was open as long as one may be; the client opens the next one. */
  LIFETIME,

  /** The caller's credential expired; the client opens the next one with a new credential. */
  EXPIRED,

  /** Clew or the application's code failed in a way the stream could not go on from. */
  ERROR
}
