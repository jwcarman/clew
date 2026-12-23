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
 * org.jwcarman.clew.engine.event.SourcedPoll}. The rest is the sealed cursors a client polls with,
 * and the event store SPI, {@link org.jwcarman.clew.engine.event.EventStore}, with an in-memory
 * implementation.
 *
 * <p><strong>Internal.</strong> This package is not part of clew's API: it may change in any minor
 * version, without notice. Write against {@code clew-api} and {@code clew-model} instead.
 */
package org.jwcarman.clew.engine.event;
