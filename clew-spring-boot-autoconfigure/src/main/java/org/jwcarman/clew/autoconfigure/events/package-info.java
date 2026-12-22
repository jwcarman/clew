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
 * MCP Events (beta): {@link org.jwcarman.clew.autoconfigure.events.EventRecordScanner} finds the
 * {@code @ClewEvent} records, {@link org.jwcarman.clew.autoconfigure.events.EventBeanResolver}
 * matches the application's access, predicate and source beans to them by their generic types, and
 * {@link org.jwcarman.clew.autoconfigure.events.ClewEventsAutoConfiguration} wires them when {@code
 * clew.events.enabled} is true. What the application publishes reaches the store through {@code
 * ClewEventBridge}, and {@code EventTrimmer} drops what is older than its retention.
 */
package org.jwcarman.clew.autoconfigure.events;
