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
package org.jwcarman.clew.autoconfigure.security;

import org.jwcarman.clew.api.ClewExceptionTranslator;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.aot.hint.PrePostAuthorizeHintsRegistrar;
import org.springframework.security.aot.hint.SecurityHintsRegistrar;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;

/**
 * Makes clew's handlers honour Spring Security's method-security annotations when Spring Security
 * is on the classpath. It supplies:
 *
 * <ul>
 *   <li>the {@link HandlerAccess} the handler scanner asks for each handler's gate, which enforces
 *       {@code @PreAuthorize}, {@code @Secured}, the JSR-250 annotations, {@code @PreFilter},
 *       {@code @PostFilter} and {@code @PostAuthorize} with Spring's own managers, and runs each
 *       call as its caller;
 *   <li>an {@link IdentityAuthentications} that rebuilds a caller with no live authentication, as
 *       for every task run, unless the application (or clew-oauth2's auto-configuration) has one;
 *   <li>a {@link ClewExceptionTranslator} that answers an {@link AccessDeniedException} with -32001
 *       {@code Forbidden}, at the lowest precedence, so an application's translator for the same
 *       type wins;
 *   <li>Spring Security's own {@link PrePostAuthorizeHintsRegistrar}, which registers at build time
 *       the beans a {@code @PreAuthorize} or {@code @PostAuthorize} expression names ({@code
 *       @policy.open()}), so a native image can call them.
 * </ul>
 *
 * Without Spring Security the scanner gives every handler an open gate. It runs after clew-oauth2's
 * auto-configuration, whose {@code IdentityAuthentications} it must see first; the scanner reads
 * the access lazily, so the order against the engine's auto-configuration does not matter.
 */
@AutoConfiguration(afterName = "org.jwcarman.clew.autoconfigure.oauth2.ClewOAuth2AutoConfiguration")
@ConditionalOnClass(PreAuthorizeAuthorizationManager.class)
public class ClewMethodSecurityAutoConfiguration {

  /** Rebuilds a caller from its identity alone, unless the application has its own. */
  @Bean
  @ConditionalOnMissingBean
  IdentityAuthentications clewIdentityAuthentications() {
    return new PlainIdentityAuthentications();
  }

  /** Gives each handler its gate, configured from the application's method-security beans. */
  @Bean
  HandlerAccess clewHandlerAccess(ApplicationContext context, IdentityAuthentications identities) {
    return new MethodSecurityHandlerAccess(context, identities);
  }

  /** Answers a refused call with -32001 {@code Forbidden}; an application translator wins. */
  @Bean
  @Order(Ordered.LOWEST_PRECEDENCE)
  ClewExceptionTranslator<AccessDeniedException> clewAccessDeniedTranslator() {
    return new AccessDeniedTranslator();
  }

  /**
   * Spring Security declares this registrar only under {@code @EnableMethodSecurity}, which clew
   * does not require. Without it, a native image cannot call a bean an expression names, and the
   * call fails with an {@code Error}. It is static, as Spring's is, so asking for it at build time
   * creates nothing else. With {@code @EnableMethodSecurity} both run, and register the same hints.
   */
  @Bean
  @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
  static SecurityHintsRegistrar clewPrePostAuthorizeHints() {
    return new PrePostAuthorizeHintsRegistrar();
  }
}
