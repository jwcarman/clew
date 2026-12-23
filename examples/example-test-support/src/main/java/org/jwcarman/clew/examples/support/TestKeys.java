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

package org.jwcarman.clew.examples.support;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Keys the examples' tests give the app. Each is generated once per test JVM, so no key is
 * committed and none can be copied into a real app.
 */
public final class TestKeys {

  /** The property that names the key clew seals {@code requestState} with. */
  public static final String ENCRYPTION_KEY_PROPERTY = "clew.encryption.active-key";

  private static final SecureRandom RANDOM = new SecureRandom();

  /** A random 256-bit encryption key in base64, as {@code openssl rand -base64 32} prints one. */
  public static final String ENCRYPTION_KEY = randomKey();

  private TestKeys() {}

  private static String randomKey() {
    byte[] key = new byte[32];
    RANDOM.nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }
}
