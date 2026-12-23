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
package org.jwcarman.clew.api.event;

import java.time.Instant;
import java.util.Optional;
import org.jwcarman.clew.api.ClewBeta;

/**
 * The poll being served, as {@link ClewEventSource#read} sees it: the caller's identity and the
 * limits on what to return. Only a source receives it.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 */
@ClewBeta
public interface ClewEventReadContext extends ClewEventContext {

  /**
   * Returns the most occurrences the source may return: what the client asked for, or clew's
   * default, after clew's cap.
   *
   * @return the limit; at least 1
   */
  int maxEvents();

  /**
   * Returns the time before which the client wants no occurrences, when it sent a maximum age. A
   * source that can read by time should start there. If that skips occurrences the client had not
   * read, the page must say so ({@link ClewEventPage#truncated()}), because clew cannot tell. Clew
   * drops any older occurrence the source does return, and reports that gap itself.
   *
   * @return the earliest time wanted, or empty when the client set no maximum age
   */
  Optional<Instant> notBefore();
}
