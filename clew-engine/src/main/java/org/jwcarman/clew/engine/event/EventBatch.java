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

import java.util.List;

/**
 * What an {@link EventReader} read at once, for every stream of its event. Positions are compared
 * only for equality: a stream that is at {@code from}, or at the position of one of the events,
 * goes on from there in this batch; one that is at {@code next} has seen it; and any other reads
 * the store.
 *
 * @param from the position it was read after
 * @param events the events after it, in order; none for the batch a reader starts with, and when
 *     everything that was new is gone from the store
 * @param next the position to continue from, that of the last event if there is one
 * @param truncated whether events between {@code from} and the first event were missed
 */
record EventBatch(String from, List<StoredEvent> events, String next, boolean truncated) {

  EventBatch {
    events = List.copyOf(events);
  }
}
