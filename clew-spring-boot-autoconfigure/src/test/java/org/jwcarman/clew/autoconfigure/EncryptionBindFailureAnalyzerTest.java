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
package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Starts real applications, because only they print Boot's failure analysis. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
@ExtendWith(OutputCaptureExtension.class)
class EncryptionBindFailureAnalyzerTest {

  /** The length of a piece of a key that must not be printed. */
  private static final int PIECE = 8;

  private static final String KEY = key();

  /** 32 different bytes, so that no piece of the key is found in the output by chance. */
  private static String key() {
    byte[] bytes = new byte[32];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) (i * 37 + 11);
    }
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static Map<String, Object> keysAt(String... names) {
    Map<String, Object> values = new HashMap<>();
    Arrays.stream(names).forEach(name -> values.put(name, KEY));
    return values;
  }

  /** Starts an application that must fail, and gives its failure with every cause, as text. */
  private static String startWithProperties(String... names) {
    return start(new MapPropertySource("test", keysAt(names)));
  }

  private static String startWithVariables(String... names) {
    return start(
        new SystemEnvironmentPropertySource(
            "test-" + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, keysAt(names)));
  }

  private static String start(MapPropertySource source) {
    SpringApplicationBuilder application =
        new SpringApplicationBuilder(ClewEngineAutoConfiguration.class)
            .web(WebApplicationType.NONE)
            .initializers(
                context -> context.getEnvironment().getPropertySources().addFirst(source));
    Throwable failure = catchThrowable(application::run);
    assertThat(failure).isNotNull();
    StringWriter text = new StringWriter();
    failure.printStackTrace(new PrintWriter(text, true));
    return text.toString();
  }

  private static void assertNoKeyIn(String text) {
    for (int i = 0; i + PIECE <= KEY.length(); i++) {
      assertThat(text).doesNotContain(KEY.substring(i, i + PIECE));
    }
  }

  private static void assertGapReported(CapturedOutput output, String failure) {
    assertThat(output)
        .contains("APPLICATION FAILED TO START")
        .contains("clew.encryption.previous-keys")
        .contains("The indexes must run from 0 without a gap");
    assertNoKeyIn(output.getAll());
    assertNoKeyIn(failure);
  }

  @Test
  void a_gap_in_the_previous_keys_is_named_without_a_key(CapturedOutput output) {
    String failure =
        startWithProperties(
            "clew.encryption.active-key",
            "clew.encryption.previous-keys[0]",
            "clew.encryption.previous-keys[2]");

    assertGapReported(output, failure);
    assertThat(output).contains("clew.encryption.previous-keys[2]");
  }

  @Test
  void previous_keys_that_do_not_start_at_zero_are_a_gap(CapturedOutput output) {
    String failure =
        startWithProperties("clew.encryption.active-key", "clew.encryption.previous-keys[1]");

    assertGapReported(output, failure);
  }

  @Test
  void a_gap_in_the_environment_variables_is_named_without_a_key(CapturedOutput output) {
    String failure =
        startWithVariables(
            "CLEW_ENCRYPTION_ACTIVEKEY",
            "CLEW_ENCRYPTION_PREVIOUSKEYS_0",
            "CLEW_ENCRYPTION_PREVIOUSKEYS_2");

    assertGapReported(output, failure);
    assertThat(output).contains("CLEW_ENCRYPTION_PREVIOUSKEYS_2");
  }

  @ParameterizedTest
  @ValueSource(strings = {"clew.encryption", "clew.encryption.previous-keys[0].old"})
  void a_key_at_a_wrong_name_is_not_printed(String name, CapturedOutput output) {
    String failure = startWithProperties(name);

    assertThat(output).contains("APPLICATION FAILED TO START").contains("clew.encryption");
    assertNoKeyIn(output.getAll());
    assertNoKeyIn(failure);
  }

  @ParameterizedTest
  @ValueSource(strings = {"clew.encryption.active-key[0]", "clew.encryption.active-key.current"})
  void an_active_key_that_is_a_list_or_a_map_fails(String name, CapturedOutput output) {
    String failure = startWithProperties(name);

    assertThat(failure)
        .contains("clew.encryption.active-key: must be one key, not a list or a map");
    assertNoKeyIn(output.getAll());
    assertNoKeyIn(failure);
  }

  @Test
  void another_bind_failure_is_left_to_spring_boot(CapturedOutput output) {
    String failure = start(new MapPropertySource("test", Map.of("clew.replay.token-ttl", "soon")));

    assertThat(failure).contains("clew.replay.token-ttl");
    assertThat(output).contains("Value: \"soon\"");
  }
}
