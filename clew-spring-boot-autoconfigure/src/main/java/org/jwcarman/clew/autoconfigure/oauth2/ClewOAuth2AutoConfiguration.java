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

import static org.springframework.security.config.Customizer.withDefaults;

import java.util.List;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.IdentityAuthentications;
import org.jwcarman.clew.http.ClewHttpController;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.oauth2.ClewOAuth2Configurer;
import org.jwcarman.clew.oauth2.ClewOAuth2Settings;
import org.jwcarman.clew.oauth2.JwtIdentityResolver;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.web.servlet.ConditionalOnDefaultServletWebSecurity;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.WebApplicationContext;

/**
 * Makes clew's HTTP transport an OAuth2 resource server when {@code clew-oauth2} is on the
 * classpath: every request to it needs a bearer JWT whose {@code aud} holds {@code
 * clew.oauth2.resource}. It supplies:
 *
 * <ul>
 *   <li>{@link ClewOAuth2Settings}, from {@code clew.oauth2.*}, and {@code clew.http.path} below
 *       the DispatcherServlet's path (Spring Boot's {@code DispatcherServletPath}, or {@code
 *       spring.mvc.servlet.path} without one); a value that breaks a rule fails startup, naming its
 *       property;
 *   <li>a {@link JwtIdentityResolver} as the {@link ClewIdentityResolver}, replacing the default
 *       that reads the principal's name, unless the application has its own resolver;
 *   <li>a {@link JwtIdentityAuthentications}, which rebuilds a caller for task runs and method
 *       security through the application's {@link JwtAuthenticationConverter}, unless the
 *       application has its own {@link IdentityAuthentications};
 *   <li>a {@link ClewOAuth2Configurer}, built on the application's {@link JwtDecoder} (Spring
 *       Boot's, from {@code spring.security.oauth2.resourceserver.jwt.*}, or its own);
 *   <li>a default {@link SecurityFilterChain}, only while the application has none: the configurer,
 *       the metadata URLs open to all, and everything else authenticated;
 *   <li>a startup check that fails closed: startup fails unless Spring Security's filter chain is
 *       registered and the chain that serves {@code clew.http.path} applies the configurer.
 * </ul>
 *
 * An application with its own chain applies the configurer to it with {@code
 * http.with(clewOAuth2Configurer, withDefaults())}. To run without it, as some tests may, exclude
 * this auto-configuration with {@code spring.autoconfigure.exclude}; the endpoint is then open. It
 * runs before the HTTP transport's auto-configuration, whose default resolver must see this one
 * first, and before Spring Boot's web security, whose default chains must see this one first.
 */
@AutoConfiguration(
    after = ClewEngineAutoConfiguration.class,
    before = ClewHttpAutoConfiguration.class,
    beforeName = {
      "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
      "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration"
    })
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({ClewOAuth2Configurer.class, ClewHttpController.class})
@EnableConfigurationProperties(ClewOAuth2Properties.class)
public class ClewOAuth2AutoConfiguration {

  static final String ISSUER_URI = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
  static final String SERVLET_PATH = "spring.mvc.servlet.path";
  static final String JWK_SET_URI = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";

  private static final String METADATA_PATH = "/.well-known/oauth-protected-resource";

  /** Probed by name; {@link ClewOAuth2RuntimeHints} registers it for a native image. */
  static final String DISPATCHER_SERVLET_PATH =
      "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath";

  /** The resource server's settings, unless the application has its own. */
  @Bean
  @ConditionalOnMissingBean
  ClewOAuth2Settings clewOAuth2Settings(
      ClewOAuth2Properties properties,
      ClewProperties clew,
      Environment environment,
      ApplicationContext context) {
    return toSettings(
        properties,
        mcpPath(context, context.getClassLoader(), environment, clew.http().path()),
        environment.getProperty(ISSUER_URI));
  }

  /**
   * The MCP endpoint's path within the application: {@code clew.http.path} below the
   * DispatcherServlet's path, which Spring Security's matchers see in front of it. That path comes
   * from Spring Boot's {@code DispatcherServletPath} bean, which an application that maps the
   * DispatcherServlet itself supplies too, when Spring Boot's web MVC module is present and there
   * is one such bean; otherwise from {@code spring.mvc.servlet.path}.
   */
  static String mcpPath(
      ListableBeanFactory beans, ClassLoader loader, Environment environment, String httpPath) {
    if (ClassUtils.isPresent(DISPATCHER_SERVLET_PATH, loader)) {
      String path = BootServletPath.relativePath(beans, httpPath);
      if (path != null) {
        return path;
      }
    }
    return mcpPath(environment.getProperty(SERVLET_PATH, "/"), httpPath);
  }

  /**
   * {@code clew.http.path} below the servlet path {@code spring.mvc.servlet.path}. A trailing
   * {@code /} or {@code /*} on the servlet path is dropped, as Spring Boot does.
   */
  static String mcpPath(String servletPath, String httpPath) {
    String prefix = servletPath;
    int star = prefix.indexOf('*');
    if (star != -1) {
      prefix = prefix.substring(0, star);
    }
    if (prefix.endsWith("/")) {
      prefix = prefix.substring(0, prefix.length() - 1);
    }
    return prefix + httpPath;
  }

  /** Reads the caller from the validated JWT, unless the application has its own resolver. */
  @Bean
  @ConditionalOnMissingBean(ClewIdentityResolver.class)
  JwtIdentityResolver clewOAuth2IdentityResolver(ClewOAuth2Settings settings) {
    return new JwtIdentityResolver(settings.identityClaims());
  }

