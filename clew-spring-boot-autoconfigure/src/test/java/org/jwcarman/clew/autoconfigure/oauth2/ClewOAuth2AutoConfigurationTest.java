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
package org.jwcarman.clew.autoconfigure.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.config.Customizer.withDefaults;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import jakarta.servlet.Filter;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.IdentityAuthentications;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.oauth2.ClewOAuth2Configurer;
import org.jwcarman.clew.oauth2.ClewOAuth2Settings;
import org.jwcarman.clew.oauth2.JwtIdentityResolver;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.filter.UrlHandlerFilter;
import org.springframework.web.servlet.DispatcherServlet;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewOAuth2AutoConfigurationTest {

  private static final String RESOURCE = "https://mcp.example.com/mcp";
  private static final String ISSUER = "https://issuer.example.com/realms/clew";
  private static final String DEFAULT_CHAIN = "clewSecurityFilterChain";
  private static final String SERVLET_PATH = "spring.mvc.servlet.path";

  private final WebApplicationContextRunner web =
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewOAuth2AutoConfiguration.class,
                  ServletWebSecurityAutoConfiguration.class,
                  DispatcherServletAutoConfiguration.class,
                  WebMvcAutoConfiguration.class))
          .withUserConfiguration(Decoder.class);

  private final WebApplicationContextRunner configured =
      web.withPropertyValues(
          "clew.oauth2.resource=" + RESOURCE,
          "clew.oauth2.authorization-servers=" + ISSUER,
          "clew.oauth2.scopes=mcp:tools,mcp:read",
          "clew.oauth2.identity-claims=email");

  /** The application's decoder, which trusts a key no test token is signed with. */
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

  /** An application chain of its own that applies the configurer. */
  @Configuration(proxyBeanMethods = false)
  static class OwnChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }
  }

  /** An application chain that forgets the configurer: /mcp would be open. */
  @Configuration(proxyBeanMethods = false)
  static class UnprotectedChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http) {
      return http.authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll()).build();
    }
  }

  /** The configurer applied, but the chain lets anyone through to /mcp. */
  @Configuration(proxyBeanMethods = false)
  static class PermitAllChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
          .authorizeHttpRequests(authorize -> authorize.requestMatchers("/mcp").permitAll())
          .build();
    }
  }

  /** The configurer applied, with no authorization rules at all. */
  @Configuration(proxyBeanMethods = false)
  static class NoAuthorizationChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
          .build();
    }
  }

  /**
   * The configurer applied, with a chain that permits everything, CSRF off for the MCP path and
   * below it: only the configurer's filter stands between an anonymous {@code /mcp/} and the
   * endpoint.
   */
  @Configuration(proxyBeanMethods = false)
  static class PermitEverythingChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp/**"))
          .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
          .build();
    }
  }

  /**
   * The configurer on a chain for exactly /mcp, and an open catch-all chain with CSRF off: that
   * chain, not the configurer's, would serve /mcp/.
   */
  @Configuration(proxyBeanMethods = false)
  static class ExactMcpChainAndOpenCatchAll {
    @Bean
    @Order(1)
    SecurityFilterChain mcpChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher("/mcp"))
          .with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain openChain(HttpSecurity http) {
      return http.csrf(AbstractHttpConfigurer::disable)
          .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
          .build();
    }
  }

  /** The application maps the DispatcherServlet itself, below /api, without the property. */
  @Configuration(proxyBeanMethods = false)
  static class OwnDispatcherServletRegistration {
    @Bean
    DispatcherServletRegistrationBean dispatcherServletRegistration(DispatcherServlet servlet) {
      return new DispatcherServletRegistrationBean(servlet, "/api");
    }
  }

  /** A configurer the application builds itself, not the bean. */
  @Configuration(proxyBeanMethods = false)
  static class HandBuiltConfigurerChain {
    @Bean
    SecurityFilterChain ownChain(
        HttpSecurity http, ClewOAuth2Settings settings, JwtDecoder decoder) {
      return http.with(new ClewOAuth2Configurer(settings, decoder), withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers(settings.mcpPath()))
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }
  }

  /**
   * The configurer on a chain for a bare /mcp, matched without the servlet path, and an open chain
   * for everything else.
   */
  @Configuration(proxyBeanMethods = false)
  static class BareMcpChain {
    @Bean
    @Order(1)
    SecurityFilterChain mcpChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher("/mcp"))
          .with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain openChain(HttpSecurity http) {
      return http.authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll()).build();
    }
  }

  /**
   * The configurer on a chain for /mcp and below, under the servlet path, as Spring Boot's DSL
   * reads it.
   */
  @Configuration(proxyBeanMethods = false)
  static class ServletPathMcpChain {
    @Bean
    @Order(1)
    SecurityFilterChain mcpChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.securityMatcher("/mcp/**")
          .with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain openChain(HttpSecurity http) {
      return http.authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll()).build();
    }
  }

  /** A chain bean with no Spring Security filter to run it. */
  @Configuration(proxyBeanMethods = false)
  static class UnregisteredChain {
    @Bean
    SecurityFilterChain ownChain() {
      return new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE);
    }
  }

  /** The configurer applied, but only to a chain that never sees /mcp. */
  @Configuration(proxyBeanMethods = false)
  static class ElsewhereChain {
    @Bean
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.securityMatcher("/api/**")
          .with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }
  }

  /** The configurer applied, but an earlier chain takes /mcp first. */
  @Configuration(proxyBeanMethods = false)
  static class ShadowedChain {
    @Bean
    @Order(1)
    SecurityFilterChain openChain(HttpSecurity http) {
      return http.securityMatcher("/mcp")
          .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
          .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain ownChain(HttpSecurity http, ClewOAuth2Configurer clew) {
      return http.with(clew, withDefaults())
          .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
          .build();
    }
  }

  /** An application identity resolver of its own. */
  @Configuration(proxyBeanMethods = false)
  static class OwnResolver {
    @Bean
    ClewIdentityResolver ownResolver() {
      return request -> new ClewIdentity(null, "own", Map.of());
    }
  }

  /** One JWT authentication converter of the application's. */
  @Configuration(proxyBeanMethods = false)
  static class OneConverter {
    @Bean
    JwtAuthenticationConverter firstConverter() {
      return new JwtAuthenticationConverter();
    }
  }

  /** A second one, which makes the choice ambiguous. */
  @Configuration(proxyBeanMethods = false)
  static class AnotherConverter {
    @Bean
    JwtAuthenticationConverter secondConverter() {
      return new JwtAuthenticationConverter();
    }
  }

  private static MockMvc mvc(AssertableWebApplicationContext context) {
    return MockMvcBuilders.webAppContextSetup(context)
        .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
        .build();
  }

  @Nested
  class Conditions {

    @Test
    void with_clew_oauth2_the_security_beans_exist() {
      configured.run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context).hasSingleBean(ClewOAuth2Settings.class);
        assertThat(context).hasSingleBean(ClewOAuth2Configurer.class);
        assertThat(context).hasBean(DEFAULT_CHAIN);
        assertThat(context.getBean(ClewIdentityResolver.class))
            .isInstanceOf(JwtIdentityResolver.class);
      });
    }

    @Test
    void without_clew_oauth2_no_security_bean_exists() {
      web.withClassLoader(new FilteredClassLoader(ClewOAuth2Configurer.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewOAuth2Settings.class);
            assertThat(context).doesNotHaveBean(ClewOAuth2Properties.class);
            assertThat(context).doesNotHaveBean(DEFAULT_CHAIN);
            assertThat(context.getBean(ClewIdentityResolver.class))
                .isNotInstanceOf(JwtIdentityResolver.class);
          });
    }

    @Test
    void a_user_security_filter_chain_disables_the_default_one() {
      configured
          .withUserConfiguration(OwnChain.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(DEFAULT_CHAIN);
            assertThat(context.getBeansOfType(SecurityFilterChain.class))
                .containsOnlyKeys("ownChain");
            assertThat(context).hasSingleBean(ClewOAuth2Configurer.class);
          });
    }

    @Test
    void a_user_identity_resolver_wins() {
      configured
          .withUserConfiguration(OwnResolver.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ClewIdentityResolver.class);
            assertThat(context).hasBean("ownResolver");
          });
    }
  }

  @Nested
  @ExtendWith(OutputCaptureExtension.class)
  class The_jwt_authentication_converter {

    @Test
    void no_converter_uses_the_default_quietly(CapturedOutput output) {
      configured.run(context -> {
        assertThat(context).hasNotFailed();
        Authentication rebuilt =
            context
                .getBean(IdentityAuthentications.class)
                .rebuild(new ClewIdentity(ISSUER, "alice", Map.of("scope", "mcp:tools")));
        assertThat(rebuilt.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .contains("SCOPE_mcp:tools");
      });
      assertThat(output).doesNotContain("JwtAuthenticationConverter");
    }

    @Test
    void two_jwt_authentication_converters_fail_startup() {
      configured
          .withUserConfiguration(OneConverter.class, AnotherConverter.class)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(NoUniqueBeanDefinitionException.class)
                  .hasMessageContaining("JwtAuthenticationConverter"));
    }
  }

  @Nested
  class The_mcp_path_requires_authentication_by_construction {

    private static final String CHALLENGE =
        "Bearer resource_metadata=\"https://mcp.example.com/.well-known/oauth-protected-resource/mcp\", scope=\"mcp:tools mcp:read\"";

    private void assertChallenged(WebApplicationContextRunner runner) {
      assertChallenged(runner, HttpMethod.POST);
    }

    private void assertChallenged(WebApplicationContextRunner runner, HttpMethod method) {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        MvcResult result = mvc(context).perform(request(method, "/mcp").content("{}")).andReturn();

        assertThat(result.getResponse().getStatus()).as(method.name()).isEqualTo(401);
        assertThat(result.getResponse().getHeader("WWW-Authenticate")).isEqualTo(CHALLENGE);
      });
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "HEAD", "DELETE", "OPTIONS", "PUT", "PATCH"})
    void every_method_is_challenged_under_a_permit_all_chain(String method) {
      assertChallenged(
          configured.withUserConfiguration(PermitAllChain.class), HttpMethod.valueOf(method));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "HEAD", "DELETE", "OPTIONS", "PUT", "PATCH"})
    void every_method_is_challenged_under_a_chain_with_no_rules(String method) {
      assertChallenged(
          configured.withUserConfiguration(NoAuthorizationChain.class), HttpMethod.valueOf(method));
    }

    private void assertTrailingSlashChallenged(WebApplicationContextRunner runner) {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        MockMvc mvc =
            MockMvcBuilders.webAppContextSetup(context)
                .addFilters(
                    context.getBean("springSecurityFilterChain", Filter.class),
                    UrlHandlerFilter.trailingSlashHandler("/mcp/**").wrapRequest().build())
                .build();

        MvcResult result = mvc.perform(post("/mcp/").content("{}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader("WWW-Authenticate")).isEqualTo(CHALLENGE);
      });
    }

    @Test
    void a_trailing_slash_that_a_later_filter_strips_is_still_challenged() {
      assertTrailingSlashChallenged(configured.withUserConfiguration(PermitEverythingChain.class));
    }

    @Test
    void the_default_chain_challenges_a_trailing_slash_rather_than_failing_csrf() {
      assertTrailingSlashChallenged(configured);
    }

    @Test
    void a_chain_that_permits_the_mcp_path_still_challenges_an_anonymous_call() {
      assertChallenged(configured.withUserConfiguration(PermitAllChain.class));
    }

    @Test
    void a_chain_with_no_authorization_rules_still_challenges_an_anonymous_call() {
      assertChallenged(configured.withUserConfiguration(NoAuthorizationChain.class));
    }

    @Test
    void a_hand_built_configurer_passes_startup() {
      assertChallenged(configured.withUserConfiguration(HandBuiltConfigurerChain.class));
    }
  }

  @Nested
  class The_servlet_path {

    @Test
    void the_probe_asks_about_the_endpoint_below_the_servlet_path() {
      configured
          .withUserConfiguration(BareMcpChain.class)
          .withPropertyValues("spring.mvc.servlet.path=/api")
          .run(context ->
              assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("/api/mcp")
                  .hasMessageContaining("does not apply ClewOAuth2Configurer"));
    }

    @Test
    void a_chain_for_mcp_below_the_servlet_path_passes() {
      configured
          .withUserConfiguration(ServletPathMcpChain.class)
          .withPropertyValues("spring.mvc.servlet.path=/api")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void the_default_chain_protects_the_endpoint_below_the_servlet_path() {
      configured
          .withPropertyValues("spring.mvc.servlet.path=/api")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ClewOAuth2Settings.class).mcpPath()).isEqualTo("/api/mcp");
            MvcResult result =
                mvc(context)
                    .perform(post("/api/mcp").servletPath("/api").content("{}"))
                    .andReturn();

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
          });
    }

    @Test
    void the_applications_own_dispatcher_servlet_mapping_sets_the_path() {
      configured
          .withUserConfiguration(OwnDispatcherServletRegistration.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ClewOAuth2Settings.class).mcpPath()).isEqualTo("/api/mcp");
          });
    }

    @Test
    void without_spring_boots_webmvc_module_the_property_sets_the_path() {
      MockEnvironment environment = new MockEnvironment().withProperty(SERVLET_PATH, "/api");
      FilteredClassLoader withoutWebMvc = new FilteredClassLoader(DispatcherServletPath.class);

      configured.run(context ->
          assertThat(
                  ClewOAuth2AutoConfiguration.mcpPath(context, withoutWebMvc, environment, "/mcp"))
              .isEqualTo("/api/mcp"));
    }

    @Test
    void with_no_dispatcher_servlet_path_bean_the_property_sets_the_path() {
      MockEnvironment environment = new MockEnvironment().withProperty(SERVLET_PATH, "/api");

      ClewTestRunners.webApplicationContext()
          .run(context ->
              assertThat(
                      ClewOAuth2AutoConfiguration.mcpPath(
                          context, getClass().getClassLoader(), environment, "/mcp"))
                  .isEqualTo("/api/mcp"));
    }

    @ParameterizedTest
    @CsvSource({"/, /mcp", "'', /mcp", "/api, /api/mcp", "/api/, /api/mcp", "/api/*, /api/mcp"})
    void the_endpoint_path_joins_the_servlet_path_and_the_http_path(
        String servletPath, String mcpPath) {
      assertThat(ClewOAuth2AutoConfiguration.mcpPath(servletPath, "/mcp")).isEqualTo(mcpPath);
    }
  }

  @Nested
  class Fail_closed {

    private static final String FIX = "http.with(clewOAuth2Configurer, withDefaults())";

    private void assertStartupFails(WebApplicationContextRunner runner, String reason) {
      runner.run(context ->
          assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining(reason)
              .hasMessageContaining(FIX));
    }

    @Test
    void a_chain_without_the_configurer_fails_startup() {
      assertStartupFails(
          configured.withUserConfiguration(UnprotectedChain.class),
          "does not apply ClewOAuth2Configurer");
    }

    @Test
    void the_configurer_on_a_chain_that_never_sees_the_mcp_path_fails_startup() {
      assertStartupFails(
          configured.withUserConfiguration(ElsewhereChain.class), "No SecurityFilterChain matches");
    }

    @Test
    void a_chain_for_exactly_the_mcp_path_leaves_its_trailing_slash_to_another_and_fails_startup() {
      assertStartupFails(
          configured.withUserConfiguration(ExactMcpChainAndOpenCatchAll.class), "/mcp/");
    }

    @Test
    void an_earlier_chain_that_takes_the_mcp_path_fails_startup() {
      assertStartupFails(
          configured.withUserConfiguration(ShadowedChain.class),
          "does not apply ClewOAuth2Configurer");
    }

    @Test
    void no_spring_security_filter_fails_startup() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewOAuth2AutoConfiguration.class))
          .withUserConfiguration(Decoder.class)
          .withPropertyValues(
              "clew.oauth2.resource=" + RESOURCE, "clew.oauth2.authorization-servers=" + ISSUER)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("No Spring Security filter chain")
                  .hasMessageContaining("spring-boot-security"));
    }

    @Test
    void a_chain_that_no_security_filter_runs_fails_startup() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewOAuth2AutoConfiguration.class))
          .withUserConfiguration(Decoder.class, UnregisteredChain.class)
          .withPropertyValues(
              "clew.oauth2.resource=" + RESOURCE, "clew.oauth2.authorization-servers=" + ISSUER)
          .run(context ->
              assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("No Spring Security filter chain")
                  .hasMessageContaining("spring-boot-security")
                  .hasMessageContaining("@EnableWebSecurity(debug = true)"));
    }

    @Test
    void no_jwt_decoder_fails_startup_naming_the_properties() {
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewHttpAutoConfiguration.class,
                  ClewOAuth2AutoConfiguration.class,
                  ServletWebSecurityAutoConfiguration.class))
          .withPropertyValues(
              "clew.oauth2.resource=" + RESOURCE, "clew.oauth2.authorization-servers=" + ISSUER)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("JwtDecoder")
                  .hasMessageContaining("spring.security.oauth2.resourceserver.jwt.issuer-uri")
                  .hasMessageContaining("spring.security.oauth2.resourceserver.jwt.jwk-set-uri"));
    }
  }

  @Nested
  class Settings {

    @Test
    void the_properties_and_the_http_path_bind() {
      configured
          .withPropertyValues("clew.http.path=/api/mcp")
          .run(context -> {
            ClewOAuth2Settings settings = context.getBean(ClewOAuth2Settings.class);
            assertThat(settings.resource()).isEqualTo(RESOURCE);
            assertThat(settings.authorizationServers()).containsExactly(ISSUER);
            assertThat(settings.scopes()).containsExactly("mcp:tools", "mcp:read");
            assertThat(settings.identityClaims()).containsExactly("email");
            assertThat(settings.mcpPath()).isEqualTo("/api/mcp");
          });
    }

    @Test
    void the_authorization_servers_default_to_the_issuer_uri() {
      web.withPropertyValues(
              "clew.oauth2.resource=" + RESOURCE,
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + ISSUER)
          .run(context ->
              assertThat(context.getBean(ClewOAuth2Settings.class).authorizationServers())
                  .containsExactly(ISSUER));
    }

    @Test
    void configured_authorization_servers_win_over_the_issuer_uri() {
      configured
          .withPropertyValues(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=https://other.example.com")
          .run(context ->
              assertThat(context.getBean(ClewOAuth2Settings.class).authorizationServers())
                  .containsExactly(ISSUER));
    }

    @Test
    void scopes_and_identity_claims_default_to_none() {
      web.withPropertyValues(
              "clew.oauth2.resource=" + RESOURCE, "clew.oauth2.authorization-servers=" + ISSUER)
          .run(context -> {
            ClewOAuth2Settings settings = context.getBean(ClewOAuth2Settings.class);
            assertThat(settings.scopes()).isEmpty();
            assertThat(settings.identityClaims()).isEmpty();
          });
    }

    @Test
    void a_missing_resource_fails_startup() {
      web.withPropertyValues("clew.oauth2.authorization-servers=" + ISSUER)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("clew.oauth2.resource"));
    }

    @Test
    void no_authorization_server_fails_startup() {
      web.withPropertyValues("clew.oauth2.resource=" + RESOURCE)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("clew.oauth2.authorization-servers"));
    }

    @Test
    void a_scope_with_a_quote_fails_startup() {
      configured
          .withPropertyValues("clew.oauth2.scopes=mcp:tools,quo\"te")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("clew.oauth2.scopes"));
    }
  }

  @Nested
  class The_default_chain {

    @Test
    void serves_the_metadata_to_anyone() {
      configured.run(context -> {
        MvcResult result =
            mvc(context).perform(get("/.well-known/oauth-protected-resource/mcp")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getResponse().getContentAsString()).contains(RESOURCE).contains(ISSUER);
      });
    }

    @Test
    void challenges_a_call_without_a_token() {
      configured.run(context -> {
        MvcResult result = mvc(context).perform(post("/mcp").content("{}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader("WWW-Authenticate"))
            .isEqualTo(
                "Bearer resource_metadata=\"https://mcp.example.com/.well-known/oauth-protected-resource/mcp\", scope=\"mcp:tools mcp:read\"");
      });
    }

    @Test
    void follows_the_http_path() {
      configured
          .withPropertyValues(
              "clew.http.path=/api/mcp", "clew.oauth2.resource=https://mcp.example.com/api/mcp")
          .run(context -> {
            MvcResult result = mvc(context).perform(post("/api/mcp").content("{}")).andReturn();

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(result.getResponse().getHeader("WWW-Authenticate"))
                .contains("/.well-known/oauth-protected-resource/api/mcp\"");
          });
    }

    @Test
    void authenticates_every_other_request() {
      configured.run(context -> {
        MvcResult result = mvc(context).perform(get("/anything")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
      });
    }
  }
}
