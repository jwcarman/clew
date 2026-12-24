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

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * One database for the store's tests, with the shipped schema applied, and three pools over it as
 * an application may configure them.
 *
 * @param pool the usual pool, whose connections commit each statement outside a transaction
 * @param manualCommit a pool with auto-commit off
 * @param readOnly a pool of read-only connections
 */
record JdbcEventFixture(
    DataSource pool, DataSource manualCommit, DataSource readOnly, EntityManagerFactory jpa) {

  static final String PREFIX = "clew_";
  static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

  /** Returns an in-process H2 database that lives until the JVM exits. */
  static JdbcEventFixture h2(String name) {
    return create("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "", "h2");
  }

  /** Returns a started container's database, reached at 127.0.0.1. */
  static JdbcEventFixture of(JdbcDatabaseContainer<?> container, String platform) {
    String url = container.getJdbcUrl().replace("//" + container.getHost() + ":", "//127.0.0.1:");
    return create(url, container.getUsername(), container.getPassword(), platform);
  }

  private static JdbcEventFixture create(
      String url, String user, String password, String platform) {
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(url);
    config.setUsername(user);
    config.setPassword(password);
    config.setMaximumPoolSize(16);
    config.setMinimumIdle(0);
    DataSource pool = new HikariDataSource(config);
    config.setAutoCommit(false);
    DataSource manualCommit = new HikariDataSource(config);
    config.setAutoCommit(true);
    config.setReadOnly(true);
    // The script creates only what is missing, so a second run must change nothing.
    applySchema(pool, platform, PREFIX);
    applySchema(pool, platform, PREFIX);
    EntityManagerFactory jpa =
        new HibernatePersistenceConfiguration("clew")
            .managedClass(Shipment.class)
            .property("jakarta.persistence.nonJtaDataSource", pool)
            .property("hibernate.hbm2ddl.auto", "create")
            .createEntityManagerFactory();
    return new JdbcEventFixture(pool, manualCommit, new HikariDataSource(config), jpa);
  }

  /**
   * Runs the shipped script of {@code platform}, a series of statements that each end in a
   * semicolon after comment lines, for tables that start with {@code prefix}.
   */
  static void applySchema(DataSource dataSource, String platform, String prefix) {
    String script =
        script(platform)
            .lines()
            .filter(line -> !line.startsWith("--"))
            .collect(Collectors.joining("\n"))
            .replace(PREFIX, prefix);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    List.of(script.split(";")).stream()
        .filter(statement -> !statement.isBlank())
        .forEach(jdbc::execute);
  }

  private static String script(String platform) {
    String name = "org/jwcarman/clew/event/jdbc/schema-" + platform + ".sql";
    try (InputStream in = JdbcEventFixture.class.getClassLoader().getResourceAsStream(name)) {
      if (in == null) {
        throw new IllegalStateException("No " + name + " on the classpath");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read " + name, e);
    }
  }

  static JdbcEventStore store(DataSource dataSource, Clock clock) {
    PlatformTransactionManager transactions = new JdbcTransactionManager(dataSource);
    return new JdbcEventStore(dataSource, transactions, PREFIX, READ_TIMEOUT, clock);
  }

  /** A clock that stands still until a test moves it. */
  static final class MutableClock extends Clock {

    private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("withZone");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
