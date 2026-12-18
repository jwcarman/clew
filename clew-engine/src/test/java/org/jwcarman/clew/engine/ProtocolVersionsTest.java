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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ProtocolVersionsTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  @Nested
  class Is_supported {

    @Test
    void only_the_current_version_is_supported() {
      assertThat(ProtocolVersions.isSupported("2026-07-28")).isTrue();
      assertThat(ProtocolVersions.isSupported("2025-11-25")).isFalse();
      assertThat(ProtocolVersions.isSupported(null)).isFalse();
    }
  }

  @Nested
  class Require_supported {

    @Test
    void accepts_the_current_version() {
      assertThatCode(() -> ProtocolVersions.requireSupported("2026-07-28"))
          .doesNotThrowAnyException();
    }

    @Test
    void rejects_another_version_with_the_spec_error() {
      ObjectNode expected = NODES.objectNode().put("requested", "2025-11-25");
      expected.set("supported", NODES.arrayNode().add("2026-07-28"));

      assertThatThrownBy(() -> ProtocolVersions.requireSupported("2025-11-25"))
          .isInstanceOf(JsonRpcException.ProtocolError.class)
          .hasMessage("Unsupported protocol version: 2025-11-25")
          .satisfies(e -> {
            JsonRpcException clew = (JsonRpcException) e;
            assertThat(clew.code()).isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
            assertThat(clew.data()).isEqualTo(expected);
          });
    }

    @Test
    void echoes_the_requested_version_in_its_message_without_control_characters() {
      assertThatThrownBy(() -> ProtocolVersions.requireSupported("2025\n-11-25\u0007"))
          .isInstanceOf(JsonRpcException.ProtocolError.class)
          .hasMessage("Unsupported protocol version: 2025-11-25");
    }
  }
}