  /**
   * Rebuilds a caller read from a JWT through the application's {@link JwtAuthenticationConverter},
   * or Spring's default one when it has none, for task runs and method security, unless the
   * application has its own {@link IdentityAuthentications}. Two converters fail startup.
   */
  @Bean
  @ConditionalOnMissingBean(IdentityAuthentications.class)
  JwtIdentityAuthentications clewIdentityAuthentications(
      ObjectProvider<JwtAuthenticationConverter> converter) {
    return new JwtIdentityAuthentications(
        converter.getIfAvailable(JwtAuthenticationConverter::new));
  }

  /** The configurer for the default chain or the application's own. */
  @Bean
  @ConditionalOnMissingBean
  ClewOAuth2Configurer clewOAuth2Configurer(
      ClewOAuth2Settings settings, ObjectProvider<JwtDecoder> decoder) {
    return new ClewOAuth2Configurer(
        settings,
        decoder.getIfAvailable(() -> {
          throw new IllegalStateException(
              ("clew-oauth2 needs a JwtDecoder to check bearer tokens, and there is none. Set %s"
                      + " to the authorization server's issuer, or %s to its JWK set, so that"
                      + " Spring Boot builds one, or declare a JwtDecoder bean.")
                  .formatted(ISSUER_URI, JWK_SET_URI));
        }));
  }

  /**
   * Fails startup unless Spring Security's filter chain is registered and the chain that serves the
   * MCP path applies the configurer, so that a missing or misplaced chain never leaves the endpoint
   * open.
   */
  @Bean
  SmartInitializingSingleton clewOAuth2ChainCheck(
      ObjectProvider<FilterChainProxy> filterChainProxy,
      ClewOAuth2Configurer configurer,
      ClewOAuth2Settings settings,
      WebApplicationContext context) {
    return () -> {
      FilterChainProxy chains = filterChainProxy.getIfAvailable();
      if (chains == null) {
        throw noSecurity(settings);
      }
      configurer.verify(chains.getFilterChains(), context.getServletContext());
    };
  }

  private static IllegalStateException noSecurity(ClewOAuth2Settings settings) {
    return new IllegalStateException(
        ("No Spring Security filter chain is registered, so nothing protects the MCP endpoint at"
                + " %s. Keep spring-boot-security (clew-oauth2 brings it) and its"
                + " auto-configuration, or register the filter chain with @EnableWebSecurity."
                + " @EnableWebSecurity(debug = true) also hides the chain from this check.")
            .formatted(settings.mcpPath()));
  }

  /**
   * Maps the properties onto the settings: the authorization servers default to the issuer URI when
   * they are unset, and the settings' constructor checks the result.
   */
  static ClewOAuth2Settings toSettings(
      ClewOAuth2Properties properties, String mcpPath, String issuerUri) {
    List<String> authorizationServers = properties.authorizationServers();
    if ((authorizationServers == null || authorizationServers.isEmpty()) && issuerUri != null) {
      authorizationServers = List.of(issuerUri);
    }
    return new ClewOAuth2Settings(
        properties.resource(),
        authorizationServers,
        properties.scopes(),
        properties.identityClaims(),
        mcpPath);
  }

  /**
   * Reads Spring Boot's {@link DispatcherServletPath}: a class of its own, so that the type is only
   * loaded once it is known to be present.
   */
  static final class BootServletPath {

    private BootServletPath() {}

    /** {@code path} below the one DispatcherServletPath bean; null when there is not one. */
    static String relativePath(ListableBeanFactory beans, String path) {
      DispatcherServletPath servletPath =
          beans.getBeanProvider(DispatcherServletPath.class).getIfUnique();
      return servletPath == null ? null : servletPath.getRelativePath(path);
    }
  }

  /**
   * The paths the configurer guards: the MCP path and everything below it, as a path pattern ending
   * in {@code /**}, which matches the path itself too.
   */
  static String guarded(String mcpPath) {
    return "/".equals(mcpPath) ? "/**" : mcpPath + "/**";
  }

  /** The default chain, only while the application has no chain of its own. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnDefaultServletWebSecurity
  static class DefaultChain {

    /**
     * Applies the configurer, opens the metadata URLs to all and authenticates every other request.
     * CSRF protection stays on, except on the MCP path and every path below it, the paths the
     * configurer guards, where a request with no token must get the 401 challenge.
     */
    @Bean
    SecurityFilterChain clewSecurityFilterChain(
        ObjectProvider<HttpSecurity> httpSecurity,
        ClewOAuth2Configurer configurer,
        ClewOAuth2Settings settings) {
      HttpSecurity http = httpSecurity.getIfAvailable();
      if (http == null) {
        throw noSecurity(settings);
      }
      // Spring Boot's matcher builder puts the servlet path in front of a string pattern; these
      // paths are within the application already.
      PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
      return http.with(configurer, withDefaults())
          .csrf(csrf -> csrf.ignoringRequestMatchers(paths.matcher(guarded(settings.mcpPath()))))
          .authorizeHttpRequests(authorize ->
              authorize
                  .requestMatchers(
                      paths.matcher(HttpMethod.GET, METADATA_PATH),
                      paths.matcher(HttpMethod.GET, METADATA_PATH + "/**"))
                  .permitAll()
                  .anyRequest()
                  .authenticated())
          .build();
    }
  }
}
