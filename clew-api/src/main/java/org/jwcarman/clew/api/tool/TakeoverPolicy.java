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
 * What happens to a {@link ClewTask} whose node is lost while it runs.
 *
 * <p>Task stores persist each policy by its {@link #name()}, so the names are frozen: a constant is
 * never renamed or removed, or tasks already stored could not be read back.
 */
public enum TakeoverPolicy {

  /** Replay the task from its journal on another node, so it continues where it stopped. */
  RESUME,

  /** Mark the task failed rather than replay it, for a tool whose work must not be replayed. */
  FAIL
}
