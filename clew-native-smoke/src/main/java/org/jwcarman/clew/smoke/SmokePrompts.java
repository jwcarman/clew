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

package org.jwcarman.clew.smoke;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptTemplate;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.springframework.stereotype.Component;

/** A prompt rendered from a classpath template under {@code prompts/}. */
@Component
public class SmokePrompts {

  private final ClewPromptTemplate greeting;

  public SmokePrompts(ClewPromptTemplates templates) {
    this.greeting = templates.load("prompts/greeting.txt");
  }

  @ClewPrompt(description = "Greets someone by name")
  public String greeting(@Schema(description = "Who to greet") String name) {
    return greeting.render(Map.of("name", name));
  }
}
