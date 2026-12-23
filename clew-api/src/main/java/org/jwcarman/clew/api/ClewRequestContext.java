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
package org.jwcarman.clew.api;

import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;

/**
 * The running request, as every handler sees it: who is calling. Each handler kind takes its own
 * context type, which extends this one: a {@link ClewTool} method takes a {@link ClewToolContext},
 * a {@link ClewPrompt} method a {@link ClewPromptContext}, a {@link ClewResource} or {@link
 * ClewResourceTemplate} method a {@link ClewResourceContext}, and a {@link ClewCompletion} method a
 * {@link ClewCompletionContext}. Declare a parameter of the handler's own type and clew passes it
 * in. It is never an argument and never appears in a schema. Declare it plainly: a context
 * parameter with {@link ClewParam}, one wrapped in another type (such as {@code
 * Optional<ClewToolContext>}), a type of your own that extends one, or the context type of another
 * handler kind, fails startup.
 *
 * <p>The beans that serve an event receive a context too, as the interfaces they implement declare
 * it: a {@link ClewEventAccess}, a {@link ClewEventPredicate} and a {@link ClewEventSource} take a
 * {@link ClewEventContext}, and a source's {@code read} the {@link ClewEventReadContext} that
 * extends it.
 *
 * <p>This type, and {@link ClewInteractiveContext} beneath it, are shared bases: they hold what the
 * context types have in common. A handler never declares a base type; doing so fails startup, and
 * the message names the type its kind takes. A base is for helper methods that accept the context
 * of any such handler.
 *
 * <p>Clew implements this interface; do not implement it yourself, since later versions add methods
 * to it.
 */
public interface ClewRequestContext {

  /**
   * Returns who is calling. An unauthenticated request gives {@link ClewIdentity#ANONYMOUS}. The
   * identity never holds the caller's credentials. It can be read on any thread.
   *
   * @return the caller's identity; never null
   */
  ClewIdentity identity();
}
