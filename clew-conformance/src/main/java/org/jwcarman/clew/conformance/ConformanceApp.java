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

package org.jwcarman.clew.conformance;

import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/**
 * The server the official MCP conformance suite runs against: the clew starter plus the tools,
 * prompts, resources and completer the suite's scenarios call. It listens on port 8081 (see {@code
 * application.properties}).
 */
@SpringBootApplication
public class ConformanceApp {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Starts the server. */
  public static void main(String[] args) {
    SpringApplication.run(ConformanceApp.class, args);
  }

  @Bean
  ConformanceTools conformanceTools() {
    return new ConformanceTools();
  }

  @Bean
  ConformancePrompts conformancePrompts() {
    return new ConformancePrompts();
  }

  @Bean
  ConformanceResources conformanceResources() {
    return new ConformanceResources();
  }

  @Bean
  ConformanceCompletions conformanceCompletions() {
    return new ConformanceCompletions();
  }

  /**
   * The tool registry, seeded with the one tool whose input schema is written by hand. Clew has no
   * annotation for a user-supplied input schema yet (planned for milestone 2), so this replaces
   * clew's registry bean, which backs off ({@code @ConditionalOnMissingBean}); the scanner then
   * adds the {@code @ClewTool} methods to it as usual.
   */
  @Bean
  ToolRegistry clewToolRegistry() {
    ToolRegistry registry = new ToolRegistry();
    registry.register(JsonSchemaTool.registeredTool(JSON));
    return registry;
  }
}
