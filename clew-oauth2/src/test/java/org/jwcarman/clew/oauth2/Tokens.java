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
package org.jwcarman.clew.oauth2;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Signs test tokens with a key generated per run; {@link #decoder()} trusts only that key. */
final class Tokens {

  static final String RESOURCE = "https://mcp.example.com/mcp";
  static final String ISSUER = "https://issuer.example.com/realms/clew";
  static final String SUBJECT = "alice";

  private static final RSAKey KEY = generate();
  private static final RSAKey OTHER_KEY = generate();

  private Tokens() {}

  /** Returns a decoder that trusts the test key, with Spring's default validators. */
  static JwtDecoder decoder() {
    return NimbusJwtDecoder.withPublicKey(publicKey()).build();
  }

  /** Returns claims for a token that is valid for {@link #RESOURCE} for five more minutes. */
  static JWTClaimsSet.Builder valid() {
    Instant now = Instant.now();
    return new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .subject(SUBJECT)
        .audience(RESOURCE)
        .issueTime(Date.from(now))
        .expirationTime(Date.from(now.plus(Duration.ofMinutes(5))));
  }

  /** Returns the valid claims, with a {@code scope} claim. */
  static JWTClaimsSet.Builder withScope(String scope) {
    return valid().claim("scope", scope);
  }

  /** Returns the claims with {@code aud} replaced; null removes it. */
  static JWTClaimsSet.Builder withAudience(List<String> audience) {
    return valid().audience(audience);
  }

  /** Signs the claims with the trusted key. */
  static String sign(JWTClaimsSet.Builder claims) {
    return sign(claims, KEY);
  }

  /** Signs the claims with a key the decoder does not trust. */
  static String signWithAnotherKey(JWTClaimsSet.Builder claims) {
    return sign(claims, OTHER_KEY);
  }

  private static String sign(JWTClaimsSet.Builder claims, RSAKey key) {
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
            claims.build());
    try {
      jwt.sign(new RSASSASigner(key));
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot sign a test token", e);
    }
    return jwt.serialize();
  }

  private static RSAPublicKey publicKey() {
    try {
      return KEY.toRSAPublicKey();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot read the test key", e);
    }
  }

  private static RSAKey generate() {
    try {
      return new RSAKeyGenerator(2048).keyIDFromThumbprint(true).generate();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot generate a test key", e);
    }
  }
}
