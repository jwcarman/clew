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
package org.jwcarman.clew.autoconfigure.events.secured;

import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.autoconfigure.events.app.ByTeam;

/** One event for each kind of bean that can refuse a caller. */
public final class Guarded {

  private Guarded() {}

  /** Has an access bean that checks the role alone. */
  @ClewEvent(name = "by_role", description = "Decided by the caller's role")
  public record ByRole(String id) {}

  /** Has an access bean that checks the arguments. */
  @ClewEvent(name = "by_access", description = "Decided by an access bean", input = ByTeam.class)
  public record ByAccess(String id, String team) {}

  /** Has a predicate. */
  @ClewEvent(name = "by_predicate", description = "Decided by a predicate")
  public record ByPredicate(String id) {}

  /** Has a source. */
  @ClewEvent(name = "by_source", description = "Decided by a source")
  public record BySource(String id) {}
}
