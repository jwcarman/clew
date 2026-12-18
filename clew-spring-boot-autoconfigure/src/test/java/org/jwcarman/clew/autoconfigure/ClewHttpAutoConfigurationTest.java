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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import jakarta.servlet.ServletContext;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.DispatcherServlet;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpAutoConfigurationTest {

  private static final AutoConfigurations CLEW =
      AutoConfigurations.of(ClewEngineAutoConfiguration.class, ClewHttpAutoConfiguration.class);

  private final WebApplicationContextRunner web =
      ClewTestRunners.webApplicationContext().withConfiguration(CLEW);

  @Nested
  class Conditions {

    @Test
    void http_auto_config_only_with_web_mvc() {
      ClewTestRunners.applicationContext()
          .withConfiguration(CLEW)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewHttpController.class);
            assertThat(context).doesNotHaveBean(ClewHttpSettings.class);
          });
    }

    @Test
    void a_servlet_web_application_gets_the_controller() {
      web.run(context -> {
        assertThat(context.getServletContext()).isInstanceOf(ServletContext.class);
        assertThat(context).hasNotFailed();
        assertThat(context).hasSingleBean(ClewHttpController.class);
      });
    }

    @Test
    void no_controller_without_spring_mvc_on_the_classpath() {
      web.withClassLoader(new FilteredClassLoader(DispatcherServlet.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewHttpController.class);
          });
    }

    @Test
    void a_second_controller_fails_startup_with_an_ambiguous_mapping() {
      web.withConfiguration(
              AutoConfigurations.of(
                  DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class))
          .withBean(
              "userController",
              ClewHttpController.class,
              () ->
                  new ClewHttpController(
                      new ClewEngine(new MethodRegistry()),
                      new JsonRpcCodec(JsonMapper.builder().build()),
                      ClewHttpSettings.defaults()))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .rootCause()
                .hasMessageContaining("Ambiguous mapping");
          });
    }
  }

  @Nested
  class Settings {

    @Test
    void defaults_are_the_transport_defaults() {
      web.run(context ->
          assertThat(context.getBean(ClewHttpSettings.class))
              .isEqualTo(ClewHttpSettings.defaults()));
    }

    @Test
    void properties_map_onto_the_transport_settings() {
      web.withPropertyValues(
              "clew.http.allowed-origins=https://a.example,https://b.example",
              "clew.http.max-request-bytes=2MB",
              "clew.http.request-timeout=30s")
          .run(context ->
              assertThat(context.getBean(ClewHttpSettings.class))
                  .isEqualTo(
                      new ClewHttpSettings(
                          List.of("https://a.example", "https://b.example"),
                          2 * 1024 * 1024,
                          Duration.ofSeconds(30))));
    }

    @Test
    void a_user_settings_bean_replaces_the_properties() {
      ClewHttpSettings own = new ClewHttpSettings(List.of(), 1024, Duration.ofSeconds(1));
      web.withBean(ClewHttpSettings.class, () -> own)
          .run(context -> {
            assertThat(context).hasSingleBean(ClewHttpSettings.class);
            assertThat(context.getBean(ClewHttpSettings.class)).isSameAs(own);
          });
    }

    static Stream<Arguments> rejectedOrigins() {
      return Stream.of(
          arguments("https://app.example/", "scheme://host with an optional :port"),
          arguments("HTTPS://app.example", "lower case"));
    }

    @ParameterizedTest
    @MethodSource("rejectedOrigins")
    void rejected_origin_fails_startup_naming_the_property(String origin, String fragment) {
      web.withPropertyValues("clew.http.allowed-origins=" + origin)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(originFailure(context.getStartupFailure()))
                .startsWith("clew.http.allowed-origins: ")
                .contains(fragment)
                .contains(origin);
          });
    }

    @Test
    void an_unset_request_timeout_means_the_default() {
      ClewProperties.Http http =
          new ClewProperties.Http("/mcp", List.of(), DataSize.ofBytes(1024), null);

      assertThat(ClewHttpAutoConfiguration.toSettings(http).requestTimeout())
          .isEqualTo(ClewHttpSettings.DEFAULT_REQUEST_TIMEOUT);
    }

    @Test
    void an_unset_body_limit_means_the_default() {
      ClewProperties.Http http =
          new ClewProperties.Http("/mcp", List.of(), null, Duration.ofSeconds(1));

      assertThat(ClewHttpAutoConfiguration.toSettings(http).maxRequestBytes())
          .isEqualTo(ClewHttpSettings.DEFAULT_MAX_REQUEST_BYTES);
    }

    @Test
    void a_body_limit_beyond_an_int_fails_startup() {
      web.withPropertyValues("clew.http.max-request-bytes=3GB")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("max-request-bytes");
          });
    }

    @Test
    void a_request_timeout_beyond_the_nanosecond_range_fails_startup() {
      web.withPropertyValues("clew.http.request-timeout=110000d")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.http.request-timeout");
          });
    }

    private static String originFailure(Throwable failure) {
      Throwable current = failure;
      while (!String.valueOf(current.getMessage()).startsWith("clew.http.allowed-origins: ")) {
        current = current.getCause();
        assertThat(current).as("a cause naming the property").isNotNull();
      }
      return current.getMessage();
    }

    private static Throwable rootCause(Throwable failure) {
      Throwable current = failure;
      while (current.getCause() != null) {
        current = current.getCause();
      }
      return current;
    }
  }

  @Nested
  class Identity_resolver {

    @Test
    void the_default_resolver_reads_the_servlet_principal() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      request.setUserPrincipal(() -> "bob");

      web.run(context ->
          assertThat(context.getBean(ClewIdentityResolver.class).resolve(request))
              .isEqualTo(new ClewIdentity(null, "bob", Map.of())));
    }

    @Test
    void a_user_resolver_replaces_the_default() {
      ClewIdentityResolver own = request -> ClewIdentity.ANONYMOUS;
      web.withBean(ClewIdentityResolver.class, () -> own)
          .run(context -> {
            assertThat(context).hasSingleBean(ClewIdentityResolver.class);
            assertThat(context.getBean(ClewIdentityResolver.class)).isSameAs(own);
          });
    }
  }
}
