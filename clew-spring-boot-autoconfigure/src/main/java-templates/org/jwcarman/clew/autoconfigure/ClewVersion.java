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

package org.jwcarman.clew.autoconfigure;

/**
 * clew's version, written into this source when it is built, the way Spring Boot records its own:
 * a constant needs no manifest, so it holds in a native image too.
 */
final class ClewVersion {

  /** The version of this build, such as {@code 0.1.1}. */
  static final String VERSION = "${project.version}";

  private ClewVersion() {}
}
