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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EncryptionKeysTest {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String ACTIVE = "active-key: ";

  static String key(int length) {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  static String key() {
    return key(32);
  }

  private static String previous(int index) {
    return "previous-keys[" + index + "]: ";
  }

  @Nested
  class Valid_keys {

    @Test
    void accepts_32_byte_keys() {
      String previous = key();
      EncryptionKeys keys = EncryptionKeys.of(key(), List.of(previous, key()));

      assertThat(keys.find(EncryptionKeys.keyId(Base64.getDecoder().decode(previous)))).isPresent();
      assertThat(keys.isEphemeral()).isFalse();
    }

    @Test
    void accepts_an_active_key_alone() {
      String active = key();
      EncryptionKeys keys = EncryptionKeys.of(active, List.of());

      assertThat(keys.activeId())
          .isEqualTo(EncryptionKeys.keyId(Base64.getDecoder().decode(active)));
      assertThat(keys.find(keys.activeId())).contains(keys.active());
    }

    @Test
    void count_is_the_active_key_plus_the_previous_keys() {
      assertThat(EncryptionKeys.of(key(), List.of()).count()).isEqualTo(1);
      assertThat(EncryptionKeys.of(key(), List.of(key(), key())).count()).isEqualTo(3);
    }

    @Test
    void to_string_counts_the_keys_and_never_shows_them() {
      String active = key();
      String previous = key();

      assertThat(EncryptionKeys.of(active, List.of(previous)))
          .hasToString("EncryptionKeys[keys=2]")
          .asString()
          .doesNotContain(active)
          .doesNotContain(previous);
    }
  }

  @Nested
  class Ephemeral_key {

    @Test
    void is_ephemeral_and_has_a_32_byte_active_key() {
      EncryptionKeys keys = EncryptionKeys.ephemeral();

      assertThat(keys.isEphemeral()).isTrue();
      assertThat(keys.active().getEncoded()).hasSize(32);
      assertThat(keys.activeId()).isEqualTo(EncryptionKeys.keyId(keys.active().getEncoded()));
      assertThat(keys).hasToString("EncryptionKeys[keys=1]");
      assertThat(keys.count()).isEqualTo(1);
    }

    @Test
    void two_ephemeral_keys_differ() {
      assertThat(EncryptionKeys.ephemeral().activeId())
          .isNotEqualTo(EncryptionKeys.ephemeral().activeId());
    }
  }

  @Nested
  class Active_key {

    private final List<String> none = List.of();

    @Test
    void that_is_missing_fails() {
      assertThatThrownBy(() -> EncryptionKeys.of(null, none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(ACTIVE + "must not be blank");
    }

    @Test
    void that_is_blank_fails() {
      assertThatThrownBy(() -> EncryptionKeys.of(" ", none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(ACTIVE + "must not be blank");
    }

    @Test
    void that_is_not_base64_fails() {
      String value = "not*base64*at*all";

      assertThatThrownBy(() -> EncryptionKeys.of(value, none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(ACTIVE)
          .message()
          .doesNotContain(value);
    }

    @Test
    void that_is_base64url_rather_than_base64_fails() {
      byte[] bytes = new byte[32];
      Arrays.fill(bytes, (byte) 0xFB);
      String value = Base64.getUrlEncoder().encodeToString(bytes);

      assertThatThrownBy(() -> EncryptionKeys.of(value, none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(ACTIVE)
          .message()
          .doesNotContain(value);
    }

    @Test
    void that_is_too_short_fails() {
      String value = key(16);

      assertThatThrownBy(() -> EncryptionKeys.of(value, none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(ACTIVE)
          .message()
          .doesNotContain(value);
    }

    @Test
    void that_is_too_long_fails() {
      String value = key(33);

      assertThatThrownBy(() -> EncryptionKeys.of(value, none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(ACTIVE)
          .message()
          .doesNotContain(value);
    }
  }

  @Nested
  class Previous_keys {

    @Test
    void previous_keys_without_active_fails() {
      String value = key();
      List<String> previous = List.of(value);

      assertThatThrownBy(() -> EncryptionKeys.of(null, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(ACTIVE + "is required when previous-keys is set");
    }

    @Test
    void a_null_previous_key_fails_naming_its_index() {
      List<String> previous = Arrays.asList(key(), null);
      String active = key();

      assertThatThrownBy(() -> EncryptionKeys.of(active, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(previous(1) + "must not be blank");
    }

    @Test
    void previous_keys_with_a_blank_active_key_fails() {
      List<String> previous = List.of(key());

      assertThatThrownBy(() -> EncryptionKeys.of(" ", previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(ACTIVE + "must not be blank");
    }

    @Test
    void a_previous_key_that_is_not_base64_fails_naming_its_index() {
      String value = "%%%%";
      List<String> previous = List.of(key(), value);
      String active = key();

      assertThatThrownBy(() -> EncryptionKeys.of(active, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(previous(1))
          .message()
          .doesNotContain(value);
    }

    @Test
    void a_previous_key_that_is_not_32_bytes_fails_naming_its_index() {
      String value = key(31);
      List<String> previous = List.of(value);
      String active = key();

      assertThatThrownBy(() -> EncryptionKeys.of(active, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(previous(0))
          .message()
          .doesNotContain(value);
    }

    @Test
    void a_blank_previous_key_fails_naming_its_index() {
      List<String> previous = List.of(key(), "");
      String active = key();

      assertThatThrownBy(() -> EncryptionKeys.of(active, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(previous(1) + "must not be blank");
    }

    @Test
    void the_active_key_repeated_as_a_previous_key_fails() {
      String value = key();
      List<String> previous = List.of(key(), value);

      assertThatThrownBy(() -> EncryptionKeys.of(value, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(previous(1) + "duplicates an earlier key");
    }

    @Test
    void a_repeated_previous_key_fails() {
      String value = key();
      List<String> previous = List.of(value, key(), value);
      String active = key();

      assertThatThrownBy(() -> EncryptionKeys.of(active, previous))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(previous(2) + "duplicates an earlier key");
    }
  }
}
