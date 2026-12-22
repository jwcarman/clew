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
package org.jwcarman.clew.autoconfigure.events.published;

import org.jwcarman.clew.api.event.ClewEvent;

/** The events the publishing tests use. */
public final class Published {

  private Published() {}

  /** Sorts after {@link Added}, and keeps its events for the default time. */
  @ClewEvent(name = "removed", description = "Something was removed")
  public record Removed(String id) {}

  /** Sorts before {@link Removed}, and has a retention of its own. */
  @ClewEvent(name = "added", description = "Something was added", retention = "2h")
  public record Added(String id) {}

  /** Supplied by a source when a test has one. */
  @ClewEvent(name = "supplied", description = "Supplied by a source")
  public record Supplied(String id) {}

  /** Cannot be written as JSON. */
  @ClewEvent(name = "unwritable", description = "Cannot be written")
  public record Unwritable(String secret) {
    @Override
    public String secret() {
      throw new IllegalStateException("no accessor");
    }
  }
}
