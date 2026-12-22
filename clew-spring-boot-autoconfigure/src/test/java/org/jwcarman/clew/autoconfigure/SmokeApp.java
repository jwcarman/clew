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

import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;

/** A minimal application: the starter, one tool bean, and a probe of the startup order. */
@SpringBootConfiguration
@EnableAutoConfiguration
class SmokeApp {

  /** A tool bean as a user would write one. */
  public static class Greeter {
    @ClewTool(description = "Says hello")
    public String greet(@Schema(description = "Who to greet") String name) {
      return "Hello, " + name;
    }
  }

  /** Records whether the tool handlers were registered once the web server was serving. */
  static final class ServingProbe implements ApplicationListener<WebServerInitializedEvent> {
    private final MethodRegistry methods;
    private volatile boolean toolsRegisteredWhenServing;

    ServingProbe(MethodRegistry methods) {
      this.methods = methods;
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
      toolsRegisteredWhenServing =
          methods.find("tools/list").isPresent()
              && methods.find("tools/call").isPresent()
              && methods.find("server/discover").isPresent();
    }

    boolean toolsRegisteredWhenServing() {
      return toolsRegisteredWhenServing;
    }
  }

  @Bean
  Greeter greeter() {
    return new Greeter();
  }

  @Bean
  ServingProbe servingProbe(MethodRegistry methods) {
    return new ServingProbe(methods);
  }
}
