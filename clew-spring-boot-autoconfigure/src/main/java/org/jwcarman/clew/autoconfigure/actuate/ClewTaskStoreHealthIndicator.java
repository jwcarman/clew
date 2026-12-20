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
package org.jwcarman.clew.autoconfigure.actuate;

import org.jwcarman.clew.autoconfigure.task.ClewTaskStores;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Whether the task store can read its tasks: the contributor {@code clewTaskStore}. A durable store
 * is probed through the SPI with a read of a fresh task ID, which finds nothing, so any store,
 * clew's or not, is covered. The in-memory store is always up and is never called.
 *
 * <p>The details are the store's kind ({@value #STORE}) and, when down, the failure's simple class
 * name ({@value #ERROR}), never its message: {@code /actuator/health} is often open to anyone, and
 * a store's exception can name a JDBC URL or a host. The whole failure is logged.
 */
public final class ClewTaskStoreHealthIndicator implements HealthIndicator {

  /** The detail that names the store. */
  public static final String STORE = "store";

  /** The detail that names a failure's class. */
  public static final String ERROR = "error";

  private static final Logger LOG = LoggerFactory.getLogger(ClewTaskStoreHealthIndicator.class);

  private final TaskStore taskStore;
  private final String name;

  /**
   * Creates the indicator.
   *
   * @param store the application's task store
   */
  public ClewTaskStoreHealthIndicator(TaskStore store) {
    this.taskStore = store;
    this.name = storeName(store);
  }

  @Override
  public Health health() {
    if (taskStore instanceof InMemoryTaskStore) {
      return Health.up().withDetail(STORE, name).build();
    }
    try {
      taskStore.get(TaskIds.newId());
      return Health.up().withDetail(STORE, name).build();
    } catch (RuntimeException e) {
      LOG.warn("The {} task store failed its health check", name, e);
      return Health.down().withDetail(STORE, name).withDetail(ERROR, className(e)).build();
    }
  }

  /** The failure's simple class name, or its whole name for an anonymous class, which has none. */
  private static String className(RuntimeException e) {
    String simple = e.getClass().getSimpleName();
    return simple.isEmpty() ? e.getClass().getName() : simple;
  }

  /**
   * The store's kind: {@code memory}, {@code redis} or {@code jdbc} for clew's own, else the
   * store's simple class name.
   */
  static String storeName(TaskStore store) {
    if (store instanceof InMemoryTaskStore) {
      return ClewTaskStores.MEMORY;
    }
    return switch (store.getClass().getName()) {
      case ClewTaskStores.REDIS_STORE_CLASS -> ClewTaskStores.REDIS;
      case ClewTaskStores.JDBC_STORE_CLASS -> ClewTaskStores.JDBC;
      default -> store.getClass().getSimpleName();
    };
  }
}
