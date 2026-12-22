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
 * generated here with the JDK, as is the encryption key; the public key goes to a temporary file
 * that {@code CLEW_SMOKE_PUBLIC_KEY} names.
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
    registry.add("clew.encryption.active-key", () -> encoded);
  }

  @LocalServerPort private int port;

  private SmokeScenarios scenarios() {
    return new SmokeScenarios(
        URI.create("http://127.0.0.1:" + port + "/mcp"),
        SmokeScenarios.signer((RSAPrivateKey) KEY.getPrivate()));
  }

  @Nested
  class Tools {

    @Test
    void tools_list_has_generated_schemas() {
      scenarios().assertToolsListHasGeneratedSchemas();
    }

    @Test
    void annotation_keywords_validate_and_appear_in_the_schema() {
      scenarios().assertAnnotationKeywordsValidateAndAppearInTheSchema();
    }

    @Test
    void a_translated_error_carries_its_data() {
      scenarios().assertATranslatedErrorCarriesItsData();
    }

    @Test
    void an_inherited_generic_tool_binds() {
      scenarios().assertAnInheritedGenericToolBinds();
    }

    @Test
    void a_template_prompt_renders() {
      scenarios().assertATemplatePromptRenders();
    }
  }

  @Nested
  class Tasks_and_elicitation {

    @Test
    void a_task_with_steps_completes() {
      scenarios().assertATaskWithStepsCompletes();
    }

    @Test
    void an_elicitation_round_trips() {
      scenarios().assertAnElicitationRoundTrips();
    }

    @Test
    void an_invalid_elicitation_answer_is_refused() {
      scenarios().assertAnInvalidElicitationAnswerIsRefused();
    }
  }

  @Nested
  class Actuator {

    @Test
    void a_call_records_an_observation_metric() {
      scenarios().assertACallRecordsAnObservationMetric();
    }

    @Test
    void a_call_is_audited() {
      scenarios().assertACallIsAudited();
    }
  }

  @Nested
  class Security {

    @Test
    void unauthenticated_calls_get_401_with_resource_metadata() {
      scenarios().assertUnauthenticatedCallsGet401WithResourceMetadata();
    }

    @Test
    void a_list_shows_only_what_the_token_permits() {
      scenarios().assertAListShowsOnlyWhatTheTokenPermits();
    }

    @Test
    void a_post_filter_keeps_only_matching_entries() {
      scenarios().assertAPostFilterKeepsOnlyMatchingEntries();
    }

    @Test
    void a_jsr250_tool_is_refused_at_call_time() {
      scenarios().assertAJsr250ToolIsRefusedAtCallTime();
    }

    @Test
    void a_pre_authorize_tool_is_refused_at_call_time() {
      scenarios().assertAPreAuthorizeToolIsRefusedAtCallTime();
    }

    @Test
    void an_interface_methods_guard_refuses_at_call_time() {
      scenarios().assertAnInterfaceMethodsGuardRefusesAtCallTime();
    }

    @Test
    void a_super_interface_methods_guard_refuses_at_call_time() {
      scenarios().assertASuperInterfaceMethodsGuardRefusesAtCallTime();
    }

    @Test
    void an_inherited_super_interface_guard_refuses_at_call_time() {
      scenarios().assertAnInheritedSuperInterfaceGuardRefusesAtCallTime();
    }

    @Test
    void a_superclass_methods_guard_refuses_at_call_time() {
      scenarios().assertASuperclassMethodsGuardRefusesAtCallTime();
    }

    @Test
    void a_class_level_guard_refuses_at_call_time() {
      scenarios().assertAClassLevelGuardRefusesAtCallTime();
    }

    @Test
    void a_superclass_class_level_guard_refuses_at_call_time() {
      scenarios().assertASuperclassClassLevelGuardRefusesAtCallTime();
    }

    @Test
    void a_meta_annotation_guard_refuses_at_call_time() {
      scenarios().assertAMetaAnnotationGuardRefusesAtCallTime();
    }

    @Test
    void a_bean_reference_is_evaluated() {
      scenarios().assertABeanReferenceIsEvaluated();
    }

    @Test
    void an_argument_dependent_check_refuses_another_signer() {
      scenarios().assertAnArgumentDependentCheckRefusesAnotherSigner();
    }

    @Test
    void post_authorize_reads_the_returned_value() {
      scenarios().assertPostAuthorizeReadsTheReturnedValue();
    }

    @Test
    void a_task_run_rebuilds_the_jwt_caller() {
      scenarios().assertATaskRunRebuildsTheJwtCaller();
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
