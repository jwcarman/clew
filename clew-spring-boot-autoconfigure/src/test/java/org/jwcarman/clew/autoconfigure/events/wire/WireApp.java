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
package org.jwcarman.clew.autoconfigure.events.wire;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * The application of {@code EventsSpecSchemaIT}: events that between them send every member clew
 * can put in an {@code events/list} or {@code events/poll} answer. It has its own package, so that
 * no other test's events are scanned with them.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class WireApp {

  @Bean
  VaultAccess vaultAccess() {
    return new VaultAccess();
  }

  @Bean
  StockSource stockSource() {
    return new StockSource();
  }

  /** The arguments of {@link ParcelDelayed}. */
  public record ByCarrier(Optional<String> carrier) {}

  /** A hosted event with a title, a filter argument and its own poll interval. */
  @ClewEvent(
      name = "parcel_delayed",
      title = "Parcel delayed",
      description = "A parcel will arrive late",
      input = ByCarrier.class,
      pollInterval = "7s")
  public record ParcelDelayed(String parcel, String carrier, Optional<String> note) {}

  /** A hosted event with neither title nor arguments. */
  @ClewEvent(name = "heartbeat", description = "The server is alive")
  public record Heartbeat(long beat) {}

  /** The arguments of {@link StockLow}. */
  public record ByWarehouse(String warehouse) {}

  /** An event served by the application's own source. */
  @ClewEvent(name = "stock_low", description = "Stock ran low", input = ByWarehouse.class)
  public record StockLow(String item, String warehouse) {}

  /** An event nobody may subscribe to. */
  @ClewEvent(name = "vault_opened", description = "The vault was opened")
  public record VaultOpened(String by) {}

  /** Refuses every subscriber. */
  static class VaultAccess implements ClewEventAccess<VaultOpened, Void> {
    @Override
    public boolean allows(Void subscription, ClewEventContext ctx) {
      return false;
    }
  }

  /** A feed of three occurrences, positioned before the first of them. */
  static class StockSource implements ClewEventSource<StockLow, ByWarehouse, Long> {

    private static final long LAST = 3;

    @Override
    public Long head(ByWarehouse subscription, ClewEventContext ctx) {
      return 0L;
    }

    @Override
    public ClewEventPage<StockLow, Long> read(
        Long after, ByWarehouse subscription, ClewEventReadContext ctx) {
      long next = Math.min(LAST, after + ctx.maxEvents());
      List<ClewEventOccurrence<StockLow>> events =
          LongStream.rangeClosed(after + 1, next)
              .mapToObj(position ->
                  ClewEventOccurrence.of(
                      "stock-" + position,
                      Instant.now(),
                      new StockLow("item-" + position, subscription.warehouse())))
              .toList();
      return next < LAST ? ClewEventPage.more(events, next) : ClewEventPage.of(events, next);
    }
  }
}
