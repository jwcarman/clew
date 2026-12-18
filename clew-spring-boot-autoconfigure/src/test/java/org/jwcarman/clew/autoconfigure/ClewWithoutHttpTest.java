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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.ClewEngine;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Runs in the {@code without-http} surefire execution, whose test classpath has neither {@code
 * clew-http} nor Spring MVC, so it refers to no class from either (not even {@code
 * ClewHttpAutoConfiguration}, which Spring would warn about when it introspects it reflectively).
 * The default execution skips it.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewWithoutHttpTest {

  @Test
  void http_classes_are_absent() {
    assertThatThrownBy(() -> Class.forName("org.jwcarman.clew.http.ClewHttpController"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void spring_mvc_is_absent() {
    assertThatThrownBy(() -> Class.forName("org.springframework.web.servlet.DispatcherServlet"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void servlet_classes_are_absent() {
    assertThatThrownBy(() -> Class.forName("jakarta.servlet.Servlet"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void tomcat_classes_are_absent() {
    assertThatThrownBy(() -> Class.forName("org.apache.catalina.startup.Tomcat"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void the_engine_context_starts() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(ClewEngine.class);
        });
  }
}
