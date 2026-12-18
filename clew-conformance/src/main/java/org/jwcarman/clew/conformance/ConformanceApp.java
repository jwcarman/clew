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

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * The server the official MCP conformance suite runs against: the clew starter plus the tools,
 * prompts, resources, completer and task tools the suite's scenarios call. It listens on port 8081
 * (see {@code application.properties}).
 */
@SpringBootApplication
public class ConformanceApp {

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

  @Bean
  ConformanceElicitation conformanceElicitation() {
    return new ConformanceElicitation();
  }

  @Bean
  ConformanceTasks conformanceTasks() {
    return new ConformanceTasks();
  }

  @Bean
  JsonSchemaTool jsonSchemaTool() {
    return new JsonSchemaTool();
  }
}
