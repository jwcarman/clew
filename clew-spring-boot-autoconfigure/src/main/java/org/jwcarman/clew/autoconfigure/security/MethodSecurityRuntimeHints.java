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

import java.util.List;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * The class names method security probes with {@code ClassUtils.isPresent}: JSR-250's {@code
 * RolesAllowed}, which switches JSR-250 checks on, and Spring Security's {@code
 * GrantedAuthorityDefaults}, which carries a custom role prefix.
 *
 * <p>Each is a type hint, when the class is present at build time: in a native image, a probe for
 * an unregistered class would say it is absent, and the code would silently take the other branch
 * (plan Decision 8). Registered through {@code META-INF/spring/aot.factories}.
 */
final class MethodSecurityRuntimeHints implements RuntimeHintsRegistrar {

  /** The class names this package probes. */
  static final List<String> PROBED =
      List.of(
          MethodSecurityHandlerAccess.ROLES_ALLOWED,
          MethodSecurityHandlerAccess.GRANTED_AUTHORITY_DEFAULTS);

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    for (String name : PROBED) {
      hints.reflection().registerTypeIfPresent(classLoader, name);
    }
  }
}
