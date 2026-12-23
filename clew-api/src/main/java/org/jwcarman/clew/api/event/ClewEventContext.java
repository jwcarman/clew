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
package org.jwcarman.clew.api.event;

import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.api.ClewRequestContext;

/**
 * The poll or stream being served, as the beans that serve an event see it: clew passes it to
 * {@link ClewEventAccess}, {@link ClewEventPredicate} and {@link ClewEventSource}. It holds the
 * caller's identity only. Serving an event neither steps, elicits nor reports progress.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 */
@ClewBeta
public interface ClewEventContext extends ClewRequestContext {}
