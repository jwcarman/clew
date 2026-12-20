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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import tools.jackson.databind.node.JsonNodeFactory;

/** Databases for the store's tests, with the shipped schema applied. */
final class JdbcFixture {

  static final String TABLE = "clew_task";
  static final String HOST = "127.0.0.1";

  private JdbcFixture() {}

  /** Returns an in-process H2 database that lives until the JVM exits. */
  static DataSource h2(String name) {
    return new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1");
  }

  /** Returns a data source for a started container, reached at {@link #HOST}. */
  static DataSource dataSource(JdbcDatabaseContainer<?> container) {
    String url =
        container.getJdbcUrl().replace("//" + container.getHost() + ":", "//" + HOST + ":");
    return new DriverManagerDataSource(url, container.getUsername(), container.getPassword());
  }

  /**
   * Applies the shipped schema of {@code platform} twice, creating the table {@code table}: the
   * script creates only what is missing, so the second run must change nothing. The script is a
   * series of statements, each ending in a semicolon, after comment lines.
   */
  static void applySchema(DataSource dataSource, String platform, String table) {
    applyOnce(dataSource, platform, table);
    applyOnce(dataSource, platform, table);
  }

  private static void applyOnce(DataSource dataSource, String platform, String table) {
    String script =
        script(platform)
            .lines()
            .filter(line -> !line.startsWith("--"))
            .collect(Collectors.joining("\n"))
            .replace(TABLE, table);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    for (String statement : script.split(";")) {
      if (!statement.isBlank()) {
        jdbc.execute(statement);
      }
    }
  }

  /** Applies the shipped schema of {@code platform} as it is. */
  static void applySchema(DataSource dataSource, String platform) {
    applySchema(dataSource, platform, TABLE);
  }

  private static String script(String platform) {
    String name = "org/jwcarman/clew/task/jdbc/schema-" + platform + ".sql";
    try (InputStream in = JdbcFixture.class.getClassLoader().getResourceAsStream(name)) {
      if (in == null) {
        throw new IllegalStateException("No " + name + " on the classpath");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read " + name, e);
    }
  }

  /** Deletes every row of the default table and returns a store over it. */
  static JdbcTaskStore emptyStore(DataSource dataSource) {
    return emptyStore(dataSource, TABLE);
  }

  /** Deletes every row of {@code table} and returns a store over it. */
  static JdbcTaskStore emptyStore(DataSource dataSource, String table) {
    new JdbcTemplate(dataSource).update("DELETE FROM " + table);
    return new JdbcTaskStore(dataSource, table, Clock.systemUTC());
  }

  /** A working task with no lease, created at {@code createdAt} with a ttl of {@code ttl}. */
  static TaskRecord task(String taskId, String owner, Instant createdAt, Duration ttl) {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JsonNodeFactory.instance.objectNode(),
            JsonNodeFactory.instance.objectNode(),
            owner,
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            createdAt,
            ttl);
    return TaskRecord.of(taskId, "exec-" + taskId, request, JsonNodeFactory.instance.arrayNode());
  }
}
