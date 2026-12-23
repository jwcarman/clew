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
package org.jwcarman.clew.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.Observation.Event;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestObservationTest {

  private static final class Convention implements ObservationConvention<Observation.Context> {
    @Override
    public boolean supportsContext(Observation.Context context) {
      return true;
    }

    @Override
    public String getName() {
      return "by.convention";
    }
  }

  private final TestObservationRegistry registry = TestObservationRegistry.create();
  private final Observation observed = Observation.createNotStarted("request", registry);
  private final RequestObservation observation = new RequestObservation(observed, registry);

  @Test
  void what_is_set_on_it_reaches_the_observation() {
    Observation parent = Observation.createNotStarted("parent", registry);

    observation
        .contextualName("GET it")
        .parentObservation(parent)
        .lowCardinalityKeyValue(KeyValue.of("low", "1"))
        .highCardinalityKeyValue(KeyValue.of("high", "2"))
        .observationConvention(new Convention())
        .start()
        .event(Event.of("noted"))
        .stop();

    Observation.Context context = observation.getContext();
    assertThat(context).isSameAs(observed.getContext());
    assertThat(context.getContextualName()).isEqualTo("GET it");
    assertThat(context.getParentObservation()).isSameAs(parent);
    assertThat(context.getLowCardinalityKeyValue("low")).isNotNull();
    assertThat(context.getHighCardinalityKeyValue("high")).isNotNull();
    assertThat(context.getName()).isEqualTo("by.convention");
  }

  @Test
  void it_is_current_until_it_stops() {
    List<Boolean> current = new ArrayList<>();

    observation.observe(() -> {
      current.add(registry.getCurrentObservation() != null);
      observation.stop();
      current.add(registry.getCurrentObservation() != null);
    });

    assertThat(current).containsExactly(true, false);
  }

  /** As the HTTP request's observation is, which the transport makes current. */
  @Test
  void a_thread_that_leaves_it_is_in_no_observation_until_the_request_ends() {
    Observation outer = Observation.start("outer", registry);
    List<Observation> current = new ArrayList<>();

    try (var _ = outer.openScope()) {
      observation.observe(() -> {
        observation.leave();
        observation.leave();
        current.add(registry.getCurrentObservation());
      });
      current.add(registry.getCurrentObservation());
    }
    current.add(registry.getCurrentObservation());

    assertThat(current).containsExactly(null, outer, null);
  }

  @Test
  void it_stops_once_and_takes_no_error_after_that() {
    observation.observe(() -> {
      observation.stop();
      observation.error(new IllegalStateException("too late"));
    });

    assertThat(observation.getContext().getError()).isNull();
  }
}
