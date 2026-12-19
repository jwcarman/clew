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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.task.TaskFixtures.T0;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** How a task carries its caller's identity in its attributes, and how the runner reads it back. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskIdentityTest {

  private static final JsonMapper WIRE = JsonMapper.builder().build();
  private static final ClewIdentity CALLER =
      new ClewIdentity(
          "https://kc/realms/a",
          "u\"1\",[x]",
          Map.of(
              "email",
              "u@x",
              "level",
              3L,
              "big",
              5_000_000_000L,
              "score",
              0.5,
              "admin",
              true,
              "groups",
              List.of("a", "b")));
  private static final ClewIdentity BOB = new ClewIdentity(null, "bob", Map.of());

  private static TaskRequest request(String owner, ObjectNode attributes) {
    return new TaskRequest(
        "job", null, null, owner, attributes, TakeoverPolicy.RESUME, T0, Duration.ofHours(1));
  }

  private static TaskRequest request(ClewIdentity identity) {
    return request(identity.key(), TaskIdentity.attributes(identity, WIRE));
  }

  private static ObjectNode object(String json) {
    return (ObjectNode) WIRE.readTree(json);
  }

  @Nested
  class Writing {

    @Test
    void an_anonymous_caller_leaves_the_attributes_empty() {
      assertThat(TaskIdentity.attributes(ClewIdentity.ANONYMOUS, WIRE)).isEmpty();
    }

    @Test
    void the_identity_sits_under_one_key_with_issuer_subject_and_claims() {
      ObjectNode attributes = TaskIdentity.attributes(CALLER, WIRE);

      assertThat(attributes.propertyNames()).containsExactly("identity");
      assertThat(WIRE.writeValueAsString(attributes.get("identity")))
          .isEqualTo(
              ("{\"issuer\":\"https://kc/realms/a\",\"subject\":\"u\\\"1\\\",[x]\","
                  + "\"claims\":{\"admin\":true,\"big\":5000000000,\"email\":\"u@x\","
                  + "\"groups\":[\"a\",\"b\"],\"level\":3,\"score\":0.5}}"));
    }

    @Test
    void an_issuerless_identity_has_a_null_issuer() {
      assertThat(TaskIdentity.attributes(BOB, WIRE))
          .isEqualTo(
              WIRE.readTree("{\"identity\":{\"issuer\":null,\"subject\":\"bob\",\"claims\":{}}}"));
    }

    @Test
    void the_claims_are_written_in_key_order() {
      ObjectNode claims = (ObjectNode) TaskIdentity.attributes(CALLER, WIRE).get("identity");

      assertThat(claims.get("claims").propertyNames())
          .containsExactly("admin", "big", "email", "groups", "level", "score");
    }

    @Test
    void numbers_are_written_as_longs_and_doubles() {
      ClewIdentity caller =
          new ClewIdentity(null, "bob", Map.of("small", 7, "fraction", 1.5f, "exact", 2.25));

      ObjectNode claims = (ObjectNode) TaskIdentity.attributes(caller, WIRE).get("identity");

      assertThat(claims.get("claims").get("small").isLong()).isTrue();
      assertThat(claims.get("claims").get("fraction").isDouble()).isTrue();
      assertThat(claims.get("claims").get("exact").isDouble()).isTrue();
    }

    @Test
    void a_big_integer_and_a_whole_double_keep_their_kinds() {
      BigInteger huge = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
      ClewIdentity caller = new ClewIdentity(null, "bob", Map.of("huge", huge, "whole", 2.0));

      ObjectNode claims = (ObjectNode) TaskIdentity.attributes(caller, WIRE).get("identity");

      assertThat(claims.get("claims").get("huge").isBigInteger()).isTrue();
      assertThat(claims.get("claims").get("huge").bigIntegerValue()).isEqualTo(huge);
      assertThat(claims.get("claims").get("whole").isDouble()).isTrue();
      assertThat(TaskIdentity.of(request(caller)).claims())
          .containsEntry("huge", huge)
          .containsEntry("whole", 2.0d);
    }
  }

  @Nested
  class Reading {

    @Test
    void an_anonymous_task_is_anonymous() {
      assertThat(TaskIdentity.of(request(ClewIdentity.ANONYMOUS))).isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void issuer_subject_and_claims_come_back() {
      assertThat(TaskIdentity.of(request(CALLER))).isEqualTo(CALLER);
    }

    @Test
    void an_issuerless_identity_comes_back() {
      assertThat(TaskIdentity.of(request(BOB))).isEqualTo(BOB);
    }

    @Test
    void a_missing_issuer_or_claims_reads_as_none() {
      ObjectNode attributes = object("{\"identity\":{\"subject\":\"bob\"}}");

      assertThat(TaskIdentity.of(request(BOB.key(), attributes))).isEqualTo(BOB);
    }

    @Test
    void null_claims_are_filtered() {
      ObjectNode attributes =
          object(
              "{\"identity\":{\"issuer\":null,\"subject\":\"bob\","
                  + "\"claims\":{\"email\":\"b@x\",\"phone\":null}}}");

      assertThat(TaskIdentity.of(request(BOB.key(), attributes)).claims())
          .isEqualTo(Map.of("email", "b@x"));
    }

    @Test
    void claims_read_back_with_one_type_per_json_kind() {
      ObjectNode attributes =
          object(
              "{\"identity\":{\"subject\":\"bob\",\"claims\":{\"int\":3,"
                  + "\"long\":5000000000,\"huge\":123456789012345678901234567890,"
                  + "\"fraction\":0.5,\"flag\":false,\"name\":\"b\",\"tags\":[\"x\",\"y\"],"
                  + "\"none\":[],\"whole\":2.0}}}");

      Map<String, Object> claims = TaskIdentity.of(request(BOB.key(), attributes)).claims();

      assertThat(claims).containsEntry("int", 3L);
      assertThat(claims).containsEntry("long", 5_000_000_000L);
      assertThat(claims).containsEntry("huge", new BigInteger("123456789012345678901234567890"));
      assertThat(claims).containsEntry("fraction", 0.5);
      assertThat(claims).containsEntry("flag", false);
      assertThat(claims).containsEntry("name", "b");
      assertThat(claims).containsEntry("tags", List.of("x", "y"));
      assertThat(claims).containsEntry("none", List.of());
      assertThat(claims).containsEntry("whole", 2.0d);
    }

    @Test
    void a_decimal_node_reads_back_as_a_double() {
      ObjectNode attributes = object("{\"identity\":{\"subject\":\"bob\",\"claims\":{}}}");
      ((ObjectNode) attributes.get("identity").get("claims")).put("ratio", new BigDecimal("0.250"));

      assertThat(TaskIdentity.of(request(BOB.key(), attributes)).claims())
          .isEqualTo(Map.of("ratio", 0.25));
    }

    @Test
    void other_attributes_are_ignored() {
      ObjectNode attributes = TaskIdentity.attributes(BOB, WIRE).put("tenant", "acme");

      assertThat(TaskIdentity.of(request(BOB.key(), attributes))).isEqualTo(BOB);
    }
  }

  @Nested
  class Mismatches {

    @Test
    void a_rebuilt_identity_must_match_the_stored_owner() {
      TaskRequest request = request(BOB.key(), TaskIdentity.attributes(CALLER, WIRE));

      assertThatThrownBy(() -> TaskIdentity.of(request))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The task's identity does not match its owner");
    }

    @Test
    void an_owner_without_an_identity_is_refused() {
      TaskRequest request = request(BOB.key(), WIRE.createObjectNode());

      assertThatThrownBy(() -> TaskIdentity.of(request))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The task's identity does not match its owner");
    }

    @Test
    void an_identity_without_an_owner_is_refused() {
      TaskRequest request = request(null, TaskIdentity.attributes(BOB, WIRE));

      assertThatThrownBy(() -> TaskIdentity.of(request))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The task's identity does not match its owner");
    }

    @Test
    void an_owner_spelled_differently_from_the_key_is_refused() {
      TaskRequest request = request("[null, \"bob\"]", TaskIdentity.attributes(BOB, WIRE));

      assertThatThrownBy(() -> TaskIdentity.of(request))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The task's identity does not match its owner");
    }
  }

  @Nested
  class Malformed_attributes {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "{\"identity\":null}",
          "{\"identity\":\"bob\"}",
          "{\"identity\":[]}",
          "{\"identity\":{}}",
          "{\"identity\":{\"subject\":null}}",
          "{\"identity\":{\"subject\":7}}",
          "{\"identity\":{\"subject\":\" \"}}",
          "{\"identity\":{\"subject\":\"bob\",\"issuer\":\"\"}}",
          "{\"identity\":{\"subject\":\"bob\",\"issuer\":7}}",
          "{\"identity\":{\"subject\":\"bob\",\"claims\":[]}}",
          "{\"identity\":{\"subject\":\"bob\",\"claims\":\"x\"}}",
          "{\"identity\":{\"subject\":\"bob\",\"claims\":{\"mixed\":[1,\"a\"]}}}",
          "{\"identity\":{\"subject\":\"bob\",\"claims\":{\"nested\":{\"k\":\"v\"}}}}",
          "{\"identity\":{\"subject\":\"bob\",\"claims\":{\"huge\":1e400}}}"
        })
    void are_refused(String attributes) {
      TaskRequest request = request(BOB.key(), object(attributes));

      assertThatThrownBy(() -> TaskIdentity.of(request))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The task's identity attributes are malformed");
    }
  }
}
