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

package org.jwcarman.clew.examples.everything.http;

import java.net.URI;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Runs {@link EverythingHttpScenarios} against the app on the JVM, on a random port. Output
 * validation is on, so a structured result that strays from its output schema fails here.
 *
 * <p>The app is started by hand, not with {@code @SpringBootTest}: the nested groups are declared
 * in the contract, which has no Spring configuration, so Spring's test support would build an empty
 * context for each of them.
 */
class EverythingHttpTest extends EverythingHttpScenarios {

  private static ConfigurableApplicationContext app;

  @BeforeAll
  static void start() {
    app =
        SpringApplication.run(
            EverythingHttpApp.class,
            "--server.port=0",
            "--spring.main.banner-mode=off",
            "--logging.level.root=WARN",
            "--clew.tools.validate-output=true",
            "--" + TestKeys.ENCRYPTION_KEY_PROPERTY + "=" + TestKeys.ENCRYPTION_KEY);
  }

  @AfterAll
  static void stop() {
    app.close();
  }

  @Override
  protected URI mcpUri() {
    int port = app.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    return URI.create("http://localhost:" + port + "/mcp");
  }
}
