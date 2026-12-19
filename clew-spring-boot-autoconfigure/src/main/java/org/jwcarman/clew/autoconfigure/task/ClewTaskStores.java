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
package org.jwcarman.clew.autoconfigure.task;

import java.util.List;
import org.springframework.util.ClassUtils;

/**
 * Which task stores exist and which are on the classpath: the one place that knows, for both the
 * {@link OnClewTaskStoreCondition} and the in-memory store's guard.
 */
public final class ClewTaskStores {

  /** The property that selects the store. */
  public static final String PROPERTY = "clew.tasks.store";

  public static final String MEMORY = "memory";
  public static final String REDIS = "redis";
  public static final String JDBC = "jdbc";

  /** The values of {@link #PROPERTY}. */
  public static final List<String> VALID = List.of(MEMORY, REDIS, JDBC);

  public static final String REDIS_STORE_CLASS = "org.jwcarman.clew.task.redis.RedisTaskStore";
  public static final String JDBC_STORE_CLASS = "org.jwcarman.clew.task.jdbc.JdbcTaskStore";

  private static final String OR_MEMORY = " or set " + PROPERTY + "=" + MEMORY;

  private ClewTaskStores() {}

  /** Returns whether the module of the durable store {@code store} is on the classpath. */
  static boolean isPresent(String store, ClassLoader classLoader) {
    return ClassUtils.isPresent(storeClass(store), classLoader);
  }

  /**
   * Refuses to fall back to the in-memory store when a durable store was meant: that would hide the
   * misconfiguration until tasks vanished at the first restart.
   *
   * @param store the configured {@code clew.tasks.store}, or {@code null} when unset
   * @throws IllegalStateException if the property asks for a durable store, or is unset while a
   *     durable store is on the classpath
   */
  public static void requireMemoryAllowed(String store, ClassLoader classLoader) {
    if (MEMORY.equals(store)) {
      return;
    }
    boolean redis = isPresent(REDIS, classLoader);
    boolean jdbc = isPresent(JDBC, classLoader);
    if (store == null && redis && jdbc) {
      throw new IllegalStateException(
          "Both clew-task-redis and clew-task-jdbc are on the classpath; set "
              + PROPERTY
              + " to redis or jdbc");
    }
    if (store != null && !isPresent(store, classLoader)) {
      throw new IllegalStateException(
          PROPERTY + "=" + store + " but clew-task-" + store + " is not on the classpath");
    }
    if (redis || jdbc) {
      String chosen = chosenStore(store, redis);
      throw new IllegalStateException(
          "clew-task-"
              + chosen
              + " is on the classpath but no "
              + (REDIS.equals(chosen) ? "RedisConnectionFactory" : "DataSource")
              + " bean exists; configure "
              + (REDIS.equals(chosen) ? "Redis" : "a DataSource")
              + OR_MEMORY);
    }
  }

  private static String chosenStore(String store, boolean redisPresent) {
    if (store != null) {
      return store;
    }
    return redisPresent ? REDIS : JDBC;
  }

  private static String storeClass(String store) {
    return REDIS.equals(store) ? REDIS_STORE_CLASS : JDBC_STORE_CLASS;
  }
}
