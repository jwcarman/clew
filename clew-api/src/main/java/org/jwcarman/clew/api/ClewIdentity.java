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
package org.jwcarman.clew.api;

import tools.jackson.core.io.JsonStringEncoder;

/**
 * Who is calling: the issuer that vouched for the caller, the caller's subject at that issuer, and
 * a snapshot of selected claims. A handler reads it from {@link ClewRequestContext#identity()}. It
 * never holds a credential: no token, password or key reaches a handler through it.
 *
 * <p>{@link #ANONYMOUS} stands for an unauthenticated caller. An identity with a subject and no
 * issuer is what a plain servlet {@code Principal} gives: its name is the subject.
 *
 * <p>{@link #key()} is what clew compares to decide whether two requests come from the same caller,
 * for example whether a caller owns a task. Claims never take part in it.
 *
 * <p>{@link #toString()} shows the issuer and subject only, never the claims, so that logging an
 * identity cannot leak what the claims hold.
 *
 * @param issuer the issuer that vouched for the caller, such as a token's {@code iss}; null when
 *     the identity comes from a plain principal, or is anonymous; never blank
 * @param subject the caller's subject at the issuer, such as a token's {@code sub}, or the
 *     principal's name; never blank, and null only when anonymous, which has no issuer and no
 *     claims
 * @param claims a snapshot of selected claims; null is {@link ClewClaims#NONE}
 */
public record ClewIdentity(String issuer, String subject, ClewClaims claims) {

  /** The unauthenticated caller: no issuer, no subject and no claims. */
  public static final ClewIdentity ANONYMOUS = new ClewIdentity(null, null, ClewClaims.NONE);

  /**
   * Checks the issuer and the subject.
   *
   * @throws IllegalArgumentException if the subject or the issuer is blank, or if there is an
   *     issuer or a claim but no subject
   */
  public ClewIdentity {
    if (subject == null) {
      if (issuer != null) {
        throw new IllegalArgumentException("An identity with an issuer must have a subject");
      }
      if (claims != null && !claims.isEmpty()) {
        throw new IllegalArgumentException("An identity with claims must have a subject");
      }
    } else if (subject.isBlank()) {
      throw new IllegalArgumentException("An identity's subject must not be blank");
    }
    if (issuer != null && issuer.isBlank()) {
      throw new IllegalArgumentException(
          "An identity's issuer must not be blank; use null for none");
    }
    claims = claims == null ? ClewClaims.NONE : claims;
  }

  /** Returns whether this is an unauthenticated caller, which has no subject. */
  public boolean isAnonymous() {
    return subject == null;
  }

  /**
   * Returns the key that tells callers apart: always the two-element JSON array text {@code
   * ["<issuer>","<subject>"]}, with {@code null} in place of a missing issuer (as in {@code
   * [null,"bob"]}), so that no two issuer and subject pairs share a key whatever their strings
   * hold; null when anonymous. The strings are escaped by Jackson's {@link JsonStringEncoder}, as
   * clew's wire mapper writes them.
   */
  public String key() {
    if (subject == null) {
      return null;
    }
    JsonStringEncoder encoder = JsonStringEncoder.getInstance();
    StringBuilder json = new StringBuilder("[");
    if (issuer == null) {
      json.append("null");
    } else {
      json.append('"');
      encoder.quoteAsString(issuer, json);
      json.append('"');
    }
    json.append(",\"");
    encoder.quoteAsString(subject, json);
    return json.append("\"]").toString();
  }

  /** Returns the issuer and subject; the claims are left out, so that logs never show them. */
  @Override
  public String toString() {
    return "ClewIdentity[issuer=" + issuer + ", subject=" + subject + "]";
  }
}
