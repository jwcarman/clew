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

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class VisibleListTest {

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
}
