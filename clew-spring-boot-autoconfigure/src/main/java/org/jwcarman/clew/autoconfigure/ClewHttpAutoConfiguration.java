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

import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.DispatcherServlet;

/**
 * Auto-configures the HTTP transport, only for a servlet web application with Spring MVC. The
 * controller maps itself at {@code clew.http.path} (default {@code /mcp}), so Spring MVC picks it
 * up like any other controller bean. A user {@link ClewHttpSettings} bean replaces the settings
 * bound from {@code clew.http.*}; the controller itself is not an extension point.
 */
@AutoConfiguration(after = ClewEngineAutoConfiguration.class)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass(DispatcherServlet.class)
public class ClewHttpAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  ClewHttpSettings clewHttpSettings(ClewProperties properties) {
    return properties.http().toSettings();
  }

  @Bean
  ClewHttpController clewHttpController(
      ClewEngine engine, JsonRpcCodec codec, ClewHttpSettings settings) {
    return new ClewHttpController(engine, codec, settings);
  }
}
