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
package org.jwcarman.clew.task.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.dao.DataAccessException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.node.JsonNodeFactory;

@Testcontainers
class PostgresTaskStoreContractIT extends JdbcTaskStoreContract {

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

  private static DataSource dataSource;

  private final TaskStore store = JdbcFixture.emptyStore(dataSource);

  @BeforeAll
  static void createTable() {
    dataSource = JdbcFixture.dataSource(POSTGRES);
    JdbcFixture.applySchema(dataSource, "postgresql");
  }

  @Override
  DataSource database() {
    return dataSource;
  }

  @Override
  protected TaskStore store() {
    return store;
  }

  /**
   * PostgreSQL text cannot hold NUL, so the store refuses a status holding one, loudly, and changes
   * nothing; the engine strips NUL from status messages before they reach the store.
   */
  @Test
  void a_status_with_nul_is_refused_loudly() {
    Instant now = Instant.now();
    TaskRequest request =
        new TaskRequest(
            "slow",
            JsonNodeFactory.instance.objectNode(),
            null,
            "alice",
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            now,
            Duration.ofHours(1));
    Lease lease = new Lease("node-a", now.plusSeconds(30), "token-1");
    TaskRecord task =
        TaskRecord.of("nul", "exec-nul", request, JsonNodeFactory.instance.arrayNode())
            .withLease(lease);
    store.create(task);

    assertThatThrownBy(() -> store.reportStatus("nul", lease, "a\u0000b", now))
        .isInstanceOf(DataAccessException.class);
    assertThat(store.get("nul").orElseThrow().phase().statusMessage()).isNull();
  }
}
