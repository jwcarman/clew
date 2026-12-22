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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** The startup warning about MariaDB's innodb_snapshot_isolation, on since 11.6.2. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MariadbSnapshotIsolationIT {

  @Container
  private static final MariaDBContainer NEW =
      new MariaDBContainer(DockerImageName.parse("mariadb:11.6"));

  @Container
  private static final MariaDBContainer OLD =
      new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

  /** Starts a store on the application's pool, and returns what it warns of. */
  private static List<String> warnings(
      MariaDBContainer container, String urlSuffix, String isolation) {
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(container.getJdbcUrl() + urlSuffix);
    config.setUsername(container.getUsername());
    config.setPassword(container.getPassword());
    config.setTransactionIsolation(isolation);
    config.setMaximumPoolSize(1);
    Logger logger = (Logger) LoggerFactory.getLogger(JdbcEventStore.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try (HikariDataSource pool = new HikariDataSource(config)) {
      JdbcEventFixture.store(pool, Clock.systemUTC());
    } finally {
      logger.detachAppender(appender);
    }
    return appender.list.stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Test
  void the_defaults_of_a_new_version_are_warned_of_naming_both_remedies() {
    assertThat(warnings(NEW, "", null))
        .singleElement()
        .asString()
        .contains("READ COMMITTED")
        .contains("?sessionVariables=innodb_snapshot_isolation=OFF");
  }

  @Test
  void the_setting_in_the_url_ends_the_warning() {
    assertThat(warnings(NEW, "?sessionVariables=innodb_snapshot_isolation=OFF", null)).isEmpty();
  }

  @Test
  void read_committed_ends_the_warning() {
    assertThat(warnings(NEW, "", "TRANSACTION_READ_COMMITTED")).isEmpty();
  }

  @Test
  void an_older_version_is_not_warned_of() {
    assertThat(warnings(OLD, "", null)).isEmpty();
  }
}
