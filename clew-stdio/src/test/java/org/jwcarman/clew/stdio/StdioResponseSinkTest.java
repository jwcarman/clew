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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicBoolean;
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
  private final AtomicBoolean cancelled = new AtomicBoolean();
  private final StdioResponseSink sink =
      new StdioResponseSink(new LineWriter(out, WIRE), new JsonRpcCodec(WIRE), cancelled);

  @Test
  void nothing_may_follow_the_response() {
    sink.respond(RESULT);

    assertThatThrownBy(() -> sink.respond(RESULT)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> sink.notify(NOTIFICATION)).isInstanceOf(IllegalStateException.class);
    assertThat(out.lines()).hasSize(1);
  }

  @Test
  void a_cancelled_request_writes_nothing_but_counts_as_answered() {
    cancelled.set(true);

    sink.notify(NOTIFICATION);
    sink.respond(RESULT);

    assertThat(sink.cancelRequested()).isTrue();
    assertThat(sink.responded()).isTrue();
    assertThat(out.lines()).isEmpty();
  }
}
