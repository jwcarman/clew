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
package org.jwcarman.clew.engine.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.completion.RegisteredCompletion;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerKind;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.methodical.ParameterResolutionException;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerGateTest {

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final DefaultStringConverter STRINGS = new DefaultStringConverter();

  private final JsonMapper mapper = JsonMapper.builder().build();

  public static class Handlers {
    final AtomicInteger runs = new AtomicInteger();

    @ClewTool(description = "Ping")
    public String ping() {
      runs.incrementAndGet();
      return "pong";
    }

    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The who") String who) {
      return who;
    }

    @ClewResource(uri = "test://readme", description = "Readme")
    public String readme() {
      return "readme";
    }

    @ClewResourceTemplate(uriTemplate = "test://doc/{id}", description = "Doc")
    public String doc(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewCompletion(prompt = "greeting", argument = "who")
    public List<String> names(String who) {
      return List.of(who);
    }

    @ClewTask
    @ClewTool(description = "Slow")
    public String slow() {
      return "slow";
    }
  }

  private static Method method(String name) {
    return Arrays.stream(Handlers.class.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static HandlerMethod handler(String name) {
    return HandlerMethod.of(method(name), Handlers.class, "Handler method", HandlerKind.TOOL);
  }

  private ClewToolContext context(boolean taskRun) {
    return new HandlerContext(
        ALICE,
        null,
        new RecordingSink(),
        "Handler 'test'",
        mapper,
        TestReplays.replay(mapper).ephemeral("tools/call"),
        taskRun);
  }

  @Nested
  class Open_gate {

    @Test
    void open_gate_adds_no_interceptor() {
      HandlerInvoker invoker = new HandlerInvoker(handler("ping"), new Handlers(), mapper);

      Object result = invoker.withGate(HandlerGate.OPEN).invoke(null, context(false));

      assertThat(result).isEqualTo("pong");
      assertThat(invoker.gate()).isSameAs(HandlerGate.OPEN);
      assertThat(invoker.permits(ALICE)).isTrue();
    }

    @Test
    void open_access_hands_out_the_open_gate() {
      assertThat(HandlerAccess.OPEN.gate(handler("ping"), new Handlers()))
          .isSameAs(HandlerGate.OPEN);
      assertThat(HandlerGate.OPEN.visibleToAll()).isTrue();
      assertThat(HandlerGate.OPEN.invoke(ALICE, false, () -> "through")).isEqualTo("through");
    }
  }

  @Nested
  class Closed_gate {

    @Test
    void an_exception_from_the_gate_propagates_before_the_body_runs() {
      Handlers bean = new Handlers();
      IllegalStateException refusal = new IllegalStateException("no");
      HandlerInvoker invoker =
          new HandlerInvoker(handler("ping"), bean, mapper).withGate(new RecordingGate(refusal));

      assertThatThrownBy(() -> invoker.invoke(null, context(false))).isSameAs(refusal);
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void an_argument_that_cannot_be_bound_is_refused_before_the_gate_is_asked() {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker invoker =
          new HandlerInvoker(handler("greeting"), new Handlers(), mapper).withGate(gate);
      ClewToolContext ctx = context(false);

      assertThatThrownBy(() -> invoker.invoke(null, ctx))
          .isInstanceOf(ParameterResolutionException.class);
      assertThat(gate.calls()).isEmpty();
    }

    @Test
    void a_task_run_context_marks_the_call_as_a_task_run() {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker invoker =
          new HandlerInvoker(handler("ping"), new Handlers(), mapper).withGate(gate);

      invoker.invoke(null, context(true));

      assertThat(gate.calls()).containsExactly(new RecordingGate.Call(ALICE, true));
    }

    @Test
    void a_missing_context_is_anonymous() {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker invoker =
          new HandlerInvoker(handler("ping"), new Handlers(), mapper).withGate(gate);

      invoker.invoke(null, null);

      assertThat(gate.calls())
          .containsExactly(new RecordingGate.Call(ClewIdentity.ANONYMOUS, false));
    }

    @Test
    void permits_asks_the_gate() {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker invoker =
          new HandlerInvoker(handler("ping"), new Handlers(), mapper).withGate(gate);

      assertThat(invoker.permits(ALICE)).isTrue();
      assertThat(invoker.gate()).isSameAs(gate);
      assertThat(gate.asked()).containsExactly(ALICE);
    }

    @Test
    void gating_leaves_the_original_invoker_untouched() {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker open = new HandlerInvoker(handler("ping"), new Handlers(), mapper);
      open.withGate(gate);

      open.invoke(null, context(false));

      assertThat(gate.calls()).isEmpty();
    }
  }

  @Nested
  class Registered_handlers {

    private final RecordingGate gate = new RecordingGate();

    @Test
    void with_gate_keeps_everything_else_on_a_tool() {
      ToolSignature signature = ToolSignature.of(method("slow"), Handlers.class);
      RegisteredTool tool =
          RegisteredTool.of(
                  signature, new ToolSchemaGenerator(mapper), new Handlers(), mapper, false)
              .withTask(method("slow").getAnnotation(ClewTask.class));

      RegisteredTool gated = tool.withGate(gate);

      assertThat(gated.signature()).isSameAs(tool.signature());
      assertThat(gated.inputSchema()).isSameAs(tool.inputSchema());
      assertThat(gated.outputSchema()).isSameAs(tool.outputSchema());
      assertThat(gated.taskOptions()).isEqualTo(tool.taskOptions()).isNotEmpty();
      assertThat(gated.invoker().gate()).isSameAs(gate);
      assertThat(tool.invoker().gate()).isSameAs(HandlerGate.OPEN);
    }

    @Test
    void with_gate_keeps_everything_else_on_a_tool_without_task_or_output() {
      ToolSignature signature = ToolSignature.of(method("ping"), Handlers.class);
      RegisteredTool tool =
          RegisteredTool.of(
              signature, new ToolSchemaGenerator(mapper), new Handlers(), mapper, false);

      RegisteredTool gated = tool.withGate(gate);

      assertThat(gated.taskOptions()).isEmpty();
      assertThat(gated.inputSchema()).isSameAs(tool.inputSchema());
    }

    @Test
    void with_gate_keeps_everything_else_on_a_prompt() {
      RegisteredPrompt prompt =
          RegisteredPrompt.of(
              PromptSignature.of(method("greeting"), Handlers.class, STRINGS),
              new Handlers(),
              STRINGS);

      RegisteredPrompt gated = prompt.withGate(gate);

      assertThat(gated.signature()).isSameAs(prompt.signature());
      assertThat(gated.invoker().gate()).isSameAs(gate);
    }

    @Test
    void with_gate_keeps_everything_else_on_a_resource() {
      RegisteredResource resource =
          RegisteredResource.of(
              ResourceSignature.of(method("readme"), Handlers.class), new Handlers());

      RegisteredResource gated = resource.withGate(gate);

      assertThat(gated.signature()).isSameAs(resource.signature());
      assertThat(gated.invoker().gate()).isSameAs(gate);
    }

    @Test
    void with_gate_keeps_everything_else_on_a_resource_template() {
      RegisteredResourceTemplate template =
          RegisteredResourceTemplate.of(
              ResourceTemplateSignature.of(method("doc"), Handlers.class, STRINGS),
              new Handlers(),
              STRINGS);

      RegisteredResourceTemplate gated = template.withGate(gate);

      assertThat(gated.signature()).isSameAs(template.signature());
      assertThat(gated.invoker().gate()).isSameAs(gate);
    }

    @Test
    void with_gate_keeps_everything_else_on_a_completion() {
      RegisteredCompletion completion =
          RegisteredCompletion.of(
              CompletionSignature.of(method("names"), Handlers.class, STRINGS),
              new Handlers(),
              STRINGS);

      RegisteredCompletion gated = completion.withGate(gate);

      assertThat(gated.signature()).isSameAs(completion.signature());
      assertThat(gated.invoker().gate()).isSameAs(gate);
    }
  }

  @Nested
  class Forbidden_error {

    @Test
    void forbidden_is_in_the_server_error_range() {
      assertThat(ErrorCodes.FORBIDDEN).isBetween(-32099, -32000);
      assertThat(ErrorCodes.FORBIDDEN_MESSAGE).isEqualTo("Forbidden");
    }
  }
}
