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
package org.jwcarman.clew.engine.observe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.task.TaskIds;
import org.slf4j.MDC;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewMdcTest {

  private static final List<String> CLEW_KEYS =
      List.of(
          ClewMdc.METHOD, ClewMdc.REQUEST_ID, ClewMdc.TOOL, ClewMdc.EXECUTION_ID, ClewMdc.TASK_ID);

  private ObservedServer server;

  @BeforeEach
  void start_server() {
    MDC.clear();
    // The MDC does not depend on a registry: no observation is made.
    server = new ObservedServer(ClewObservations.NOOP);
  }

  @AfterEach
  void stop_server() throws InterruptedException {
    server.close();
    MDC.clear();
  }

  private RequestContext client() {
    return server.client(ObservedServer.PLAIN);
  }

  private static void assertNoClewKeys() {
    assertThat(CLEW_KEYS).allSatisfy(key -> assertThat(MDC.get(key)).as(key).isNull());
  }

  @Nested
  class Requests {

    @Test
    void mdc_is_set_while_the_handler_runs() {
      server.result("tools/call", "{\"name\":\"mdc\"}", client());

      Map<String, String> seen = server.seen.mdc.getFirst();
      assertThat(seen)
          .containsEntry("mcp.tool", "mdc")
          .containsEntry("mcp.method", "tools/call")
          .containsEntry("mcp.request.id", "7")
          .containsKey("mcp.execution.id")
          .doesNotContainKey("mcp.task.id");
      assertNoClewKeys();
    }

    @Test
    void a_stdio_request_gets_the_same_keys() {
      server.result("tools/call", "{\"name\":\"mdc\"}", client().withoutHeaders());

      assertThat(server.seen.mdc.getFirst())
          .containsEntry("mcp.tool", "mdc")
          .containsEntry("mcp.method", "tools/call")
          .containsEntry("mcp.request.id", "7");
      assertNoClewKeys();
    }

    @Test
    void previous_mdc_values_are_restored() {
      MDC.put("traceId", "t1");
      MDC.put("mcp.method", "outer");

      server.result("tools/call", "{\"name\":\"mdc\"}", client());

      assertThat(server.seen.mdc.getFirst())
          .containsEntry("traceId", "t1")
          .containsEntry("mcp.method", "tools/call");
      assertThat(MDC.get("traceId")).isEqualTo("t1");
      assertThat(MDC.get("mcp.method")).isEqualTo("outer");
      assertThat(MDC.get("mcp.tool")).isNull();
      assertThat(MDC.get("mcp.execution.id")).isNull();
    }

    @Test
    void mdc_is_restored_when_the_handler_throws() {
      MDC.put("mcp.method", "outer");

      JsonRpcError error = (JsonRpcError) server.send("test/boom", "{}", client());

      assertThat(error.code()).isEqualTo(-32603);
      assertThat(MDC.get("mcp.method")).isEqualTo("outer");
      assertThat(MDC.get("mcp.request.id")).isNull();
    }

    @Test
    void mdc_is_restored_when_an_error_escapes() {
      server.methods.register(
          "test/error",
          (params, ctx, sink) -> {
            throw new StackOverflowError("deep");
          });

      assertThatThrownBy(() ->
              server.engine.handle(
                  new JsonRpcRequest(
                      server.json.getNodeFactory().numberNode(1), "test/error", null),
                  client(),
                  new RecordingSink()))
          .isInstanceOf(StackOverflowError.class);

      assertNoClewKeys();
    }

    @Test
    void no_key_leaks_between_requests_on_a_reused_thread() {
      List<Map<String, String>> peeks = new CopyOnWriteArrayList<>();
      server.methods.register(
          "test/peek",
          (params, ctx, sink) -> {
            peeks.add(ObservedServer.copyOfMdc());
            return server.json.createObjectNode();
          });

      server.result("tools/call", "{\"name\":\"mdc\"}", client());
      server.result("test/peek", "{}", client());

      assertThat(server.seen.mdc.getFirst()).containsKeys("mcp.tool", "mcp.execution.id");
      assertThat(peeks.getFirst())
          .containsEntry("mcp.method", "test/peek")
          .doesNotContainKeys("mcp.tool", "mcp.execution.id", "mcp.task.id");
      assertNoClewKeys();
    }

    @Test
    void an_unknown_method_is_other() {
      List<Map<String, String>> seen = new CopyOnWriteArrayList<>();
      server.engine.handle(
          new JsonRpcRequest(server.json.getNodeFactory().stringNode("r\n1"), "made/up", null),
          client(),
          new ResponseSink() {
            @Override
            public void notify(JsonRpcNotification n) {
              throw new UnsupportedOperationException("notify");
            }

            @Override
            public void respond(JsonRpcResponse r) {
              seen.add(ObservedServer.copyOfMdc());
            }
          });

      assertThat(seen.getFirst())
          .containsEntry("mcp.method", "_OTHER")
          .containsEntry("mcp.request.id", "r1");
      assertNoClewKeys();
    }
  }

  @Nested
  class Tasks {

    @Test
    void a_task_round_sets_the_task_keys_on_its_own_thread() throws InterruptedException {
      String taskId =
          server
              .result("tools/call", "{\"name\":\"survey\"}", server.client(ObservedServer.TASKS))
              .get("taskId")
              .asString();
      server.awaitTasks();

      Map<String, String> seen = server.seen.mdc.getFirst();
      assertThat(seen)
          .containsEntry("mcp.tool", "survey")
          .containsEntry("mcp.task.id", TaskIds.shortId(taskId))
          .containsEntry("mcp.execution.id", server.store.get(taskId).orElseThrow().executionId())
          .doesNotContainKeys("mcp.method", "mcp.request.id");
      assertNoClewKeys();
    }
  }

  @Nested
  class Scopes {

    @Test
    void with_sets_and_puts_back_each_key() {
      MDC.put("a", "before");
      Map<String, String> values = new HashMap<>();
      values.put("a", "during");
      values.put("b", "new");
      values.put("c", null);
      MDC.put("c", "kept");

      try (ClewMdc.Scope _ = ClewMdc.with(values)) {
        assertThat(MDC.get("a")).isEqualTo("during");
        assertThat(MDC.get("b")).isEqualTo("new");
        assertThat(MDC.get("c")).isNull();
      }

      assertThat(MDC.get("a")).isEqualTo("before");
      assertThat(MDC.get("b")).isNull();
      assertThat(MDC.get("c")).isEqualTo("kept");
    }
  }
}
