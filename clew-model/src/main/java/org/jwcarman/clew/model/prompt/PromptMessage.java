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
package org.jwcarman.clew.model.prompt;

import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.content.ContentBlock;

/**
 * Spec type {@code PromptMessage}: a message returned as part of a prompt.
 *
 * <p>Build one with {@link #of(Role, ContentBlock)}; both fields are required.
 */
public record PromptMessage(Role role, ContentBlock content) {

  /** Returns a message from {@code role} with the given content. */
  public static PromptMessage of(Role role, ContentBlock content) {
    return new PromptMessage(role, content);
  }
}
