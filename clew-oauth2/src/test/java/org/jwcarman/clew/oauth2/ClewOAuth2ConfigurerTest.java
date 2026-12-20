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
package org.jwcarman.clew.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.security.config.Customizer.withDefaults;

import jakarta.servlet.ServletContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewHttpSettings;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The configurer applied to an application's own chain, over real HTTP. The application lets
 * through only tokens with the {@code mcp:tools} scope, so that a token without it is denied after
 * authentication. CSRF protection stays on, as Spring Security has it by default, except on the MCP
 * path, as the configurer's documentation advises.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewOAuth2ConfigurerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String WWW_AUTHENTICATE = "WWW-Authenticate";
  private static final String TOOLS_SCOPE = "mcp:tools";
  private static final String SCOPES = "mcp:tools mcp:read";

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @SpringBootConfiguration
  @EnableWebSecurity
  @ImportAutoConfiguration({
    TomcatServletWebServerAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class
  })
  static class App {

    @Bean
    ClewOAuth2Settings settings() {
      return new ClewOAuth2Settings(
          Tokens.RESOURCE,
          List.of(Tokens.ISSUER),
          List.of("mcp:tools", "mcp:read"),
          List.of("email", "roles", "exp"),
          "/mcp");
    }

    @Bean
    JwtDecoder jwtDecoder() {
      return Tokens.decoder();
    }

    @Bean
    ClewOAuth2Configurer clewOAuth2Configurer(ClewOAuth2Settings settings, JwtDecoder decoder) {
      return new ClewOAuth2Configurer(settings, decoder);
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
          .authorizeHttpRequests(authorize ->
              authorize
                  .requestMatchers("/.well-known/**")
                  .permitAll()
                  .anyRequest()
                  .hasAuthority("SCOPE_" + TOOLS_SCOPE))
          .build();
    }

    @Bean
    ClewEngine engine() {
      MethodRegistry methods = new MethodRegistry();
      methods.register(
          "test/identity",
          (params, ctx, sink) -> {
            ClewIdentity identity = ctx.identity();
            return JSON.createObjectNode()
                .put("issuer", identity.issuer())
                .put("subject", identity.subject())
                .set("claims", JSON.valueToTree(identity.claims()));
          });
      return new ClewEngine(methods, null, ClewObservations.NOOP);
    }

    @Bean
    ClewHttpController controller(ClewEngine engine, ClewOAuth2Settings settings) {
      return new ClewHttpController(
          engine,
          new JsonRpcCodec(JSON),
          new ClewHttpSettings(List.of(), 1 << 20, Duration.ofSeconds(10)),
          new JwtIdentityResolver(settings.identityClaims()));
    }
  }

  @LocalServerPort private int port;

  @Autowired private FilterChainProxy filterChainProxy;

  @Autowired private ClewOAuth2Configurer configurer;

  @Autowired private ServletContext servletContext;

  private final HttpClient client = HttpClient.newHttpClient();

  private String base() {
    return "http://127.0.0.1:" + port;
  }

  private HttpResponse<String> get(String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create(base() + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpRequest.Builder mcp(String query) {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"test/identity\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}"
            .formatted(ProtocolVersion.CURRENT);
    return HttpRequest.newBuilder(URI.create(base() + "/mcp" + query))
        .timeout(Duration.ofSeconds(10))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", "test/identity")
        .POST(HttpRequest.BodyPublishers.ofString(body));
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> call(String token) throws Exception {
    return send(mcp("").header("Authorization", "Bearer " + token));
  }

  private static String challenge(HttpResponse<String> response) {
    return response.headers().firstValue(WWW_AUTHENTICATE).orElse("");
  }

  /** RFC 9728 §3.1: the well-known segment between the resource's host and its path. */
  private static String metadataUrl() {
    return "https://mcp.example.com/.well-known/oauth-protected-resource/mcp";
  }

  @Nested
  class Metadata {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "/.well-known/oauth-protected-resource",
          "/.well-known/oauth-protected-resource/mcp"
        })
    void metadata_lists_the_authorization_servers(String path) throws Exception {
      HttpResponse<String> response = get(path);

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
      JsonNode metadata = JSON.readTree(response.body());
      assertThat(metadata.get("resource").asString()).isEqualTo(Tokens.RESOURCE);
      assertThat(metadata.get("authorization_servers").valueStream().map(JsonNode::asString))
          .containsExactly(Tokens.ISSUER);
      assertThat(metadata.get("scopes_supported").valueStream().map(JsonNode::asString))
          .containsExactly("mcp:tools", "mcp:read");
      assertThat(metadata.get("bearer_methods_supported").valueStream().map(JsonNode::asString))
          .containsExactly("header");
      assertThat(metadata.get("tls_client_certificate_bound_access_tokens").asBoolean()).isFalse();
    }
  }

  @Nested
  class Challenges {

    @Test
    void the_401_challenge_names_metadata_and_scope() throws Exception {
      HttpResponse<String> response = send(mcp(""));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response))
          .isEqualTo(
              "Bearer resource_metadata=\"%s\", scope=\"%s\"".formatted(metadataUrl(), SCOPES));
    }

    @Test
    void an_expired_token_is_401() throws Exception {
      Instant past = Instant.now().minus(Duration.ofHours(1));
      HttpResponse<String> response =
          call(
              Tokens.sign(
                  Tokens.withScope(TOOLS_SCOPE)
                      .issuedAt(past.minus(Duration.ofMinutes(5)))
                      .expiresAt(past)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response))
          .contains("error=\"invalid_token\"")
          .contains("resource_metadata=\"" + metadataUrl() + "\"")
          .contains("scope=\"" + SCOPES + "\"");
    }

    @Test
    void a_token_not_yet_valid_is_401() throws Exception {
      HttpResponse<String> response =
          call(
              Tokens.sign(
                  Tokens.withScope(TOOLS_SCOPE)
                      .notBefore(Instant.now().plus(Duration.ofHours(1)))));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {JwtClaimNames.EXP, JwtClaimNames.ISS, JwtClaimNames.SUB})
    void a_token_without_a_required_claim_is_401(String claim) throws Exception {
      HttpResponse<String> response =
          call(Tokens.sign(Tokens.without(claim).claim("scope", TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void an_unsigned_token_is_401() throws Exception {
      HttpResponse<String> response = call(Tokens.unsigned(Tokens.withScope(TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void an_hs256_token_keyed_with_the_public_key_is_401() throws Exception {
      HttpResponse<String> response =
          call(Tokens.hs256WithThePublicKey(Tokens.withScope(TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void a_bad_signature_is_401() throws Exception {
      HttpResponse<String> response =
          call(Tokens.signWithAnotherKey(Tokens.withScope(TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void a_token_for_another_audience_is_rejected() throws Exception {
      HttpResponse<String> response =
          call(
              Tokens.sign(
                  Tokens.withAudience(List.of("https://other.example.com/mcp"))
                      .claim("scope", TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void the_403_challenge_is_insufficient_scope() throws Exception {
      HttpResponse<String> response = call(Tokens.sign(Tokens.withScope("mcp:read")));

      assertThat(response.statusCode()).isEqualTo(403);
      assertThat(challenge(response))
          .startsWith("Bearer ")
          .contains("error=\"insufficient_scope\"")
          .contains("resource_metadata=\"" + metadataUrl() + "\"")
          .contains("scope=\"" + SCOPES + "\"");
    }
  }

  @Nested
  class Audience_matching_is_exact_and_list_aware {

    @Test
    void a_list_containing_the_resource_is_accepted() throws Exception {
      HttpResponse<String> response =
          call(
              Tokens.sign(
                  Tokens.withAudience(List.of("https://other.example.com", Tokens.RESOURCE))
                      .claim("scope", TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {Tokens.RESOURCE + "/", "https://mcp.example.com/MCP"})
    void a_near_miss_is_rejected(String audience) throws Exception {
      HttpResponse<String> response =
          call(Tokens.sign(Tokens.withAudience(List.of(audience)).claim("scope", TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }

    @Test
    void a_missing_audience_is_rejected() throws Exception {
      HttpResponse<String> response =
          call(Tokens.sign(Tokens.without(JwtClaimNames.AUD).claim("scope", TOOLS_SCOPE)));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).contains("error=\"invalid_token\"");
    }
  }

  @Nested
  class A_query_string_token_is_never_accepted {

    @Test
    void a_token_only_in_the_query_is_401() throws Exception {
      String token = Tokens.sign(Tokens.withScope(TOOLS_SCOPE));

      HttpResponse<String> response = send(mcp("?access_token=" + token));

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(challenge(response)).doesNotContain("error=");
    }

    @Test
    void a_token_in_the_header_and_the_query_is_400() throws Exception {
      String token = Tokens.sign(Tokens.withScope(TOOLS_SCOPE));

      HttpResponse<String> response =
          send(mcp("?access_token=" + token).header("Authorization", "Bearer " + token));

      assertThat(response.statusCode()).isEqualTo(400);
      assertThat(challenge(response)).contains("error=\"invalid_request\"");
    }

    @Test
    void an_encoded_parameter_name_counts_too() throws Exception {
      String token = Tokens.sign(Tokens.withScope(TOOLS_SCOPE));

      HttpResponse<String> response =
          send(mcp("?x=1&access%5Ftoken=" + token).header("Authorization", "Bearer " + token));

      assertThat(response.statusCode()).isEqualTo(400);
    }

    @Test
    void another_query_parameter_is_fine() throws Exception {
      String token = Tokens.sign(Tokens.withScope(TOOLS_SCOPE));

      HttpResponse<String> response =
          send(mcp("?access_tokens=1&flag").header("Authorization", "Bearer " + token));

      assertThat(response.statusCode()).isEqualTo(200);
    }
  }

  @Nested
  class Verification {

    @Test
    void the_applications_chain_protects_the_mcp_path() {
      assertThatCode(() -> configurer.verify(filterChainProxy.getFilterChains(), servletContext))
          .doesNotThrowAnyException();
    }
  }

  @Nested
  class Identity {

    @Test
    void a_valid_token_reaches_the_handler_as_its_identity() throws Exception {
      Instant expires = Instant.now().plus(Duration.ofMinutes(5));
      JwtClaimsSet.Builder claims =
          Tokens.withScope(TOOLS_SCOPE)
              .expiresAt(expires)
              .claim("email", "alice@example.com")
              .claim("roles", List.of("admin", "user"))
              .claim("department", "not configured");

      HttpResponse<String> response = call(Tokens.sign(claims));

      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode result = JSON.readTree(response.body()).get("result");
      assertThat(result.get("issuer").asString()).isEqualTo(Tokens.ISSUER);
      assertThat(result.get("subject").asString()).isEqualTo(Tokens.SUBJECT);
      JsonNode identityClaims = result.get("claims");
      assertThat(identityClaims.propertyNames()).containsExactlyInAnyOrder("email", "roles", "exp");
      assertThat(identityClaims.get("email").asString()).isEqualTo("alice@example.com");
      assertThat(identityClaims.get("roles").valueStream().map(JsonNode::asString))
          .containsExactly("admin", "user");
      assertThat(identityClaims.get("exp").asLong()).isEqualTo(expires.getEpochSecond());
    }
  }
}
