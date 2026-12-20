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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The smoke scenarios against the app on the JVM, with the in-memory task store. The key pair is
 * generated here with the JDK, as is the replay key; the public key goes to a temporary file that
 * {@code CLEW_SMOKE_PUBLIC_KEY} names.
 */
@SpringBootTest(
    classes = SmokeApp.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"server.address=127.0.0.1", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JvmSmokeIT {

  private static final KeyPair KEY = generate();

  @DynamicPropertySource
  static void keys(DynamicPropertyRegistry registry) {
    Path file = writePublicKey();
    registry.add("CLEW_SMOKE_PUBLIC_KEY", () -> file.toUri().toString());
    byte[] replayKey = new byte[32];
    new SecureRandom().nextBytes(replayKey);
    String encoded = Base64.getEncoder().encodeToString(replayKey);
    registry.add("clew.replay.active-key", () -> encoded);
  }

  @LocalServerPort private int port;

  private SmokeScenarios scenarios() {
    return new SmokeScenarios(
        URI.create("http://127.0.0.1:" + port + "/mcp"),
        SmokeScenarios.signer((RSAPrivateKey) KEY.getPrivate()),
        "memory");
  }

  @Nested
  class Tools {

    @Test
    void tools_list_has_generated_schemas() {
      scenarios().tools_list_has_generated_schemas();
    }

    @Test
    void annotation_keywords_validate_and_appear_in_the_schema() {
      scenarios().annotation_keywords_validate_and_appear_in_the_schema();
    }

    @Test
    void a_translated_error_carries_its_data() {
      scenarios().a_translated_error_carries_its_data();
    }

    @Test
    void an_inherited_generic_tool_binds() {
      scenarios().an_inherited_generic_tool_binds();
    }

    @Test
    void a_template_prompt_renders() {
      scenarios().a_template_prompt_renders();
    }
  }

  @Nested
  class Tasks_and_elicitation {

    @Test
    void a_task_with_steps_completes() {
      scenarios().a_task_with_steps_completes();
    }

    @Test
    void an_elicitation_round_trips() {
      scenarios().an_elicitation_round_trips();
    }

    @Test
    void an_invalid_elicitation_answer_is_refused() {
      scenarios().an_invalid_elicitation_answer_is_refused();
    }
  }

  @Nested
  class Actuator {

    @Test
    void health_reports_the_store() {
      scenarios().health_reports_the_store();
    }

    @Test
    void info_has_clew_counts() {
      scenarios().info_has_clew_counts();
    }

    @Test
    void a_call_records_an_observation_metric() {
      scenarios().a_call_records_an_observation_metric();
    }

    @Test
    void a_call_is_audited() {
      scenarios().a_call_is_audited();
    }
  }

  @Nested
  class Security {

    @Test
    void unauthenticated_calls_get_401_with_resource_metadata() {
      scenarios().unauthenticated_calls_get_401_with_resource_metadata();
    }

    @Test
    void a_list_shows_only_what_the_token_permits() {
      scenarios().a_list_shows_only_what_the_token_permits();
    }

    @Test
    void a_jsr250_tool_is_refused_at_call_time() {
      scenarios().a_jsr250_tool_is_refused_at_call_time();
    }

    @Test
    void a_pre_authorize_tool_is_refused_at_call_time() {
      scenarios().a_pre_authorize_tool_is_refused_at_call_time();
    }

    @Test
    void an_interface_methods_guard_refuses_at_call_time() {
      scenarios().an_interface_methods_guard_refuses_at_call_time();
    }

    @Test
    void a_super_interface_methods_guard_refuses_at_call_time() {
      scenarios().a_super_interface_methods_guard_refuses_at_call_time();
    }

    @Test
    void a_superclass_methods_guard_refuses_at_call_time() {
      scenarios().a_superclass_methods_guard_refuses_at_call_time();
    }

    @Test
    void a_class_level_guard_refuses_at_call_time() {
      scenarios().a_class_level_guard_refuses_at_call_time();
    }

    @Test
    void a_superclass_class_level_guard_refuses_at_call_time() {
      scenarios().a_superclass_class_level_guard_refuses_at_call_time();
    }

    @Test
    void a_meta_annotation_guard_refuses_at_call_time() {
      scenarios().a_meta_annotation_guard_refuses_at_call_time();
    }

    @Test
    void a_bean_reference_is_evaluated() {
      scenarios().a_bean_reference_is_evaluated();
    }

    @Test
    void an_argument_dependent_check_refuses_another_signer() {
      scenarios().an_argument_dependent_check_refuses_another_signer();
    }

    @Test
    void post_authorize_reads_the_returned_value() {
      scenarios().post_authorize_reads_the_returned_value();
    }

    @Test
    void a_task_run_rebuilds_the_jwt_caller() {
      scenarios().a_task_run_rebuilds_the_jwt_caller();
    }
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

  /** Writes the public key as an X.509 PEM file, the form Spring's public-key-location reads. */
  private static Path writePublicKey() {
    try {
      String pem =
          "-----BEGIN PUBLIC KEY-----\n"
              + Base64.getMimeEncoder(64, new byte[] {'\n'})
                  .encodeToString(KEY.getPublic().getEncoded())
              + "\n-----END PUBLIC KEY-----\n";
      Path file = Files.createTempFile("clew-smoke", ".pem");
      file.toFile().deleteOnExit();
      return Files.writeString(file, pem, StandardCharsets.US_ASCII);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
