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
package org.jwcarman.clew.autoconfigure.observation;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.engine.event.StreamEnd;
import org.jwcarman.clew.engine.event.StreamListener;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventStreamMetersTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final EventStreamMeters listener = new EventStreamMeters(meters);

  private double open(String event) {
    return meters.get("clew.event.streams").tag("clew.event.name", event).gauge().value();
  }

  @Test
  void the_open_streams_of_each_event_are_gauged() {
    listener.opened("shipped");
    listener.opened("shipped");
    listener.opened("delayed");
    listener.ended("shipped", StreamEnd.CLIENT, Duration.ofSeconds(1));

    assertThat(open("shipped")).isEqualTo(1);
    assertThat(open("delayed")).isEqualTo(1);
  }

  @Test
  void each_event_sent_is_counted_by_its_name() {
    listener.pushed("shipped");
    listener.pushed("shipped");
    listener.pushed("delayed");

    assertThat(meters.get("clew.event.pushed").tag("clew.event.name", "shipped").counter().count())
        .isEqualTo(2);
    assertThat(meters.get("clew.event.pushed").tag("clew.event.name", "delayed").counter().count())
        .isEqualTo(1);
  }

  /** It is counted for each event on each stream, and a look in the registry builds an ID. */
  @Test
  void an_events_counter_is_looked_up_once() {
    listener.pushed("shipped");
    meters.clear();
    listener.pushed("shipped");

    assertThat(meters.getMeters()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "CLIENT, client",
    "REVOKED, revoked",
    "SHUTDOWN, shutdown",
    "LIFETIME, lifetime",
    "EXPIRED, expired",
    "ERROR, error"
  })
  void a_streams_time_is_tagged_with_why_it_ended(StreamEnd end, String tag) {
    listener.opened("shipped");
    listener.ended("shipped", end, Duration.ofMinutes(3));

    Timer timer =
        meters
            .get("clew.event.stream.duration")
            .tags("clew.event.name", "shipped", "clew.event.stream.end", tag)
            .timer();
    assertThat(timer.count()).isEqualTo(1);
    assertThat(timer.totalTime(TimeUnit.MINUTES)).isEqualTo(3);
  }

  @Nested
  class The_bean {

    private final ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ClewMetricsAutoConfiguration.class));

    @Test
    void there_is_none_without_a_meter_registry() {
      runner.run(context -> assertThat(context).doesNotHaveBean(StreamListener.class));
    }

    @Test
    void it_counts_in_the_registry_boot_makes() {
      runner
          .withConfiguration(
              AutoConfigurations.of(
                  MetricsAutoConfiguration.class,
                  SimpleMetricsExportAutoConfiguration.class,
                  CompositeMeterRegistryAutoConfiguration.class))
          .run(context -> {
            context.getBean(StreamListener.class).pushed("shipped");

            assertThat(
                    context.getBean(MeterRegistry.class).get("clew.event.pushed").counter().count())
                .isEqualTo(1);
          });
    }
  }
}
