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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.ServletContext;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.DispatcherServlet;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String REPLAY_KEY = Base64.getEncoder().encodeToString(new byte[32]);

  /** A user resolver's identity, distinct from anything the default resolver could give. */
  private static final ClewIdentity USER_IDENTITY =
      new ClewIdentity("https://kc/realms/a", "u1", Map.of("email", "u1@example.com"));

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
                      new ClewEngine(new MethodRegistry(), null, ClewObservations.NOOP),
                      new JsonRpcCodec(JsonMapper.builder().build()),
                      ClewHttpSettings.defaults(),
                      ClewIdentityResolver.fromUserPrincipal()))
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
      ClewIdentityResolver own = request -> USER_IDENTITY;
      web.withBean(ClewIdentityResolver.class, () -> own)
          .run(context -> {
            assertThat(context).hasSingleBean(ClewIdentityResolver.class);
            assertThat(context.getBean(ClewIdentityResolver.class)).isSameAs(own);
          });
    }

    @Test
    void the_controller_resolves_through_the_user_resolver() {
      web.withConfiguration(
              AutoConfigurations.of(
                  DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class))
          // a configured key, so a context with a tool starts without the ephemeral-key WARN
          .withPropertyValues("clew.replay.active-key=" + REPLAY_KEY)
          .withBean(WhoIs.class, WhoIs::new)
          .withBean(ClewIdentityResolver.class, () -> request -> USER_IDENTITY)
          .run(context ->
              assertThat(whoIs(MockMvcBuilders.webAppContextSetup(context).build()))
                  .isEqualTo(USER_IDENTITY + " " + USER_IDENTITY.claims()));
    }

    private static String whoIs(MockMvc mvc) throws Exception {
      String body =
          ("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{"
                  + "\"name\":\"who_is\",\"_meta\":{"
                  + "\"io.modelcontextprotocol/protocolVersion\":\"%s\","
                  + "\"io.modelcontextprotocol/clientCapabilities\":{}}}}")
              .formatted(ProtocolVersion.CURRENT);
      MvcResult result =
          mvc.perform(
                  post("/mcp")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                      .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
                      .header("Mcp-Method", "tools/call")
                      .header("Mcp-Name", "who_is")
                      .content(body))
              .andReturn();
      while (result.getRequest().isAsyncStarted()) {
        result.getAsyncResult(TimeUnit.SECONDS.toMillis(5));
        result = mvc.perform(asyncDispatch(result)).andReturn();
      }
      return JSON.readTree(result.getResponse().getContentAsString())
          .path("result")
          .path("content")
          .path(0)
          .path("text")
          .asString();
    }
  }

  /** A tool that reports the identity its context carries, claims included. */
  public static class WhoIs {
    @ClewTool(description = "Reports the caller")
    public String whoIs(ClewContext ctx) {
      return ctx.identity() + " " + ctx.identity().claims();
    }
  }
}
