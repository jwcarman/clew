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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MillisecondPrecisionTest {

  private static final Instant NANOS = Instant.parse("2026-12-18T10:00:00.123456789Z");
  private static final Instant MILLIS = Instant.parse("2026-12-18T10:00:00.123Z");

  @Test
  void a_request_keeps_milliseconds_of_its_time_and_ttl() {
    TaskRequest request =
        new TaskRequest(
            "job",
            null,
            null,
            null,
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            NANOS,
            Duration.ofSeconds(5).plusNanos(999_999));

    assertThat(request.createdAt()).isEqualTo(MILLIS);
    assertThat(request.ttl()).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void a_ttl_under_a_millisecond_is_not_positive() {
    Duration ttl = Duration.ofNanos(999_999);
    ObjectNode attributes = JsonNodeFactory.instance.objectNode();

    assertThatThrownBy(() ->
            new TaskRequest("job", null, null, null, attributes, TakeoverPolicy.RESUME, NANOS, ttl))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void a_phase_keeps_milliseconds_of_its_time() {
    TaskPhase phase = new TaskPhase(TaskState.WORKING, null, NANOS, null);

    assertThat(phase.lastUpdatedAt()).isEqualTo(MILLIS);
  }

  @Test
  void a_lease_keeps_milliseconds_of_its_deadline() {
    Lease lease = new Lease("node-a", NANOS, "token");

    assertThat(lease.expiresAt()).isEqualTo(MILLIS);
  }
}
