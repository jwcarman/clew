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
package org.jwcarman.clew.engine.jsonrpc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InternalError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.MethodNotFound;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ParseError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ProtocolError;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewExceptionTest {

  @Nested
  class When_using_standard_codes {

    @Test
    void parse_error_has_code_minus_32700() {
      assertThat(new ParseError("m").code()).isEqualTo(ErrorCodes.PARSE_ERROR).isEqualTo(-32700);
    }

    @Test
    void invalid_request_has_code_minus_32600() {
      assertThat(new InvalidRequest("m").code()).isEqualTo(-32600);
    }

    @Test
    void method_not_found_has_code_minus_32601() {
      assertThat(new MethodNotFound("m").code()).isEqualTo(-32601);
    }

    @Test
    void invalid_params_has_code_minus_32602() {
      assertThat(new InvalidParams("m").code()).isEqualTo(-32602);
    }

    @Test
    void internal_error_has_code_minus_32603() {
      assertThat(new InternalError("m").code()).isEqualTo(-32603);
    }

    @Test
    void carries_message_and_null_data_by_default() {
      var e = new InvalidParams("bad");

      assertThat(e.getMessage()).isEqualTo("bad");
      assertThat(e.data()).isNull();
    }

    @Test
    void carries_data_when_given() {
      var data = JsonMapper.builder().build().readTree("{\"field\":\"x\"}");

      var e = new InvalidParams("bad", data);

      assertThat(e.data()).isEqualTo(data);
    }
  }

  @Nested
  class When_using_protocol_errors {

    @Test
    void carries_the_given_code() {
      var e = new ProtocolError(ErrorCodes.HEADER_MISMATCH, "mismatch");

      assertThat(e.code()).isEqualTo(-32020);
      assertThat(e.getMessage()).isEqualTo("mismatch");
    }
  }

  @Nested
  class When_checking_error_codes {

    @Test
    void mcp_codes_match_schema_ts() {
      assertThat(-32020).isEqualTo(ErrorCodes.HEADER_MISMATCH);
      assertThat(-32021).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
      assertThat(-32022).isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
    }
  }
}
