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
package org.jwcarman.clew.event.jdbc;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class MysqlEventStoreContractIT extends JdbcEventStoreContract {

  @Container
  private static final MySQLContainer CONTAINER =
      new MySQLContainer(DockerImageName.parse("mysql:8.4"));

  private static JdbcEventFixture database;

  @BeforeAll
  static void createTables() {
    database = JdbcEventFixture.of(CONTAINER, "mysql");
  }

  @Override
  JdbcEventFixture database() {
    return database;
  }

  /** MySQL quotes the bytes it cannot store, under an SQLState that names no kind of failure. */
  @Test
  void a_failure_of_no_known_kind_says_nothing_of_the_payload() {
    JdbcEventFixture.applySchema(database.pool(), "mysql", "latin_");
    new JdbcTemplate(database.pool())
        .execute("ALTER TABLE latin_event MODIFY data LONGTEXT CHARACTER SET latin1 NOT NULL");
    JdbcEventStore latin =
        new JdbcEventStore(
            database.pool(),
            new JdbcTransactionManager(database.pool()),
            "latin_",
            JdbcEventFixture.READ_TIMEOUT,
            Clock.systemUTC());
    List<NewEvent> refused = List.of(new NewEvent("a", "id", Instant.EPOCH, "\"\uD83D\uDE80\""));

    assertThatThrownBy(() -> latin.append(refused))
        .isInstanceOf(UncategorizedSQLException.class)
        .hasMessageContaining("SQLState HY000, error code 1366")
        .hasMessageNotContaining("xF0");
  }
}
