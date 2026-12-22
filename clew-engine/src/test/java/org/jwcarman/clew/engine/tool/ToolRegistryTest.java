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

import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolRegistryTest {

  public static class Tools {
    @ClewTool(description = "First")
    public String first() {
      return "1";
    }

    @ClewTool(description = "Second")
    public String second() {
      return "2";
    }

    @ClewTool(name = "first", description = "Also first")
    public String alsoFirst() {
      return "1 again";
    }
  }

  private final ObjectMapper json = JsonMapper.builder().build();
  private final ToolRegistry registry = new ToolRegistry();

  private RegisteredTool tool(String method) throws NoSuchMethodException {
    Method m = Tools.class.getMethod(method);
    ToolSignature sig = ToolSignature.of(m, Tools.class);
    return new RegisteredTool(
        sig,
        new ToolSchemaGenerator(json).inputSchema(sig),
        null,
        new HandlerInvoker(sig.handler(), new Tools(), json),
        null);
  }

  @Nested
  class Lookup {

    @Test
    void finds_a_registered_tool_by_name() throws Exception {
      var first = tool("first");
      registry.register(first);

      assertThat(registry.find("first")).containsSame(first);
    }

    @Test
    void finds_nothing_for_an_unknown_name() {
      assertThat(registry.find("nope")).isEmpty();
    }
  }

  @Nested
  class Registration {

    @Test
    void lists_tools_in_registration_order() throws Exception {
      registry.register(tool("second"));
      registry.register(tool("first"));

      assertThat(registry.all())
          .extracting(t -> t.signature().name())
          .containsExactly("second", "first");
    }

    @Test
    void a_duplicate_name_is_rejected_naming_both_methods() throws Exception {
      registry.register(tool("first"));
      var again = tool("alsoFirst");

      assertThatThrownBy(() -> registry.register(again))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Duplicate tool name 'first'")
          .hasMessageContaining("Tool method " + Tools.class.getName() + ".first")
          .hasMessageContaining("Tool method " + Tools.class.getName() + ".alsoFirst")
          .hasMessageContaining("both declare it");
    }

    @Test
    void a_tool_registered_after_the_handlers_are_registered_is_rejected() throws Exception {
      registry.register(tool("first"));
      var translators = new ExceptionTranslators(List.of());
      new ToolHandlers(
              registry,
              new ToolResultMapper(json),
              translators,
              new HandlerFailures(translators, json, json),
              json,
              TestReplays.replay(json),
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(new MethodRegistry());
      var late = tool("second");

      assertThatThrownBy(() -> registry.register(late))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("second");
      assertThat(registry.find("second")).isEmpty();
    }
  }
}
