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
package org.jwcarman.clew.api.tool;

/**
 * A tool behaviour hint that may be stated or left unstated. {@link #DEFAULT} states nothing: the
 * hint is not sent and the client assumes the MCP specification's default for it, which is not the
 * same as stating {@link #FALSE}.
 */
public enum Hint {
  /** Not stated: the hint is not sent. */
  DEFAULT,
  /** Stated as {@code true}. */
  TRUE,
  /** Stated as {@code false}. */
  FALSE
}
