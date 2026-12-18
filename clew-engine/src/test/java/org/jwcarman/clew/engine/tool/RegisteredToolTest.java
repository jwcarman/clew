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

import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewTool;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RegisteredToolTest {

  public static class Tools {
    @ClewTool
    public String greet(String name) {
      return "Hello, " + name;
    }
  }

  private final ObjectMapper json = JsonMapper.builder().build();

  @Nested
  class Creation {

    @Test
    void of_derives_schemas_and_invoker_from_the_one_signature() throws Exception {
      Method greet = Tools.class.getMethod("greet", String.class);
      ToolSignature sig = ToolSignature.of(greet, Tools.class);
      ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);

      RegisteredTool tool = RegisteredTool.of(sig, schemas, new Tools(), json);

      assertThat(tool.signature()).isSameAs(sig);
      assertThat(tool.inputSchema()).isEqualTo(schemas.inputSchema(sig));
      assertThat(tool.outputSchema()).isEqualTo(schemas.outputSchema(sig).orElse(null));
      assertThat(tool.invoker().invoke(json.readTree("{\"name\":\"Ada\"}"), null))
          .isEqualTo("Hello, Ada");
    }
  }
}
