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

import org.jwcarman.clew.api.ClewIdentity;
import org.springframework.security.core.Authentication;

/**
 * Turns a stored {@link ClewIdentity} back into a Spring Security {@link Authentication}, for a
 * caller with no live one: every task run, and any request on a transport with no principal.
 * Declare a bean of this type to replace clew's.
 *
 * <p>This is a conversion hook, not a guard: Spring Security's own annotations decide access, with
 * the {@code Authentication} this returns.
 */
@FunctionalInterface
public interface IdentityAuthentications {

  /**
   * Rebuilds the authentication of {@code identity}.
   *
   * @param identity the caller; {@link ClewIdentity#ANONYMOUS} for an unauthenticated one
   * @return the caller's authentication, never null
   */
  Authentication rebuild(ClewIdentity identity);
}
