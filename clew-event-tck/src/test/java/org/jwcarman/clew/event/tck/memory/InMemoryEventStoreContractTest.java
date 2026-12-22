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
package org.jwcarman.clew.event.tck.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.jwcarman.clew.event.tck.EventStoreContract;

class InMemoryEventStoreContractTest extends EventStoreContract {

  private final MutableClock clock = new MutableClock();
  private final EventStore store = new InMemoryEventStore(clock, 10_000);

  @Override
  protected EventStore store() {
    return store;
  }

  @Override
  protected void advance(Duration duration) {
    clock.now = clock.now.plus(duration);
  }

  @Test
  void capacity_evicts_the_oldest_and_reports_truncated() {
    EventStore small = new InMemoryEventStore(clock, 2);
    String name = eventLog();
    String start = small.head(name);
    small.append(List.of(event(name, "a"), event(name, "b")));
    EventRead full = small.read(name, start, null, 10);

    small.append(List.of(event(name, "c")));

    EventRead read = small.read(name, start, null, 10);
    assertThat(full.truncated()).isFalse();
    assertThat(read.events()).extracting(StoredEvent::eventId).containsExactly("b", "c");
    assertThat(read.truncated()).isTrue();
    assertThat(small.read(name, full.events().getFirst().position(), null, 10).truncated())
        .isFalse();
  }

  private static NewEvent event(String name, String eventId) {
    return new NewEvent(name, eventId, Instant.EPOCH, "{}");
  }

  /** A clock that stands still until a test moves it. */
  private static final class MutableClock extends Clock {

    private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("withZone");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
