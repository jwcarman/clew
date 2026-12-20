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
package org.jwcarman.clew.autoconfigure.task.jdbc;

import java.time.Clock;
import javax.sql.DataSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.ClewTaskStores;
import org.jwcarman.clew.autoconfigure.task.ConditionalOnClewTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.jdbc.JdbcTaskStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Keeps clew's tasks in a relational database when {@code clew-task-jdbc} is on the classpath. It
 * runs after Spring Boot's DataSource auto-configuration, which provides the database, and before
 * the engine's, whose in-memory store must see this one first. Without a {@link DataSource} it
 * stays out, and the engine refuses to fall back to memory unless {@code clew.tasks.store=memory}
 * asks for it. The table must exist: the store never runs DDL, and startup fails naming the script
 * to create it with. The store is created after Spring Boot's database initialization (Flyway,
 * Liquibase or {@code spring.sql.init}), so a table those create is found.
 */
@AutoConfiguration(
    afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
    before = ClewEngineAutoConfiguration.class)
@ConditionalOnClass(name = ClewTaskStores.JDBC_STORE_CLASS)
public class ClewJdbcTaskStoreAutoConfiguration {

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewJdbcTaskStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a store class unless the condition above has passed. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnBean(DataSource.class)
  @ConditionalOnClewTaskStore(ClewTaskStores.JDBC)
  @EnableConfigurationProperties(ClewJdbcTaskStoreProperties.class)
  static class Store {

    /** The JDBC-backed task store, unless the application defines its own. */
    @Bean
    @ConditionalOnMissingBean(TaskStore.class)
    @DependsOnDatabaseInitialization
    JdbcTaskStore clewTaskStore(
        DataSource dataSource,
        ClewJdbcTaskStoreProperties properties,
        ObjectProvider<Clock> applicationClock) {
      JdbcTaskTable.require(dataSource, properties.tableName());
      return new JdbcTaskStore(
          dataSource, properties.tableName(), ClewEngineAutoConfiguration.clock(applicationClock));
    }
  }
}
