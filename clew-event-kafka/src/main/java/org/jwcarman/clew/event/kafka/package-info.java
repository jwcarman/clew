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
/**
 * A Kafka-backed {@code EventStore}: published events live in Kafka topics, so every node of a clew
 * server shares them and they survive a restart. Add {@code clew-event-kafka} to the classpath,
 * create a topic for each event, configure {@code spring.kafka.bootstrap-servers}, and the
 * auto-configuration uses it.
 */
package org.jwcarman.clew.event.kafka;
