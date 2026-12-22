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

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.task.TaskStore;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class MariadbTaskStoreContractIT extends JdbcTaskStoreContract {

  @Container
  private static final MariaDBContainer MARIADB =
      new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

  private static DataSource dataSource;

  private final TaskStore store = JdbcFixture.emptyStore(dataSource);

  @BeforeAll
  static void createTable() {
    dataSource = JdbcFixture.dataSource(MARIADB);
    JdbcFixture.applySchema(dataSource, "mariadb");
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
   * The schema's collation, utf8mb4_nopad_bin, compares byte for byte with NO PAD, so case, accents
   * and trailing spaces all differ.
   */
  @Nested
  class Collation {

    private static final String TASK_ID = "task-1";
    private static final String OTHER_ID = "TASK-1";
    private static final String ALICE = "alice";
    private static final Duration TTL = Duration.ofHours(1);

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @Test
    void an_owner_differing_only_in_case_or_accent_owns_nothing() {
      store.create(JdbcFixture.task(TASK_ID, ALICE, now, TTL));

      assertThat(store.cancel(TASK_ID, "ALICE", now)).isFalse();
      assertThat(store.cancel(TASK_ID, "alicé", now)).isFalse();
      assertThat(store.cancel(TASK_ID, ALICE, now)).isTrue();
    }

    @Test
    void an_owner_differing_only_in_trailing_spaces_is_another_owner() {
      store.create(JdbcFixture.task(TASK_ID, ALICE, now, TTL));

      assertThat(store.cancel(TASK_ID, ALICE + " ", now)).isFalse();
      assertThat(store.cancel(TASK_ID, ALICE, now)).isTrue();
    }

    @Test
    void a_task_id_differing_only_in_case_is_another_task() {
      store.create(JdbcFixture.task(TASK_ID, ALICE, now, TTL));

      assertThat(store.get(OTHER_ID)).isEmpty();
      store.create(JdbcFixture.task(OTHER_ID, ALICE, now, TTL));
      assertThat(store.get(OTHER_ID)).isPresent();
    }
  }
}
