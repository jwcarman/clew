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

/**
 * The class each durable event store module is recognized by: its store's auto-configuration runs
 * only when the class is on the classpath. {@code ClewRuntimeHints} lists each for a native image.
 */
final class ClewEventStores {

  /** The class of {@code clew-event-redis}'s store. */
  static final String REDIS_STORE_CLASS = "org.jwcarman.clew.event.redis.RedisEventStore";

  /** The class of {@code clew-event-jdbc}'s store. */
  static final String JDBC_STORE_CLASS = "org.jwcarman.clew.event.jdbc.JdbcEventStore";

  /** The class of {@code clew-event-kafka}'s store. */
  static final String KAFKA_STORE_CLASS = "org.jwcarman.clew.event.kafka.KafkaEventStore";

  /** The class of {@code clew-event-nats}'s store. */
  static final String NATS_STORE_CLASS = "org.jwcarman.clew.event.nats.NatsEventStore";

  private ClewEventStores() {}
}
