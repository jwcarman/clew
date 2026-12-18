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
package org.jwcarman.clew.engine.resource;

import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.engine.handler.HandlerInvoker;

/**
 * What a requested URI resolved to: the handler that reads it, the MIME type its contents carry,
 * the decoded template variables (empty for a static resource) and the label that names the handler
 * in logs.
 *
 * @param invoker invokes the resource or template method
 * @param mimeType the MIME type from the annotation, or null for none
 * @param variables each template variable's decoded value, empty for a static resource
 * @param label names the handler in logs, such as {@code resource 'docs://readme'}; it holds no
 *     client input
 */
public record ResourceMatch(
    HandlerInvoker invoker, String mimeType, Map<String, String> variables, String label) {

  /** Requires the invoker, the variables and the label; copies the variables. */
  public ResourceMatch {
    Objects.requireNonNull(invoker, "invoker");
    Objects.requireNonNull(label, "label");
    variables = Map.copyOf(variables);
  }
}
