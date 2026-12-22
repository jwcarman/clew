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

class JdbcTaskStoreH2ContractTest extends JdbcTaskStoreContract {

  private static final DataSource DATA_SOURCE = JdbcFixture.h2("contract");

  private final TaskStore store = JdbcFixture.emptyStore(DATA_SOURCE);

  @BeforeAll
  static void createTable() {
    JdbcFixture.applySchema(DATA_SOURCE, "h2");
  }

  @Override
  DataSource database() {
    return DATA_SOURCE;
  }

  @Override
  protected TaskStore store() {
    return store;
  }
}
