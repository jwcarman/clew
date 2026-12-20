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

/**
 * The class each durable store module is recognized by: its store's auto-configuration runs only
 * when the class is on the classpath. {@code ClewRuntimeHints} lists both for a native image.
 */
final class ClewTaskStores {

  /** The class of {@code clew-task-redis}'s store. */
  static final String REDIS_STORE_CLASS = "org.jwcarman.clew.task.redis.RedisTaskStore";

  /** The class of {@code clew-task-jdbc}'s store. */
  static final String JDBC_STORE_CLASS = "org.jwcarman.clew.task.jdbc.JdbcTaskStore";

  private ClewTaskStores() {}
}
