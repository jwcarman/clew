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

package org.jwcarman.clew.engine.skill;

import java.util.Map;

/** The {@code io.modelcontextprotocol/skills} extension, as a server declares it. */
public final class SkillsExtension {

  /** The extension's ID, its key under a server's {@code extensions}. */
  public static final String ID = "io.modelcontextprotocol/skills";

  private SkillsExtension() {}

  /**
   * Returns the extension's settings as {@code server/discover} declares them: clew serves {@code
   * resources/directory/read}.
   */
  public static Map<String, Object> settings() {
    return Map.of("directoryRead", true);
  }
}
