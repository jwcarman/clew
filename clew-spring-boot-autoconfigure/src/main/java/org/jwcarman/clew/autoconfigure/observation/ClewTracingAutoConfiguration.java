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

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;

/**
 * Registers clew's receiver tracing handler (see {@link ClewReceiverTracingObservationHandler})
 * when Micrometer Tracing has a {@link Tracer} and a {@link Propagator}.
 *
 * <p>It runs after Boot's {@link MicrometerTracingAutoConfiguration}, whose own receiver handler is
 * {@code @ConditionalOnMissingBean}: clew's handler is one too, so registered first it would switch
 * Boot's off, and the HTTP server span would no longer join the request's {@code traceparent}
 * header. Boot groups the tracing handlers first-match in {@code @Order} order, so clew's, one
 * ahead of Boot's, takes clew's requests and leaves every other receiver context to Boot's.
 */
@AutoConfiguration(after = MicrometerTracingAutoConfiguration.class)
@ConditionalOnClass(Tracer.class)
@ConditionalOnBean({Tracer.class, Propagator.class})
public class ClewTracingAutoConfiguration {

  /** One ahead of Boot's receiver handler, which would otherwise take clew's requests too. */
  @Bean
  @Order(MicrometerTracingAutoConfiguration.RECEIVER_TRACING_OBSERVATION_HANDLER_ORDER - 1)
  ClewReceiverTracingObservationHandler clewReceiverTracingObservationHandler(
      Tracer tracer, Propagator propagator) {
    return new ClewReceiverTracingObservationHandler(tracer, propagator);
  }
}
