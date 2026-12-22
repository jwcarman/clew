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

import java.time.Duration;
import java.time.Instant;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

final class TaskFixtures {

  static final Instant T0 = Instant.parse("2026-12-18T10:00:00Z");

  /** The ownership key of an issuer-less caller named alice. */
  static final String ALICE = "[null,\"alice\"]";

  /** The issuer-less caller named alice, whose key is {@link #ALICE}. */
  static final ClewIdentity ALICE_IDENTITY = new ClewIdentity(null, "alice", ClewClaims.NONE);

  private static final JsonMapper WIRE = JsonMapper.builder().build();

  private TaskFixtures() {}

  static TaskRecord working(String taskId, Duration ttl) {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JsonNodeFactory.instance.objectNode(),
            JsonNodeFactory.instance.objectNode(),
            ALICE,
            aliceAttributes(),
            TakeoverPolicy.RESUME,
            T0,
            ttl);
    return TaskRecord.of(taskId, "exec-" + taskId, request, JsonNodeFactory.instance.arrayNode());
  }

  /** The attributes of a task alice created: her identity. */
  static ObjectNode aliceAttributes() {
    return TaskIdentity.attributes(ALICE_IDENTITY, WIRE);
  }

  static TaskRecord working(String taskId) {
    return working(taskId, Duration.ofHours(1));
  }
}
