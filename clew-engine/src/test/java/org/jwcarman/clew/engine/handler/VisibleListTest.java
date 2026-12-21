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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class VisibleListTest {

  private static final HandlerGate NOBODY =
      new HandlerGate() {
        @Override
        public boolean permits(ClewIdentity caller) {
          return false;
        }

        @Override
        public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
          return proceed.get();
        }
      };

  private final JsonMapper json = JsonMapper.builder().build();
  private final JsonNode prebuilt = json.readTree("{\"tools\":[]}");
  private final MethodHandler handler = VisibleList.handler(prebuilt, "tools", List.of());
  private final RequestContext ctx = RequestContext.of(null);
  private final RecordingSink sink = new RecordingSink();

  @Nested
  class A_cursor {

    @Test
    void a_cursor_is_refused_with_invalid_params() {
      JsonNode params = json.readTree("{\"cursor\":\"next\"}");

      assertThatThrownBy(() -> handler.handle(params, ctx, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid cursor");
    }

    @Test
    void params_without_a_cursor_are_accepted_and_get_the_prebuilt_node_as_it_is() {
      JsonNode params = json.readTree("{\"_meta\":{}}");

      assertThat(handler.handle(params, ctx, sink)).isSameAs(prebuilt);
    }

    @Test
    void absent_params_are_accepted() {
      assertThat(handler.handle(null, ctx, sink)).isSameAs(prebuilt);
    }
  }

  private static final String UI_CAPABILITIES =
      "{\"extensions\":{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[\"text/html;profile=mcp-app\"]}}}";

  private final JsonNode three = json.readTree("{\"tools\":[\"a\",\"b\",\"c\"],\"ttlMs\":0}");

  private RequestContext withCapabilities(String capabilities) {
    return RequestContext.of(
        new RequestMeta(ProtocolVersion.CURRENT, (ObjectNode) json.readTree(capabilities), null));
  }

  @Nested
  class Entries {

    @Test
    void open_entries_keep_the_fast_path() {
      MethodHandler open =
          VisibleList.handler(three, "tools", List.of(VisibleList.Entry.open(false)));

      assertThat(open.handle(null, ctx, sink)).isSameAs(three);
    }

    @Test
    void an_apps_only_entry_is_hidden_from_a_request_without_meta() {
      MethodHandler filtered =
          VisibleList.handler(
              three,
              "tools",
              List.of(
                  VisibleList.Entry.open(false),
                  VisibleList.Entry.open(true),
                  VisibleList.Entry.open(false)));

      JsonNode result = filtered.handle(null, ctx, sink);

      assertThat(result.get("tools").toString()).isEqualTo("[\"a\",\"c\"]");
      assertThat(result.get("ttlMs").asInt()).isZero();
    }

    @Test
    void an_apps_only_entry_is_hidden_from_a_client_without_the_extension() {
      MethodHandler filtered =
          VisibleList.handler(three, "tools", List.of(VisibleList.Entry.open(true)));

      assertThat(filtered.handle(null, withCapabilities("{}"), sink).get("tools").toString())
          .isEqualTo("[]");
    }

    @Test
    void an_apps_only_entry_is_shown_to_a_client_with_the_extension() {
      MethodHandler filtered =
          VisibleList.handler(
              three,
              "tools",
              List.of(
                  VisibleList.Entry.open(false),
                  VisibleList.Entry.open(true),
                  VisibleList.Entry.open(false)));

      assertThat(
              filtered
                  .handle(null, withCapabilities(UI_CAPABILITIES), sink)
                  .get("tools")
                  .toString())
          .isEqualTo("[\"a\",\"b\",\"c\"]");
    }

    @Test
    void an_entry_hidden_by_its_gate_stays_hidden_from_a_client_with_the_extension() {
      HandlerInvoker nobody =
          new HandlerInvoker(
                  HandlerMethod.of(
                      method("hello"), Handlers.class, "Tool method", AnnotationText.VERBATIM),
                  new Handlers(),
                  json)
              .withGate(NOBODY);
      MethodHandler filtered =
          VisibleList.handler(
              three,
              "tools",
              List.of(
                  VisibleList.Entry.open(false),
                  VisibleList.Entry.of(nobody),
                  VisibleList.Entry.open(true)));

      assertThat(
              filtered
                  .handle(null, withCapabilities(UI_CAPABILITIES), sink)
                  .get("tools")
                  .toString())
          .isEqualTo("[\"a\",\"c\"]");
    }

    @Test
    void a_cursor_is_still_refused_when_entries_are_apps_only() {
      MethodHandler filtered =
          VisibleList.handler(three, "tools", List.of(VisibleList.Entry.open(true)));
      JsonNode params = json.readTree("{\"cursor\":\"next\"}");

      assertThatThrownBy(() -> filtered.handle(params, ctx, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid cursor");
    }
  }

  public static class Handlers {
    public String hello() {
      return "hello";
    }
  }

  private static Method method(String name) {
    return Arrays.stream(Handlers.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
