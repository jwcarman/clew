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
package org.jwcarman.clew.engine.apps;

/** Which clients {@code tools/list} shows the tools that only a view calls. */
public enum AppListing {

  /** A tool the model never sees is listed only to a client that renders views. */
  FILTERED,

  /** Every client sees every tool the caller may use, as a host that lists them all expects. */
  ALL
}
