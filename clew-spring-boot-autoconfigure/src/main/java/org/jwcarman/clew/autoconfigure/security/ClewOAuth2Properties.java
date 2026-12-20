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
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The OAuth2 resource server's configuration properties, bound from {@code clew.oauth2.}. They are
 * checked when the settings are built: see {@code ClewOAuth2Settings}.
 *
 * @param resource this server's resource identifier (RFC 8707): an absolute {@code https} URI,
 *     which every token's {@code aud} must contain exactly; {@code http} only on {@code localhost}
 *     or {@code 127.0.0.1}. Required
 * @param authorizationServers the authorization servers whose tokens this server accepts, listed in
 *     the protected resource metadata; {@code spring.security.oauth2.resourceserver.jwt.issuer-uri}
 *     when unset
 * @param scopes the scopes the metadata and the challenges advertise; each without whitespace,
 *     {@code "} or {@code \}
 * @param identityClaims the token claims copied into the caller's {@code ClewIdentity}; none by
 *     default
 */
@ConfigurationProperties("clew.oauth2")
public record ClewOAuth2Properties(
    String resource,
    List<String> authorizationServers,
    List<String> scopes,
    List<String> identityClaims) {}
