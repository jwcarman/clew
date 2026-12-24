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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class PostgresEventStoreContractIT extends JdbcEventStoreContract {

  @Container
  private static final PostgreSQLContainer CONTAINER =
      new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

  private static JdbcEventFixture database;

  @BeforeAll
  static void createTables() {
    database = JdbcEventFixture.of(CONTAINER, "postgresql");
  }

  @Override
  JdbcEventFixture database() {
    return database;
  }

  private static List<Consumer<JdbcEventStore>> reads() {
    return List.of(
        store -> store.head("a"),
        store -> store.heads(List.of("a")),
        store -> store.read("a", "jdbc:0", null, 1),
        store -> store.trim("a", Instant.EPOCH));
  }

  @ParameterizedTest
  @MethodSource("reads")
  @Timeout(20)
  void a_read_that_the_database_holds_up_fails_after_the_timeout(Consumer<JdbcEventStore> read)
      throws SQLException {
    JdbcEventStore impatient = impatient();
    try (Connection other = database.pool().getConnection();
        Statement statement = other.createStatement()) {
      other.setAutoCommit(false);
      statement.execute("LOCK TABLE clew_event, clew_event_counter IN ACCESS EXCLUSIVE MODE");

      assertThatThrownBy(() -> read.accept(impatient)).isInstanceOf(QueryTimeoutException.class);
      other.rollback();
    }
  }

  /** How long an append may wait is the application's setting. */
  @Test
  void an_append_has_no_timeout_of_the_stores() {
    JdbcEventStore impatient = impatient();
    impatient.append(List.of(new NewEvent("slow", "1", Instant.EPOCH, "{}")));
    JdbcTemplate jdbc = new JdbcTemplate(database.pool());
    jdbc.execute(
        """
        CREATE FUNCTION slow() RETURNS trigger LANGUAGE plpgsql AS
        $$ BEGIN PERFORM pg_sleep(1.5); RETURN NEW; END $$\
        """);
    jdbc.execute(
        "CREATE TRIGGER slow BEFORE INSERT ON clew_event FOR EACH ROW"
            + " WHEN (NEW.name = 'slow') EXECUTE FUNCTION slow()");

    impatient.append(List.of(new NewEvent("slow", "2", Instant.EPOCH, "{}")));

    assertThat(impatient.head("slow")).isEqualTo("jdbc:2");
  }

  private JdbcEventStore impatient() {
    return new JdbcEventStore(
        database.pool(),
        new JdbcTransactionManager(database.pool()),
        JdbcEventFixture.PREFIX,
        Duration.ofSeconds(1),
        Clock.systemUTC());
  }
}
