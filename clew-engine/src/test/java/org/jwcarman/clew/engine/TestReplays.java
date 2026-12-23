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
package org.jwcarman.clew.engine;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import tools.jackson.databind.ObjectMapper;

/** Builds the {@link Replay} that tests hand to handler classes and handler contexts. */
public final class TestReplays {

  private static final SecureRandom RANDOM = new SecureRandom();

  private TestReplays() {}

  /** A random encryption key in base64. */
  public static String key() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  /**
   * A replay over a fresh ephemeral key, the default settings and the system clock, with {@code
   * json} as both clew's wire mapper and the application's binding mapper.
   */
  public static Replay replay(ObjectMapper json) {
    return replay(json, ClewObservations.NOOP);
  }

  /** A replay as {@link #replay(ObjectMapper)}, whose rounds report to {@code observations}. */
  public static Replay replay(ObjectMapper json, ClewObservations observations) {
    return new Replay(
        new RequestStateCodec(EncryptionKeys.ephemeral(), json),
        new Round.Services(
            new ElicitationShapes(json), json, json, ReplaySettings.DEFAULTS, observations),
        Clock.systemUTC());
  }
}
