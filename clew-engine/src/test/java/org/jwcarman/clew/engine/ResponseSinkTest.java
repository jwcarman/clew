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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResponseSinkTest {

  /** A sink that implements only the two required methods. */
  private static final class Minimal implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // Not needed: the test asks only for the default.
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // Not needed: the test asks only for the default.
    }
  }

  @Test
  void a_transport_that_never_cancels_reports_no_cancel_by_default() {
    assertThat(new Minimal().cancelRequested()).isFalse();
  }

  @Test
  void a_transport_that_limits_no_request_need_not_implement_keep_open() {
    Minimal sink = new Minimal();

    assertThatCode(sink::keepOpen).doesNotThrowAnyException();
  }
}
