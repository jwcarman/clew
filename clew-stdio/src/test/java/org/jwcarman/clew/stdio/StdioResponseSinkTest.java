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
package org.jwcarman.clew.stdio;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.IntNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioResponseSinkTest {

  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();
  private static final JsonRpcResult RESULT =
      new JsonRpcResult(IntNode.valueOf(1), WIRE.createObjectNode());
  private static final JsonRpcNotification NOTIFICATION =
      new JsonRpcNotification("notifications/progress", null);

  private final CollectedOutput out = new CollectedOutput();
  private final RunningRequest request =
      new RunningRequest(IntNode.valueOf(1), Thread.ofVirtual().unstarted(() -> {}));
  private final StdioResponseSink sink =
      new StdioResponseSink(new LineWriter(out, WIRE), new JsonRpcCodec(WIRE), request);

  @Test
  void each_notification_and_the_response_is_a_line() {
    sink.notify(NOTIFICATION);
    sink.respond(RESULT);

    assertThat(out.lines()).hasSize(2);
  }

  @Test
  void a_cancelled_request_writes_nothing() {
    request.cancel();

    sink.notify(NOTIFICATION);
    sink.respond(RESULT);

    assertThat(sink.cancelRequested()).isTrue();
    assertThat(out.lines()).isEmpty();
  }

  @Test
  void a_request_is_responded_once_it_has_its_response() {
    assertThat(sink.responded()).isFalse();

    sink.respond(RESULT);

    assertThat(sink.responded()).isTrue();
  }
}
