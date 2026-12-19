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
package org.jwcarman.clew.autoconfigure.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewCompletion;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewActuatorAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.autoconfigure.oauth2.ClewOAuth2AutoConfiguration;
import org.jwcarman.clew.autoconfigure.stdio.ClewStdioAutoConfiguration;
import org.jwcarman.clew.autoconfigure.stdio.StdioTestStreams;
import org.jwcarman.clew.model.ProtocolVersion;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewInfoContributorTest {

  /** One of each primitive, two tools of which one is a task tool, and two completers. */
  public static class Catalog {
    @ClewTool(name = "secret_inventory")
    public String inventory() {
      return "";
    }

    @ClewTool(name = "nightly_export")
    @ClewTask
    public String export() {
      return "";
    }

    @ClewPrompt(name = "private_greeting")
    public String greeting(String name) {
      return "Hello " + name;
    }

    @ClewResource(uri = "config://hidden-app", name = "hidden_config")
    public String config() {
      return "";
    }

    @ClewResourceTemplate(uriTemplate = "vault://{+path}", name = "vault_file")
    public String file(String path) {
      return path;
    }

    @ClewCompletion(prompt = "private_greeting", argument = "name")
    public List<String> names(String name) {
      return List.of();
    }

    @ClewCompletion(resourceTemplate = "vault://{+path}", argument = "path")
    public List<String> paths(String path) {
      return List.of();
    }
  }

  /** The application's decoder, which trusts a key no token here is signed with. */
  @Configuration(proxyBeanMethods = false)
  static class Decoder {
    @Bean
    JwtDecoder jwtDecoder() throws NoSuchAlgorithmException {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return NimbusJwtDecoder.withPublicKey((RSAPublicKey) generator.generateKeyPair().getPublic())
          .build();
    }
  }

  private final ApplicationContextRunner engine =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewActuatorAutoConfiguration.class));

  @Nested
  class The_details {

    @Test
    void info_has_counts_not_names() {
      engine
          .withBean(Catalog.class)
          .withPropertyValues("clew.server.name=inventory-server", "clew.server.version=1.2.3")
          .run(context -> {
            Map<String, Object> clew = clew(context);

            assertThat(clew)
                .containsEntry("protocolVersion", ProtocolVersion.CURRENT)
                .containsEntry("server", Map.of("name", "inventory-server", "version", "1.2.3"))
                .containsEntry("tools", 2)
                .containsEntry("prompts", 1)
                .containsEntry("resources", 1)
                .containsEntry("resourceTemplates", 1)
                .containsEntry("completions", 2)
                .containsEntry("taskTools", 1)
                .containsEntry("tasks", Map.of("store", "memory"));
            assertThat(clew.toString())
                .doesNotContain(
                    "secret_inventory", "nightly_export", "private_greeting", "hidden", "vault");
          });
    }

    @Test
    void an_empty_server_has_zero_counts() {
      engine.run(context ->
          assertThat(clew(context))
              .containsEntry("tools", 0)
              .containsEntry("prompts", 0)
              .containsEntry("resources", 0)
              .containsEntry("resourceTemplates", 0)
              .containsEntry("completions", 0)
              .containsEntry("taskTools", 0)
              .containsEntry("server", Map.of("name", "clew-server", "version", "0.0.0")));
    }
  }

  @Nested
  class The_transport {

    @Test
    void transport_and_auth_are_reported() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewOAuth2AutoConfiguration.class,
                  ServletWebSecurityAutoConfiguration.class,
                  DispatcherServletAutoConfiguration.class,
                  WebMvcAutoConfiguration.class,
                  ClewActuatorAutoConfiguration.class))
          .withUserConfiguration(Decoder.class)
          .withPropertyValues(
              "clew.oauth2.resource=https://mcp.example.com/mcp",
              "clew.oauth2.authorization-servers=https://issuer.example.com",
              "clew.oauth2.scopes=mcp:tools")
          .run(context ->
              assertThat(clew(context))
                  .containsEntry("transport", "Streamable HTTP at /mcp")
                  .containsEntry("auth", "oauth2"));
    }

    @Test
    void http_without_oauth2_is_auth_none() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewActuatorAutoConfiguration.class))
          .withPropertyValues("clew.http.path=/api/mcp")
          .run(context ->
              assertThat(clew(context))
                  .containsEntry("transport", "Streamable HTTP at /api/mcp")
                  .containsEntry("auth", "none"));
    }

    @Test
    void stdio_transport_is_reported() {
      StdioTestStreams.inMemory(
              engine.withConfiguration(AutoConfigurations.of(ClewStdioAutoConfiguration.class)),
              new ByteArrayOutputStream())
          .run(context ->
              assertThat(clew(context))
                  .containsEntry("transport", "stdio")
                  .containsEntry("auth", "none"));
    }

    @Test
    void no_transport_is_engine_only() {
      engine.run(context ->
          assertThat(clew(context))
              .containsEntry("transport", "engine only")
              .containsEntry("auth", "none"));
    }
  }

  /** The {@code clew} details the context's contributor gives. */
  private static Map<String, Object> clew(ApplicationContext context) {
    Info.Builder builder = new Info.Builder();
    context.getBean(ClewInfoContributor.class).contribute(builder);
    Object details = builder.build().getDetails().get(ClewInfoContributor.KEY);
    assertThat(details).isInstanceOf(Map.class);
    Map<String, Object> clew = new LinkedHashMap<>();
    ((Map<?, ?>) details).forEach((key, value) -> clew.put((String) key, value));
    return clew;
  }
}
