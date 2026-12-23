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

package org.jwcarman.clew.examples.events;

import static org.springframework.security.config.Customizer.withDefaults;

import org.jwcarman.clew.api.event.ClewEventAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * HTTP Basic with three demo users, so the example needs no authorization server. A real server
 * would authenticate as an OAuth2 resource server: see {@code examples/secured}.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

  @Bean
  SecurityFilterChain mcpSecurity(HttpSecurity http) {
    return http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
        .httpBasic(withDefaults())
        // A browser sends Basic credentials by itself, so keep CSRF protection everywhere but
        // /mcp: MCP clients have no CSRF token, and there clew itself refuses other origins and
        // bodies that are not JSON.
        .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
        .sessionManagement(
            sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .build();
  }

  /** Customers follow their own orders only. A customer here is a signed-in user. */
  @Bean
  ClewEventAccess<OrderShipped, OrderSubscription> orderShippedAccess() {
    return (subscription, ctx) -> subscription.customerId().equals(ctx.identity().subject());
  }

  /** Alice and Bob are on call; Carol is not. {@link Teams} says which team each is on. */
  @Bean
  UserDetailsService users(@Value("${demo.password}") String password) {
    return new InMemoryUserDetailsManager(
        user("alice", password, "ONCALL"),
        user("bob", password, "ONCALL"),
        user("carol", password, "STAFF"));
  }

  private static UserDetails user(String name, String password, String role) {
    return User.withUsername(name).password("{noop}" + password).roles(role).build();
  }
}
