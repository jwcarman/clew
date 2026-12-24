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
/**
 * Spring Security for clew: the auto-configuration of {@code clew-oauth2}, clew's OAuth2 resource
 * server, and method security for clew handlers. With method security, the application's
 * {@code @EnableMethodSecurity} proxy enforces {@code @PreAuthorize}, {@code @PostAuthorize},
 * {@code @PreFilter}, {@code @PostFilter}, {@code @Secured}, JSR-250 and
 * {@code @HandleAuthorizationDenied} around each call and each task run, and its refusal during a
 * call becomes -32001, or -32024 when it subscribes to an event. Before the call, clew asks
 * Spring's own authorization managers, with the application's method-security beans, the
 * argument-free question of who may see a handler in a list and start a call.
 *
 * <p>{@link org.jwcarman.clew.autoconfigure.security.IdentityAuthentications} is the one type here
 * an application may implement, to rebuild a stored caller as an {@code Authentication}. The rest
 * is <strong>internal</strong>: it is not part of clew's API and may change in any minor version,
 * without notice.
 */
package org.jwcarman.clew.autoconfigure.security;
