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

import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ProtocolError;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Translates {@link SmokeException} into a protocol error whose data is a {@link Problem}, a type
 * named only in the translator's body.
 */
@Configuration(proxyBeanMethods = false)
public class SmokeErrors {

  /** The JSON-RPC code a refusal is sent with. */
  public static final int REFUSED = -32050;

  /** The error data, named only in the translator's body. */
  public record Problem(String reason, String detail) {}

  /** What {@code refuse} throws. */
  public static final class SmokeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SmokeException(String message) {
      super(message);
    }
  }

  @Bean
  ClewExceptionTranslator<SmokeException> smokeExceptionTranslator() {
    return ClewExceptionTranslator.of(
        SmokeException.class,
        e -> new ProtocolError(REFUSED, "Refused", new Problem("smoke", e.getMessage())));
  }
}
