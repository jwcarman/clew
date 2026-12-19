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
 * An OAuth2 resource server for clew's HTTP transport: JWT bearer tokens bound to this server by
 * audience, RFC 9728 protected resource metadata, and the challenges MCP asks for, all on Spring
 * Security's own resource server. {@link org.jwcarman.clew.oauth2.ClewOAuth2Configurer} applies it
 * to a filter chain, and {@link org.jwcarman.clew.oauth2.JwtIdentityResolver} turns the validated
 * token into the caller's identity.
 */
package org.jwcarman.clew.oauth2;
