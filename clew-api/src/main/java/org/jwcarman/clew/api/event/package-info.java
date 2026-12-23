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
 * MCP Events: declaring an event a client can poll for, deciding who may subscribe to it and which
 * occurrences a subscriber gets, and serving occurrences from a feed the application already has.
 *
 * <p>Start from {@link ClewEvent}. Clew serves events only when {@code clew.events.enabled} is
 * true; the default is false.
 *
 * <p><strong>Public API.</strong> This package is for server authors, but it is beta, so clew's
 * semver contract does not cover it yet: it may change between minor releases. It implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 */
@ClewBeta
package org.jwcarman.clew.api.event;

import org.jwcarman.clew.api.ClewBeta;
