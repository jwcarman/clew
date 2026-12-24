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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/** What does not depend on the database: the names of the tables, and the choice of the SQL. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JdbcEventStoreTest {

  private static final Duration TIMEOUT = JdbcEventFixture.READ_TIMEOUT;
  private static final DataSource H2 = JdbcEventFixture.h2("store").pool();

  private final PlatformTransactionManager transactions = new JdbcTransactionManager(H2);
  private final Clock clock = Clock.systemUTC();

  @Test
  void the_tables_start_with_the_prefix() {
    JdbcEventFixture.applySchema(H2, "h2", "mcp_");
    JdbcEventStore other = new JdbcEventStore(H2, transactions, "public.mcp_", TIMEOUT, clock);

    other.append(List.of(new NewEvent("a", "id", Instant.EPOCH, "{}")));

    assertThat(other.head("a")).isEqualTo("jdbc:1");
    assertThat(JdbcEventFixture.store(H2, clock).head("a")).isEqualTo("jdbc:0");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "clew-", "a.b.c_", "clew_; DROP TABLE users; --"})
  void a_prefix_that_is_not_an_identifier_is_refused(String prefix) {
    assertThatThrownBy(() -> new JdbcEventStore(H2, transactions, prefix, TIMEOUT, clock))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("'" + prefix + "'");
  }

  /** A statement's timeout is in whole seconds, and 0 would be none. */
  @Test
  void a_read_timeout_of_less_than_a_second_is_refused() {
    Duration timeout = Duration.ofMillis(999);

    assertThatThrownBy(() -> new JdbcEventStore(H2, transactions, "clew_", timeout, clock))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("readTimeout must be at least 1s, not PT0.999S");
  }

  /** Each statement would commit alone, and a reader could go past an event that commits later. */
  @Test
  void a_transaction_manager_of_another_data_source_is_refused() {
    PlatformTransactionManager other =
        new JdbcTransactionManager(JdbcEventFixture.h2("other").pool());

    assertThatThrownBy(() -> new JdbcEventStore(H2, other, "clew_", TIMEOUT, clock))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(
            "The JDBC event store's transaction manager does not manage its DataSource, so clients"
                + " could miss events. With two data sources, mark the DataSource and its own"
                + " transaction manager both @Primary, or define a JdbcEventStore bean with the two"
                + " that belong together.");
  }

  private static Stream<DataSource> proxies() {
    return Stream.of(
        new LazyConnectionDataSourceProxy(H2), new TransactionAwareDataSourceProxy(H2));
  }

  @ParameterizedTest
  @MethodSource("proxies")
  void a_proxy_of_the_managers_data_source_is_accepted(DataSource proxy) {
    JdbcEventStore proxied = JdbcEventFixture.store(proxy, clock);
    String name = proxy.getClass().getSimpleName();

    proxied.append(List.of(new NewEvent(name, "id", Instant.EPOCH, "{}")));

    assertThat(proxied.head(name)).isEqualTo("jdbc:1");
  }

  @Test
  void a_database_clew_has_no_sql_for_is_refused_naming_those_it_has() {
    assertThatThrownBy(() -> new JdbcEventStatements("Oracle", "clew_"))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(
            "clew-event-jdbc does not support the database 'Oracle'; use PostgreSQL, MySQL,"
                + " MariaDB or H2, or define an EventStore bean of your own");
  }

  @ParameterizedTest
  @ValueSource(strings = {"PostgreSQL", "MySQL", "MariaDB", "H2"})
  void every_supported_database_has_its_script(String product) {
    String script = new JdbcEventStatements(product, "clew_").schemaScript;

    assertThat(getClass().getClassLoader().getResource(script)).as(script).isNotNull();
  }

  @Test
  void the_store_names_the_script_of_its_database() {
    assertThat(JdbcEventFixture.store(H2, clock).schemaScript())
        .isEqualTo("classpath:org/jwcarman/clew/event/jdbc/schema-h2.sql");
  }
}
