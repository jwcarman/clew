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
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.engine.observe.DefaultClewEventObservationConvention;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;
import org.jwcarman.clew.engine.observe.DefaultClewTaskObservationConvention;

/**
 * The tag keys of clew's meters, and the filter that drops Micrometer's own {@code error} tag from
 * them.
 */
final class ClewMeterTags {

  private static final String ERROR = "error";
  private static final String ACTIVE = ".active";

  private ClewMeterTags() {}

  /**
   * The keys each clew meter may carry. Each meter name is listed with the same name plus {@code
   * .active}, which is Boot's long-task timer of the observation. A meter carries a subset of its
   * keys: a key appears only when it applies.
   */
  static Map<String, List<String>> keysByMeter() {
    Map<String, List<String>> keys = new LinkedHashMap<>();
    add(
        keys,
        DefaultClewRequestObservationConvention.NAME,
        DefaultClewRequestObservationConvention.LOW_CARDINALITY_KEYS);
    add(
        keys,
        DefaultClewTaskObservationConvention.ROUND.getName(),
        DefaultClewTaskObservationConvention.ROUND_KEYS);
    add(
        keys,
        DefaultClewTaskObservationConvention.STEP.getName(),
        DefaultClewTaskObservationConvention.STEP_KEYS);
    add(
        keys,
        DefaultClewEventObservationConvention.APPEND.getName(),
        DefaultClewEventObservationConvention.LOW_CARDINALITY_KEYS);
    add(
        keys,
        DefaultClewEventObservationConvention.TRIM.getName(),
        DefaultClewEventObservationConvention.LOW_CARDINALITY_KEYS);
    return keys;
  }

  private static void add(Map<String, List<String>> keys, String name, List<String> tagKeys) {
    keys.put(name, tagKeys);
    keys.put(name + ACTIVE, tagKeys);
  }

  /**
   * Drops Micrometer's own {@code error} tag from clew's meters. Micrometer adds it to every timer
   * of an observation, {@code none} on success; the conventions say a successful operation carries
   * no {@code error.type}, and clew's {@code error.type} already says how an operation failed.
   */
  static MeterFilter dropMicrometerErrorTag() {
    Map<String, List<String>> clew = keysByMeter();
    return new MeterFilter() {
      @Override
      public Meter.Id map(Meter.Id id) {
        if (!clew.containsKey(id.getName())) {
          return id;
        }
        List<Tag> kept = id.getTags().stream().filter(tag -> !ERROR.equals(tag.getKey())).toList();
        return kept.size() == id.getTags().size() ? id : id.replaceTags(kept);
      }
    };
  }
}
