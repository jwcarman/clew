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
package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewExceptionTranslator;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.api.TranslatedError;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ProtocolErrorTypesTest {

  @Nested
  class ProtocolErrors {

    @ParameterizedTest
    @ValueSource(ints = {-32700, -32600, -32601, -32603, -32020, -32021, -32022})
    void of_rejects_each_reserved_code(int code) {
      assertThatThrownBy(() -> ProtocolError.of(code, "bad"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Integer.toString(code));
    }

    @Test
    void of_accepts_invalid_params_and_an_application_code() {
      assertThat(ProtocolError.of(-32602, "bad").code()).isEqualTo(-32602);
      assertThat(ProtocolError.of(-32000, "bad").code()).isEqualTo(-32000);
      assertThat(ProtocolError.of(42, "bad").code()).isEqualTo(42);
    }

    @Test
    void of_has_no_data() {
      ProtocolError error = ProtocolError.of(-32000, "bad");

      assertThat(error.message()).isEqualTo("bad");
      assertThat(error.data()).isNull();
    }

    @Test
    void rejects_blank_message() {
      assertThatThrownBy(() -> ProtocolError.of(-32000, "  "))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejects_a_null_message() {
      String none = null;

      assertThatThrownBy(() -> ProtocolError.of(-32000, none))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void invalid_params_uses_minus_32602() {
      assertThat(ProtocolError.invalidParams("Unknown city"))
          .isEqualTo(new ProtocolError(-32602, "Unknown city", null));
    }

    @Test
    void resource_not_found_carries_the_uri_as_data() {
      ProtocolError error = ProtocolError.resourceNotFound("test://missing");

      assertThat(error.code()).isEqualTo(-32602);
      assertThat(error.message()).isEqualTo("Resource not found");
      assertThat(error.data()).isEqualTo(Map.of("uri", "test://missing"));
    }

    @Test
    void resource_not_found_rejects_a_null_uri() {
      String none = null;

      assertThatThrownBy(() -> ProtocolError.resourceNotFound(none))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("uri");
    }

    @Test
    void with_data_returns_a_copy() {
      Map<String, Object> data = Map.of("city", "Atlantis");
      ProtocolError plain = ProtocolError.of(-32000, "bad");

      ProtocolError detailed = plain.withData(data);

      assertThat(detailed).isEqualTo(new ProtocolError(-32000, "bad", data));
      assertThat(plain.data()).isNull();
    }

    @Test
    void a_translator_may_return_one() {
      var translator =
          ClewExceptionTranslator.of(
              IllegalStateException.class, e -> ProtocolError.invalidParams(e.getMessage()));

      TranslatedError translated = translator.translate(new IllegalStateException("x"));

      assertThat(translated).isEqualTo(ProtocolError.invalidParams("x"));
    }
  }

  @Nested
  class ProtocolExceptions {

    @Test
    void exception_exposes_its_protocol_error() {
      ProtocolError error = ProtocolError.invalidParams("Unknown city").withData(Map.of("id", 7));

      var e = new ClewProtocolException(error);

      assertThat(e.protocolError()).isEqualTo(error);
      assertThat(e).hasMessage("Unknown city").hasNoCause();
    }

    @Test
    void exception_keeps_its_cause() {
      var cause = new IllegalStateException("inner");

      var e = new ClewProtocolException(ProtocolError.invalidParams("Unknown city"), cause);

      assertThat(e).hasCause(cause);
      assertThat(e.protocolError()).isEqualTo(ProtocolError.invalidParams("Unknown city"));
    }

    @Test
    void a_null_protocol_error_is_rejected() {
      ProtocolError none = null;

      assertThatThrownBy(() -> new ClewProtocolException(none))
          .isInstanceOf(NullPointerException.class);
    }
  }
}
