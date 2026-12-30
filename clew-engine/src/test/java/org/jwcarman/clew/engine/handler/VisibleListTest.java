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
    void params_without_a_cursor_are_accepted_and_get_the_list() {
      JsonNode params = json.readTree("{\"_meta\":{}}");

      assertThat(handler.handle(params, ctx, sink)).hasToString(prebuilt.toString());
    }

    @Test
    void absent_params_are_accepted() {
      assertThat(handler.handle(null, ctx, sink)).hasToString(prebuilt.toString());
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
  class Written_descriptors {

    // Quotes, control characters, separators and characters of two, three and four UTF-8 bytes.
    private final JsonNode odd =
        json.readTree(
            "{\"tools\":[{\"name\":\"a\",\"description\":\"\\\"q\\\" \\\\ \\n\\u0000\\u2028 caf\\u00e9 \\u6f22"
                + " \\ud83d\\ude00\",\"max\":1E+2,\"min\":0.10},{},[1,null]],\"ttlMs\":0,\"_meta\":{\"a\":1}}");
    private final JsonNode answer =
        VisibleList.handler(odd, "tools", List.of(VisibleList.Entry.open(false)))
            .handle(null, ctx, sink);

    @Test
    void they_are_the_same_text_as_the_prebuilt_list() {
      assertThat(answer).hasToString(odd.toString());
    }

    @Test
    void they_are_the_same_bytes_as_the_prebuilt_list() {
      assertThat(json.writeValueAsBytes(answer)).isEqualTo(json.writeValueAsBytes(odd));
    }

    @Test
    void the_prebuilt_list_keeps_its_trees() {
      assertThat(odd.at("/tools/0/name").stringValue()).isEqualTo("a");
    }
  }

  @Nested
  class Entries {

    @Test
    void every_open_entry_is_listed() {
      MethodHandler open =
          VisibleList.handler(three, "tools", List.of(VisibleList.Entry.open(false)));

      assertThat(open.handle(null, ctx, sink)).hasToString(three.toString());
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

      assertThat(result.get("tools")).hasToString("[\"a\",\"c\"]");
      assertThat(result.get("ttlMs").asInt()).isZero();
    }

    @Test
    void an_apps_only_entry_is_hidden_from_a_client_without_the_extension() {
      MethodHandler filtered =
          VisibleList.handler(three, "tools", List.of(VisibleList.Entry.open(true)));

      assertThat(filtered.handle(null, withCapabilities("{}"), sink).get("tools"))
          .hasToString("[]");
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

      assertThat(filtered.handle(null, withCapabilities(UI_CAPABILITIES), sink).get("tools"))
          .hasToString("[\"a\",\"b\",\"c\"]");
    }

    @Test
    void an_entry_hidden_by_its_gate_stays_hidden_from_a_client_with_the_extension() {
      HandlerInvoker nobody =
          new HandlerInvoker(
                  HandlerMethod.of(
                      method("hello"),
                      Handlers.class,
                      "Tool method",
                      HandlerKind.TOOL,
                      AnnotationText.VERBATIM),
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

      assertThat(filtered.handle(null, withCapabilities(UI_CAPABILITIES), sink).get("tools"))
          .hasToString("[\"a\",\"c\"]");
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
