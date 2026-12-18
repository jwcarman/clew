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

import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class PostgresTaskStoreContractIT extends TaskStoreContract {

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
  protected TaskStore store() {
    return store;
  }
}
