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

import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** The shipped MariaDB script on MariaDB 10.6, the oldest supported version. */
@Testcontainers
class Mariadb106EventStoreContractIT extends JdbcEventStoreContract {

  @Container
  private static final MariaDBContainer CONTAINER =
      new MariaDBContainer(DockerImageName.parse("mariadb:10.6"));

  private static JdbcEventFixture database;

  @BeforeAll
  static void createTables() {
    database = JdbcEventFixture.of(CONTAINER, "mariadb");
  }

  @Override
  JdbcEventFixture database() {
    return database;
  }
}
