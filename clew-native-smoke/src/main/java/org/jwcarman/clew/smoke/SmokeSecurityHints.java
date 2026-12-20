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

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Lets a native image read {@code authentication.name} in a method-security expression when the
 * caller signed in with a JWT, as {@code sign} and {@code whoami} do.
 *
 * <p>SpEL finds {@code name} by reflection on the authentication's own class. Spring Security
 * registers {@code AbstractAuthenticationToken}'s public methods, but not those of the resource
 * server's {@link JwtAuthenticationToken}, which declares its own {@code getName()}; without this
 * hint the expression fails with {@code EL1008E: Property or field 'name' cannot be found}, and the
 * call is refused. It is a gap in Spring Security's hints, so the application carries it, not clew.
 * An application with another {@code Authentication} type registers that type instead.
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(SmokeSecurityHints.JwtAuthenticationHints.class)
public class SmokeSecurityHints {

  /** Only the nested registrar does anything; Spring instantiates this class reflectively. */
  private SmokeSecurityHints() {}

  /** The public methods of {@link JwtAuthenticationToken}, which SpEL reads properties through. */
  static final class JwtAuthenticationHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints
          .reflection()
          .registerType(JwtAuthenticationToken.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
  }
}
