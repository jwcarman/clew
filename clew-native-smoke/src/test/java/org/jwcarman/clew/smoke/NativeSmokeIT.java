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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The smoke scenarios against a running native image, which {@code native-smoke.sh} starts. It
 * passes the MCP endpoint ({@code clew.smoke.url}), the PKCS#8 PEM private key whose public half
 * the image trusts ({@code clew.smoke.private-key}), the image's log ({@code clew.smoke.log}) and
 * the task store it was built for ({@code clew.smoke.store}).
 */
@EnabledIfSystemProperty(named = "clew.smoke.url", matches = ".+")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NativeSmokeIT {

  private static final String STDIO_OFF = "so the stdio transport is off";

  private static SmokeScenarios scenarios() {
    return new SmokeScenarios(
        URI.create(System.getProperty("clew.smoke.url")),
        SmokeScenarios.signer(privateKey(Path.of(System.getProperty("clew.smoke.private-key")))),
        System.getProperty("clew.smoke.store"));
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

  @Nested
  class Transports {

    /** In a {@code @SpringBootTest} context the guard is off, so only the binary shows this. */
    @Test
    void both_starters_serve_http_and_log_stdio_off_once() throws IOException {
      String log =
          Files.readString(Path.of(System.getProperty("clew.smoke.log")), StandardCharsets.UTF_8);

      assertThat(log.lines().filter(line -> line.contains(STDIO_OFF)))
          .as(log)
          .hasSize(1)
          .allSatisfy(line -> assertThat(line).contains("INFO"));
    }
  }

  /** Reads a PKCS#8 PEM private key, as {@code openssl genpkey} writes one. */
  private static RSAPrivateKey privateKey(Path pem) {
    try {
      String base64 =
          Files.readString(pem, StandardCharsets.US_ASCII)
              .replace("-----BEGIN PRIVATE KEY-----", "")
              .replace("-----END PRIVATE KEY-----", "")
              .replaceAll("\\s", "");
      return (RSAPrivateKey)
          KeyFactory.getInstance("RSA")
              .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot read the private key " + pem, e);
    }
  }
}
