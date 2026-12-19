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

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signs test tokens, with Spring's own encoder, under a key generated per run; {@link #decoder()}
 * trusts only that key.
 */
final class Tokens {

  static final String RESOURCE = "https://mcp.example.com/mcp";
  static final String ISSUER = "https://issuer.example.com/realms/clew";
  static final String SUBJECT = "alice";

  private static final KeyPair KEY = generate();
  private static final KeyPair OTHER_KEY = generate();

  private Tokens() {}

  /** Returns a decoder that trusts the test key, with Spring's default validators. */
  static JwtDecoder decoder() {
    return NimbusJwtDecoder.withPublicKey(publicKey(KEY)).build();
  }

  /**
   * Returns a decoder that trusts the test key and validates nothing else, as an application's
   * decoder does when its own validator replaced Spring's defaults.
   */
  static JwtDecoder permissiveDecoder() {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey(KEY)).build();
    decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
    return decoder;
  }

  /** Returns claims for a token that is valid for {@link #RESOURCE} for five more minutes. */
  static JwtClaimsSet.Builder valid() {
    Instant now = Instant.now();
    return JwtClaimsSet.builder()
        .issuer(ISSUER)
        .subject(SUBJECT)
        .audience(List.of(RESOURCE))
        .issuedAt(now)
        .expiresAt(now.plus(Duration.ofMinutes(5)));
  }

  /** Returns the valid claims, with a {@code scope} claim. */
  static JwtClaimsSet.Builder withScope(String scope) {
    return valid().claim("scope", scope);
  }

  /** Returns the valid claims with {@code aud} replaced. */
  static JwtClaimsSet.Builder withAudience(List<String> audience) {
    return valid().audience(audience);
  }

  /** Returns the valid claims without {@code claim}. */
  static JwtClaimsSet.Builder without(String claim) {
    return valid().claims(claims -> claims.remove(claim));
  }

  /** Signs the claims with the trusted key. */
  static String sign(JwtClaimsSet.Builder claims) {
    return sign(claims, KEY);
  }

  /** Signs the claims with a key the decoder does not trust. */
  static String signWithAnotherKey(JwtClaimsSet.Builder claims) {
    return sign(claims, OTHER_KEY);
  }

  /** The claims as an unsecured JWT: header {@code {"alg":"none"}} and no signature. */
  static String unsigned(JwtClaimsSet.Builder claims) {
    String payload = sign(claims).split("\\.")[1];
    String header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
    return header + "." + payload + ".";
  }

  /**
   * The claims signed with HS256, using the trusted RSA public key's encoding as the HMAC secret:
   * the classic algorithm-confusion attack.
   */
  static String hs256WithThePublicKey(JwtClaimsSet.Builder claims) {
    JwtEncoder encoder =
        NimbusJwtEncoder.withSecretKey(new SecretKeySpec(publicKey(KEY).getEncoded(), "HmacSHA256"))
            .build();
    return encoder
        .encode(
            JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
        .getTokenValue();
  }

  private static String sign(JwtClaimsSet.Builder claims, KeyPair key) {
    JwtEncoder encoder =
        NimbusJwtEncoder.withKeyPair(publicKey(key), (RSAPrivateKey) key.getPrivate()).build();
    return encoder
        .encode(
            JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(), claims.build()))
        .getTokenValue();
  }

  private static RSAPublicKey publicKey(KeyPair key) {
    return (RSAPublicKey) key.getPublic();
  }

  private static KeyPair generate() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Cannot generate a test key", e);
    }
  }
}
