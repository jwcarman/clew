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

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import javax.sql.DataSource;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * An application's side of one database: a connection pool, and JPA over it.
 *
 * @param pool the pool the application and the store share
 * @param jpa the application's JPA, over that pool
 */
record CallerDatabase(HikariDataSource pool, EntityManagerFactory jpa) implements AutoCloseable {

  /** Returns a pool over {@code database}, and JPA over the pool. */
  static CallerDatabase open(DataSource database, boolean autoCommit) {
    HikariConfig config = new HikariConfig();
    config.setDataSource(database);
    config.setAutoCommit(autoCommit);
    config.setMaximumPoolSize(4);
    config.setMinimumIdle(0);
    config.setConnectionTimeout(5_000);
    HikariDataSource pool = new HikariDataSource(config);
    EntityManagerFactory jpa =
        new HibernatePersistenceConfiguration("clew")
            .property("jakarta.persistence.nonJtaDataSource", pool)
            .createEntityManagerFactory();
    return new CallerDatabase(pool, jpa);
  }

  /** A transaction manager as an application with JPA has it. */
  PlatformTransactionManager jpaTransactionManager() {
    JpaTransactionManager manager = new JpaTransactionManager(jpa);
    manager.setJpaDialect(new HibernateJpaDialect());
    manager.setDataSource(pool);
    return manager;
  }

  /** A transaction manager as an application with plain JDBC has it. */
  PlatformTransactionManager jdbcTransactionManager() {
    return new JdbcTransactionManager(pool);
  }

  /** How many of the pool's connections are in use. */
  int connectionsInUse() {
    return pool.getHikariPoolMXBean().getActiveConnections();
  }

  @Override
  public void close() {
    jpa.close();
    pool.close();
  }
}
