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

package org.jwcarman.clew.autoconfigure.http;

import java.time.Duration;
import java.util.List;
import org.jwcarman.clew.autoconfigure.BannerTransport;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.jwcarman.clew.http.ClewIdentityResolver;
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
 * bound from {@code clew.http.*}, and a user {@link ClewIdentityResolver} bean replaces the
 * default, which reads the servlet request's user principal; both are supported overrides listed on
 * {@link ClewEngineAutoConfiguration}. The controller itself is not an extension point: a second
 * one fails startup with an ambiguous mapping, and a {@code @Primary} one is unsupported.
 *
 * <p>{@code clew-http} and Spring MVC are optional dependencies of the auto-configuration: without
 * either one this class backs off and the engine still starts. Only this class refers to {@code
 * clew-http} types.
 */
@AutoConfiguration(after = ClewEngineAutoConfiguration.class)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({DispatcherServlet.class, ClewHttpController.class})
public class ClewHttpAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  ClewHttpSettings clewHttpSettings(ClewProperties properties) {
    return toSettings(properties.http());
  }

  /** What the startup banner says about this transport. */
  @Bean
  BannerTransport clewHttpBannerTransport(ClewProperties properties) {
    return new BannerTransport("Streamable HTTP at " + properties.http().path());
  }

  /** Reads the caller from the servlet request's user principal, unless the user has a resolver. */
  @Bean
  @ConditionalOnMissingBean
  ClewIdentityResolver clewIdentityResolver() {
    return ClewIdentityResolver.fromUserPrincipal();
  }

  @Bean
  ClewHttpController clewHttpController(
      ClewEngine engine,
      JsonRpcCodec codec,
      ClewHttpSettings settings,
      ClewIdentityResolver identities) {
    return new ClewHttpController(engine, codec, settings, identities);
  }

  /**
   * Maps the {@code clew.http.*} properties onto the transport's settings; an unset value means the
   * transport's default. {@link ClewHttpSettings} owns the rule for an allowed origin, so a
   * rejection is rethrown with the property name in front.
   *
   * @throws IllegalArgumentException if an allowed origin is not one a browser sends, the body
   *     limit exceeds {@link ClewHttpSettings#MAX_REQUEST_BYTES_LIMIT} or the request timeout
   *     exceeds {@link ClewHttpSettings#MAX_REQUEST_TIMEOUT}
   */
  static ClewHttpSettings toSettings(ClewProperties.Http http) {
    long bytes =
        http.maxRequestBytes() == null
            ? ClewHttpSettings.DEFAULT_MAX_REQUEST_BYTES
            : http.maxRequestBytes().toBytes();
    if (bytes > ClewHttpSettings.MAX_REQUEST_BYTES_LIMIT) {
      throw new IllegalArgumentException(
          "clew.http.max-request-bytes must not exceed %d bytes, but is %d"
              .formatted(ClewHttpSettings.MAX_REQUEST_BYTES_LIMIT, bytes));
    }
    Duration timeout =
        http.requestTimeout() == null
            ? ClewHttpSettings.DEFAULT_REQUEST_TIMEOUT
            : http.requestTimeout();
    if (timeout.compareTo(ClewHttpSettings.MAX_REQUEST_TIMEOUT) > 0) {
      throw new IllegalArgumentException(
          "clew.http.request-timeout must not exceed %s, but is %s"
              .formatted(ClewHttpSettings.MAX_REQUEST_TIMEOUT, timeout));
    }
    requireAllowedOrigins(http.allowedOrigins());
    return new ClewHttpSettings(http.allowedOrigins(), (int) bytes, timeout);
  }

  /**
   * Builds settings from the origins alone, with valid limits, so that a rejection can only be
   * about an origin and is named after its property.
   */
  private static void requireAllowedOrigins(List<String> allowedOrigins) {
    try {
      // a throwaway instance: the constructor is the one rule for origins
      new ClewHttpSettings(
          allowedOrigins,
          ClewHttpSettings.DEFAULT_MAX_REQUEST_BYTES,
          ClewHttpSettings.DEFAULT_REQUEST_TIMEOUT);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("clew.http.allowed-origins: " + e.getMessage(), e);
    }
  }
}
