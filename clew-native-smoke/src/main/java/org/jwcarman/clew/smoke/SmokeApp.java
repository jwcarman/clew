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

package org.jwcarman.clew.smoke;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/**
 * The native smoke app: an OAuth2 resource server (a static public key) whose tools exercise what
 * the conformance app does not: Jakarta and Swagger keywords, method security, task stores and
 * types a handler names only in its body, and Actuator's health, info, metrics and audit events.
 * Each task store is a separate native image. Spring's method-security proxy applies every
 * annotation the guarded tools carry, {@code @Secured} and JSR-250 included.
 */
@SpringBootApplication
@EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true)
public class SmokeApp {

  public static void main(String[] args) {
    SpringApplication.run(SmokeApp.class, args);
  }

  /**
   * Authorities from {@code scope} with the prefix {@code PERM_}, not Spring's default {@code
   * SCOPE_}. A task's rebuilt caller goes through this converter too, so a task gated on a {@code
   * PERM_} authority shows that it did.
   */
  @Bean
  JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
    authorities.setAuthoritiesClaimName("scope");
    authorities.setAuthorityPrefix("PERM_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(authorities);
    return converter;
  }

  /** Stores audit events, clew's among them, for {@code /actuator/auditevents}. */
  @Bean
  InMemoryAuditEventRepository auditEventRepository() {
    return new InMemoryAuditEventRepository();
  }

  /** The bean {@code write_note}'s expression refers to as {@code @smokePolicy}. */
  @Bean
  SmokePolicy smokePolicy() {
    return new SmokePolicy(true);
  }

  /** A policy an expression calls by bean reference. */
  public static final class SmokePolicy {

    private final boolean open;

    SmokePolicy(boolean open) {
      this.open = open;
    }

    /** Whether writing is open. */
    public boolean open() {
      return open;
    }
  }
}
