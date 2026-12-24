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
package org.jwcarman.clew.autoconfigure.events;

import java.time.Clock;
import javax.sql.DataSource;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.jdbc.JdbcEventStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Keeps clew's published events in the application's database when events are on, {@code
 * clew-event-jdbc} is on the classpath and {@code clew.events.store} is {@code jdbc} or unset. It
 * runs before the events' auto-configuration, whose in-memory store must see this one first.
 *
 * <p>It needs the {@link DataSource} and the {@link PlatformTransactionManager} the application
 * publishes with, as Spring Boot provides them: an event is written in the publisher's transaction.
 * Without either, startup fails, naming the missing bean. The tables must exist: the store never
 * runs DDL, and startup fails naming the script to create them with. The store is created after
 * Spring Boot's database initialization (Flyway, Liquibase or {@code spring.sql.init}), so tables
 * those create are found.
 */
@AutoConfiguration(
    afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
    before = ClewEventsAutoConfiguration.class)
@ConditionalOnBooleanProperty(ClewEventsAutoConfiguration.ENABLED)
@ConditionalOnClass(name = ClewEventStores.JDBC_STORE_CLASS)
@ConditionalOnProperty(name = "clew.events.store", havingValue = "jdbc", matchIfMissing = true)
public class ClewJdbcEventStoreAutoConfiguration {

  /** The event the startup check reads: none has this name, so the read finds nothing. */
  private static final String PROBE = "clew-table-probe";

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewJdbcEventStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a store class unless the conditions above have passed. */
  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ClewJdbcEventStoreProperties.class)
  static class Store {

    /** The JDBC-backed event store, unless the application defines its own. */
    @Bean
    @ConditionalOnMissingBean(EventStore.class)
    @DependsOnDatabaseInitialization
    JdbcEventStore clewEventStore(
        DataSource dataSource,
        PlatformTransactionManager transactions,
        ClewJdbcEventStoreProperties properties,
        ObjectProvider<Clock> applicationClock) {
      String prefix = properties.tablePrefix();
      JdbcEventStore store =
          new JdbcEventStore(
              dataSource,
              transactions,
              prefix,
              properties.readTimeout(),
              applicationClock.getIfAvailable(Clock::systemUTC));
      requireTables(store, prefix);
      return store;
    }

    /** Fails startup if a table is missing, which would else show only at the first event. */
    private static void requireTables(JdbcEventStore store, String prefix) {
      try {
        // Between them, these read every column.
        store.head(PROBE);
        store.read(PROBE, "jdbc:0", null, 1);
      } catch (BadSqlGrammarException e) {
        String script = store.schemaScript();
        throw new IllegalStateException(
            ("The JDBC event store's tables '%sevent' and '%sevent_counter' do not both exist, or"
                    + " not as clew's script creates them. Create them with %s, through Flyway,"
                    + " Liquibase or by hand, or with spring.sql.init.mode=always and"
                    + " spring.sql.init.schema-locations=%s; or set clew.events.jdbc.table-prefix"
                    + " to the prefix of the tables you created.")
                .formatted(prefix, prefix, script, script),
            e);
      }
    }
  }
}
