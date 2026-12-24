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

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.context.annotation.Bean;

/**
 * Gives {@code mcp.server.operation.duration} the histogram buckets the OpenTelemetry MCP semantic
 * conventions advise, whatever the meter registry. Without them every registry would pick its own
 * (or none), and dashboards built on the semantic conventions would not line up.
 *
 * <p>It also drops Micrometer's {@code error} tag from clew's meters (see {@link ClewMeterTags}),
 * and meters the event streams (see {@link EventStreamMeters}).
 *
 * <p>Boot applies {@link MeterFilter} beans to its meter registries. An application that wants
 * other buckets declares its own bean named {@value #BEAN_NAME}, which replaces this one, as do the
 * {@code management.metrics.distribution.*} properties for a meter they name.
 */
@AutoConfiguration(
    afterName =
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration")
@ConditionalOnClass(MeterFilter.class)
public class ClewMetricsAutoConfiguration {

  /** The bean's name, which an application's own bucket filter takes to replace this one. */
  static final String BEAN_NAME = "clewOperationDurationBuckets";

  /** The name of the bean that hears of the event streams, by which they ask for it. */
  public static final String STREAM_METERS = "clewEventStreamMeters";

  /** The advisory bucket boundaries of the semantic conventions, in seconds. */
  static final double[] BOUNDARIES_SECONDS = {
    0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120, 300
  };

  private static final double NANOS_PER_SECOND = 1_000_000_000d;

  /**
   * Drops Micrometer's own {@code error} tag from clew's meters, on every registry, so the metric
   * and the span carry the same {@code error.type} and a success carries none.
   */
  @Bean
  MeterFilter clewMeterErrorTag() {
    return ClewMeterTags.dropMicrometerErrorTag();
  }

  /** Counts the event streams, in the application's registry if it has one. */
  @Bean(STREAM_METERS)
  @ConditionalOnSingleCandidate(MeterRegistry.class)
  EventStreamMeters clewEventStreamMeters(MeterRegistry meters) {
    return new EventStreamMeters(meters);
  }

  @Bean(BEAN_NAME)
  @ConditionalOnMissingBean(name = BEAN_NAME)
  MeterFilter clewOperationDurationBuckets() {
    // A timer's service level objectives are in nanoseconds, whatever unit it exports in.
    double[] nanos = new double[BOUNDARIES_SECONDS.length];
    for (int i = 0; i < nanos.length; i++) {
      nanos[i] = BOUNDARIES_SECONDS[i] * NANOS_PER_SECOND;
    }
    DistributionStatisticConfig buckets =
        DistributionStatisticConfig.builder().serviceLevelObjectives(nanos).build();
    return new MeterFilter() {
      @Override
      public DistributionStatisticConfig configure(
          Meter.Id id, DistributionStatisticConfig config) {
        if (DefaultClewRequestObservationConvention.NAME.equals(id.getName())) {
          // The config so far wins, so Boot's management.metrics.distribution.* properties do too.
          return config.merge(buckets);
        }
        return config;
      }
    };
  }
}
