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

package org.jwcarman.clew.conformance;

import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;

/**
 * The tools and prompt the conformance suite's elicitation scenarios call, by the names the suite
 * expects. Each asks through {@link ClewToolContext#elicit(String, String, Class)} and takes the
 * accepted value with {@code orElseThrow()}, so the client answers over {@code input_required}
 * results.
 *
 * <p>The answer records are named only in the handlers' bodies, so a native image binds them only
 * through {@code @RegisterReflectionForBinding}.
 */
@RegisterReflectionForBinding({
  ConformanceElicitation.Name.class,
  ConformanceElicitation.Color.class,
  ConformanceElicitation.Confirm.class,
  ConformanceElicitation.Context.class
})
public class ConformanceElicitation {

  /** The answer to a request for a name. */
  public record Name(String name) {}

  /** The answer to a request for a favorite color. */
  public record Color(String color) {}

  /** The answer to a request for a confirmation. */
  public record Confirm(boolean ok) {}

  /** The answer to a request for the context a prompt uses. */
  public record Context(String context) {}

  @ClewTool(
      name = "test_input_required_result_elicitation",
      description = "Asks the user for a name and greets them")
  public String elicitation(ClewToolContext ctx) {
    Name answer = ctx.elicit("user_name", "What is your name?", Name.class).orElseThrow();
    return "Hello, %s!".formatted(answer.name());
  }

  @ClewTool(
      name = "test_input_required_result_request_state",
      description = "Asks the user to confirm, carrying its progress in the request state")
  public String requestState(ClewToolContext ctx) {
    Confirm answer = ctx.elicit("confirm", "Please confirm", Confirm.class).orElseThrow();
    return "Request state preserved (state-ok); confirmed: %s".formatted(answer.ok());
  }

  @ClewTool(
      name = "test_input_required_result_multi_round",
      description = "Asks the user for a name, then for a favorite color")
  public String multiRound(ClewToolContext ctx) {
    Name name = ctx.elicit("step1", "Step 1: What is your name?", Name.class).orElseThrow();
    Color color =
        ctx.elicit("step2", "Step 2: What is your favorite color?", Color.class).orElseThrow();
    return "%s's favorite color is %s.".formatted(name.name(), color.color());
  }

  @ClewTool(
      name = "test_input_required_result_tampered_state",
      description = "Asks the user to confirm, for the tampered request state scenario")
  public String tamperedState(ClewToolContext ctx) {
    Confirm answer = ctx.elicit("confirm", "Please confirm", Confirm.class).orElseThrow();
    return "Confirmed: %s".formatted(answer.ok());
  }

  @ClewTool(
      name = "test_streaming_elicitation",
      description = "Asks the user for a name, for the stateless server scenario")
  public String streamingElicitation(ClewToolContext ctx) {
    Name answer = ctx.elicit("user_name", "What is your name?", Name.class).orElseThrow();
    return "Hello, %s!".formatted(answer.name());
  }

  @ClewPrompt(
      name = "test_input_required_result_prompt",
      description = "A prompt that asks the user for the context it uses")
  public PromptMessage prompt(ClewPromptContext ctx) {
    Context answer =
        ctx.elicit("user_context", "What context should the prompt use?", Context.class)
            .orElseThrow();
    return PromptMessage.of(
        Role.USER, TextContent.of("Prompt with context: %s".formatted(answer.context())));
  }
}
