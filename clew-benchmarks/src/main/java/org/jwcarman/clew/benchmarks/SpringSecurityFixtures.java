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
package org.jwcarman.clew.benchmarks;

import java.util.List;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.autoconfigure.security.ClewMethodSecurityAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.IdentityAuthentications;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.context.SecurityContextImpl;

/**
 * The method-security gates, built as Spring Boot builds them: the auto-configuration in a bare
 * application context, with an {@link IdentityAuthentications} that gives every caller the {@code
 * SCOPE_read} authority and the {@code agent} role, and the {@code policy} bean ({@link
 * FixturePolicy}) that expressions reference. The fixture tools are a bean of the context, so
 * Spring's method-security proxy applies their annotations too, as it does in an application: each
 * guarded tool runs on, and is gated for, that proxied bean.
 *
 * <p>The caller's authentication is either rebuilt from its identity on every use ({@link
 * #rebuilding()}, which is a task run, or a transport that sets no authentication) or already in
 * the holder, as Spring Security's filter chain leaves it on a live HTTP request ({@link #live()}).
 */
final class SpringSecurityFixtures implements AutoCloseable {

  /** The caller of every guarded request. */
  static final ClewIdentity CALLER = new ClewIdentity(null, "alice", null);

  /** What the caller is granted: the read scope, and the role of the JSR-250 fixtures. */
  private static final String[] AUTHORITIES = {"SCOPE_read", "ROLE_agent"};

  private static final Authentication AUTHENTICATION =
      UsernamePasswordAuthenticationToken.authenticated(
          "alice", null, AuthorityUtils.createAuthorityList(AUTHORITIES));

  private final AnnotationConfigApplicationContext context =
      new AnnotationConfigApplicationContext();

  private SpringSecurityFixtures(Supplier<SecurityContextHolderStrategy> holder) {
    context.registerBean(
        "benchmarkIdentities",
        IdentityAuthentications.class,
        () -> SpringSecurityFixtures::rebuilt);
    context.registerBean("policy", FixturePolicy.class, () -> new FixturePolicy(true));
    context.registerBean("fixtureTools", FixtureTools.class);
    context.register(MethodSecurity.class);
    if (holder != null) {
      context.registerBean("benchmarkHolder", SecurityContextHolderStrategy.class, holder);
    }
    context.register(ClewMethodSecurityAutoConfiguration.class);
    context.refresh();
  }

  /** Builds the caller's token afresh, as a rebuild from the identity does. */
  private static Authentication rebuilt(ClewIdentity identity) {
    return UsernamePasswordAuthenticationToken.authenticated(
        identity.subject(), null, AuthorityUtils.createAuthorityList(AUTHORITIES));
  }

  /** Gates whose caller has no authentication in the holder, so each use rebuilds it. */
  static SpringSecurityFixtures rebuilding() {
    return new SpringSecurityFixtures(null);
  }

  /** Gates whose caller is already authenticated in the holder, as on a live HTTP request. */
  static SpringSecurityFixtures live() {
    return new SpringSecurityFixtures(Fixed::new);
  }

  /** Returns the gates the auto-configuration gives each handler. */
  HandlerAccess access() {
    return context.getBean(HandlerAccess.class);
  }

  /** Returns {@code tools}, each run on the proxied fixture bean and behind its gate. */
  List<RegisteredTool> gated(List<RegisteredTool> tools) {
    FixtureTools bean = context.getBean(FixtureTools.class);
    return tools.stream().map(tool -> Fixtures.gated(tool, access(), bean)).toList();
  }

  @Override
  public void close() {
    context.close();
  }

  /** The proxy the application declares; the fixtures carry {@code @RolesAllowed}. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(jsr250Enabled = true, proxyTargetClass = true)
  static class MethodSecurity {}

  /** A holder that always holds the authenticated caller, and keeps no other context. */
  private static final class Fixed implements SecurityContextHolderStrategy {

    private final SecurityContext held = new SecurityContextImpl(AUTHENTICATION);

    @Override
    public void clearContext() {
      // The held context is the one every call sees.
    }

    @Override
    public SecurityContext getContext() {
      return held;
    }

    @Override
    public void setContext(SecurityContext context) {
      // A live caller's context is never replaced.
    }

    @Override
    public SecurityContext createEmptyContext() {
      return new SecurityContextImpl();
    }
  }
}
