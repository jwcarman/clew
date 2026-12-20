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
 * Spring Boot Actuator support: the task store health indicator, the {@code info.clew} contributor
 * and the audit events of MCP calls and task state changes. Each needs Actuator on the classpath,
 * and none needs a web server.
 *
 * <p><strong>Internal.</strong> This package is not part of clew's API: it may change in any minor
 * version, without notice. The audit event types and data keys in {@link
 * org.jwcarman.clew.autoconfigure.actuate.ClewAuditEvents} are the exception: they are stable.
 */
package org.jwcarman.clew.autoconfigure.actuate;
