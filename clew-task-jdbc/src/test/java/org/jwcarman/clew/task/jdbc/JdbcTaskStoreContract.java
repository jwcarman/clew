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
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The contract for a {@link JdbcTaskStore}, whose sweep deletes the expired rows, and whose reads
 * hold no snapshot in a caller's transaction.
 */
abstract class JdbcTaskStoreContract extends TaskStoreContract {

  /** The database of the test class, whose connections are not pooled. */
  abstract DataSource database();

  @Override
  protected void sweep() {
    ((JdbcTaskStore) store()).deleteExpired(Instant.now());
  }

  @ParameterizedTest(name = "JPA {0}, auto-commit {1}")
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void a_later_read_sees_what_was_committed_after_an_earlier_one(boolean jpa, boolean autoCommit) {
    try (CallerDatabase caller = CallerDatabase.open(database(), autoCommit)) {
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);
      PlatformTransactionManager manager =
          jpa ? caller.jpaTransactionManager() : caller.jdbcTransactionManager();

      new TransactionTemplate(manager)
          .executeWithoutResult(_ -> {
            assertThat(store.get("later")).isEmpty();
            CompletableFuture.runAsync(() ->
                    store()
                        .create(
                            JdbcFixture.task("later", "alice", Instant.now(), Duration.ofHours(1))))
                .join();
            assertThat(store.get("later")).isPresent();
          });
    }
  }
}
