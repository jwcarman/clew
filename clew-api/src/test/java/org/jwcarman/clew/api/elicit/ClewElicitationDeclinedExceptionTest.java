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
package org.jwcarman.clew.api.elicit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ToolError;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewElicitationDeclinedExceptionTest {

  @Test
  void declined_is_a_tool_error_with_code_ELICITATION_DECLINED() {
    ClewElicitationDeclinedException exception = ClewElicitationDeclinedException.declined();

    assertThat(exception).isInstanceOf(ClewToolException.class);
    assertThat(exception.toolError())
        .isEqualTo(ToolError.of("The user declined the request").withCode("ELICITATION_DECLINED"));
    assertThat(exception.isCancelled()).isFalse();
  }

  @Test
  void cancelled_has_code_ELICITATION_CANCELLED() {
    ClewElicitationDeclinedException exception = ClewElicitationDeclinedException.cancelled();

    assertThat(exception.toolError())
        .isEqualTo(
            ToolError.of("The user cancelled the request").withCode("ELICITATION_CANCELLED"));
    assertThat(exception.isCancelled()).isTrue();
  }
}
