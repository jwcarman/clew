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
 * MCP Events: the {@code io.modelcontextprotocol/events} extension. {@link
 * org.jwcarman.clew.engine.event.EventCatalog} checks the declared events at startup and builds
 * their schemas, and {@link org.jwcarman.clew.engine.event.EventAppender} stores what the
 * application publishes; {@link org.jwcarman.clew.engine.event.EventHandlers} answers {@code
 * events/list} and {@code events/poll}, reading stored events with {@link
 * org.jwcarman.clew.engine.event.HostedPoll} and an application's own feed with {@link
 * org.jwcarman.clew.engine.event.SourcedPoll}. {@link org.jwcarman.clew.engine.event.EventStreams}
 * serves {@code events/stream}: one {@link org.jwcarman.clew.engine.event.EventWatch} finds what is
 * new for all streams of the node. The rest is the sealed cursors that say where a client goes on,
 * and the event store SPI, {@link org.jwcarman.clew.engine.event.EventStore}, with an in-memory
 * implementation.
 *
 * <p>The store and what it takes and returns ({@link org.jwcarman.clew.engine.event.NewEvent},
 * {@link org.jwcarman.clew.engine.event.StoredEvent} and {@link
 * org.jwcarman.clew.engine.event.EventRead}) are public API that other stores implement against,
 * and so is {@link org.jwcarman.clew.engine.event.InMemoryEventStore}. They are in beta, marked
 * {@link org.jwcarman.clew.api.ClewBeta}: they may change, incompatibly, between minor releases.
 *
 * <p>Everything else here is <strong>Internal</strong>: not part of clew's API, and it may change
 * in any minor version, without notice.
 */
package org.jwcarman.clew.engine.event;
