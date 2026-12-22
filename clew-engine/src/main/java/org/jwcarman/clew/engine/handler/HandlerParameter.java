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

import org.jwcarman.specular.TypeRef;

/**
 * One parameter of a handler: its name in the arguments object, its fully resolved type, whether it
 * must be supplied, its description (or null) and the {@code Mcp-Param-*} header suffix it is
 * mirrored into (or null). A context parameter is not an argument; see {@link #isContext()}.
 */
public record HandlerParameter(
    String name, TypeRef<?> type, boolean required, String description, String header) {

  /**
   * Returns whether this parameter receives the request's context (one of clew's context types,
   * such as {@code ClewToolContext}) rather than an argument: such a parameter is never required,
   * never in a schema and never a prompt argument. {@link HandlerMethod} admits only the context
   * type of the handler's kind.
   */
  public boolean isContext() {
    return HandlerKind.CONTEXT_TYPES.contains(type.erasure());
  }
}
