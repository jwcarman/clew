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

import org.aopalliance.intercept.MethodInvocation;
import org.springframework.expression.Expression;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.method.MethodInvocationResult;

/**
 * What one handler's gate checks around each call, because it needs the arguments or the result:
 * {@code @PreFilter}, an argument-dependent {@code @PreAuthorize}, {@code @PostFilter} and
 * {@code @PostAuthorize}, applied in that order, as Spring's method-security interceptors order
 * them. Each is null when the handler has none.
 *
 * @param expressions the expression handler the filters evaluate with
 * @param preFilter the parsed {@code @PreFilter} expression
 * @param preFilterTarget the parameter {@code @PreFilter} names, or empty for the only one
 * @param preAuthorize decides an argument-dependent {@code @PreAuthorize}
 * @param postFilter the parsed {@code @PostFilter} expression
 * @param postAuthorize decides {@code @PostAuthorize}
 */
record CallChecks(
    MethodSecurityExpressionHandler expressions,
    Expression preFilter,
    String preFilterTarget,
    AuthorizationManager<MethodInvocation> preAuthorize,
    Expression postFilter,
    AuthorizationManager<MethodInvocationResult> postAuthorize) {

  /** Returns whether there is nothing to check around a call. */
  boolean isEmpty() {
    return preFilter == null && preAuthorize == null && postFilter == null && postAuthorize == null;
  }
}
