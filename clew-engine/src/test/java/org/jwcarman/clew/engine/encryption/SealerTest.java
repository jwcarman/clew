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
package org.jwcarman.clew.engine.encryption;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SealerTest {

  private static final byte VERSION = 7;
  private static final byte[] PURPOSE = "test/purpose".getBytes(StandardCharsets.UTF_8);
  private static final byte[] PLAINTEXT = "plain".getBytes(StandardCharsets.UTF_8);

  private final Sealer sealer = new Sealer(EncryptionKeys.of(EncryptionKeysTest.key(), List.of()));

  @Nested
  class Opening {

    @Test
    void a_token_opens_for_its_version_and_purpose() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length()))
          .hasValueSatisfying(opened -> assertThat(opened).isEqualTo(PLAINTEXT));
    }

    @Test
    void a_token_does_not_open_for_another_purpose_of_the_same_version() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, new byte[0], token, token.length())).isEmpty();
    }

    @Test
    void a_token_does_not_open_for_another_version() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open((byte) 8, PURPOSE, token, token.length())).isEmpty();
    }

    @Test
    void a_token_over_the_limit_is_empty() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length() - 1)).isEmpty();
    }

    @Test
    void a_token_under_a_key_not_held_is_empty() {
      String token = new Sealer(EncryptionKeys.ephemeral()).seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length())).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Bw", "not base64!", "===="})
    void text_that_is_not_a_token_is_empty(String token) {
      assertThat(sealer.open(VERSION, PURPOSE, token, 100)).isEmpty();
    }
  }
}
