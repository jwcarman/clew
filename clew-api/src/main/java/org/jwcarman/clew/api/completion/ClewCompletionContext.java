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
package org.jwcarman.clew.api.completion;

import org.jwcarman.clew.api.ClewRequestContext;

/**
 * The running request of a {@link ClewCompletion} method: declare a parameter of this type and clew
 * passes it in. It holds the caller's identity only. A completion answers as the user types, so it
 * neither steps, elicits nor reports progress; the MCP specification forbids asking the user for
 * input while completing.
 */
public interface ClewCompletionContext extends ClewRequestContext {}
