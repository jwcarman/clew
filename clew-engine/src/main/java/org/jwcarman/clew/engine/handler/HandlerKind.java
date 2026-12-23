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
package org.jwcarman.clew.engine.handler;

import java.util.List;
import org.jwcarman.clew.api.ClewInteractiveContext;
import org.jwcarman.clew.api.ClewRequestContext;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.tool.ClewToolContext;

/**
 * The kinds of handler, each with the one context type its methods may declare: a tool (a task tool
 * included) takes a {@link ClewToolContext}, a prompt a {@link ClewPromptContext}, a resource or
 * resource template a {@link ClewResourceContext}, a completion a {@link ClewCompletionContext} and
 * an event's {@link ClewEventAccess} method a {@link ClewEventContext}.
 */
public enum HandlerKind {
  TOOL("a tool", ClewToolContext.class),
  PROMPT("a prompt", ClewPromptContext.class),
  RESOURCE("a resource", ClewResourceContext.class),
  COMPLETION("a completion", ClewCompletionContext.class),
  EVENT("an event", ClewEventContext.class);

  /**
   * Every context type in clew's API, the most specific first, so the first a type is assignable to
   * is the one it is closest to.
   */
  static final List<Class<? extends ClewRequestContext>> CONTEXT_TYPES =
      List.of(
          ClewToolContext.class,
          ClewPromptContext.class,
          ClewResourceContext.class,
          ClewCompletionContext.class,
          ClewEventContext.class,
          ClewInteractiveContext.class,
          ClewRequestContext.class);

  private final String noun;
  private final Class<? extends ClewRequestContext> contextType;

  HandlerKind(String noun, Class<? extends ClewRequestContext> contextType) {
    this.noun = noun;
    this.contextType = contextType;
  }

  /** Names the kind with its article, for a startup error: {@code "a tool"}. */
  public String noun() {
    return noun;
  }

  /** The context type a handler of this kind declares. */
  public Class<? extends ClewRequestContext> contextType() {
    return contextType;
  }
}
