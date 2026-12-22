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
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.Objects;
import javax.sql.DataSource;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;

/**
 * An application's side of one database: a connection pool, and JPA over it.
 *
 * @param pool the pool the application and the store share
 * @param jpa the application's JPA, over that pool
 */
record CallerDatabase(HikariDataSource pool, EntityManagerFactory jpa) implements AutoCloseable {

  /** Returns a pool over {@code database}, and JPA over the pool, the entities' table created. */
  static CallerDatabase open(DataSource database, boolean autoCommit) {
    // Hibernate creates the table over a pool that commits its DDL.
    create(database, true, "create").close();
    return create(database, autoCommit, "none");
  }

  private static CallerDatabase create(DataSource database, boolean autoCommit, String ddl) {
    HikariConfig config = new HikariConfig();
    config.setDataSource(database);
    config.setAutoCommit(autoCommit);
    config.setMaximumPoolSize(4);
    config.setMinimumIdle(0);
    config.setConnectionTimeout(5_000);
    HikariDataSource pool = new HikariDataSource(config);
    EntityManagerFactory jpa =
        new HibernatePersistenceConfiguration("clew")
            .managedClass(CallerNote.class)
            .property("jakarta.persistence.nonJtaDataSource", pool)
            .property("hibernate.hbm2ddl.auto", ddl)
            .createEntityManagerFactory();
    return new CallerDatabase(pool, jpa);
  }

  /** A transaction manager as an application with JPA has it. */
  JpaTransactionManager transactionManager() {
    JpaTransactionManager manager = new JpaTransactionManager(jpa);
    manager.setJpaDialect(new HibernateJpaDialect());
    manager.setDataSource(pool);
    return manager;
  }

  /** The entity manager of the calling thread's transaction. */
  EntityManager entities() {
    return Objects.requireNonNull(EntityManagerFactoryUtils.getTransactionalEntityManager(jpa));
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
