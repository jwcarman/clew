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
 * Micrometer observations and MDC keys for the engine (design §12): one observation per request,
 * one per task execution round and one per executed step, made with the Micrometer Observation API
 * directly.
 *
 * <p>{@link org.jwcarman.clew.engine.observe.ClewObservations} holds the registry and the optional
 * conventions; with {@link org.jwcarman.clew.engine.observe.ClewObservations#NOOP} the engine
 * observes nothing and builds no request context. The contexts carry what a handler such as an
 * audit handler reads; the default conventions turn them into the OpenTelemetry MCP
 * semantic-convention names and keys. A {@link
 * org.jwcarman.clew.engine.observe.ClewRequestObservationConvention} or {@link
 * org.jwcarman.clew.engine.observe.ClewTaskObservationConvention} replaces a default, the
 * Micrometer way.
 *
 * <p>{@link org.jwcarman.clew.engine.observe.ClewMdc} names the MDC keys the engine sets while it
 * handles a request or runs a task round, and restores afterwards.
 */
package org.jwcarman.clew.engine.observe;
