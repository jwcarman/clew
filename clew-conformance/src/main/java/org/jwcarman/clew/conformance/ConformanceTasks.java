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

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ProtocolError;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;

/**
 * The tools the conformance suite's tasks scenarios call, by the names the suite expects. Each
 * {@link ClewTask} tool becomes a task at its first {@link ClewContext#step step}, so any input it
 * asks for after that step is answered through {@code tasks/update}.
 *
 * <p>The answer records are named only in the handlers' bodies, so a native image binds them only
 * through {@code @RegisterReflectionForBinding}.
 */
@RegisterReflectionForBinding({
  ConformanceTasks.Name.class,
  ConformanceTasks.Confirm.class,
  ConformanceTasks.Answer.class
})
public class ConformanceTasks {

  /** How long {@code failing_job} works before it fails, in milliseconds. */
  private static final long FAILING_JOB_MILLIS = 1000;

  /**
   * The code {@code protocol_error_job} fails with: the first of JSON-RPC's implementation-defined
   * server errors. clew keeps -32603 for its own internal errors.
   */
  private static final int SERVER_ERROR = -32000;

  /** The answer to a request for a name. */
  public record Name(String name) {}

  /** The answer to a request for a confirmation. */
  public record Confirm(boolean confirm) {}

  /** The answer to each of {@code multi_input}'s two requests. */
  public record Answer(String name, boolean confirm) {}

  @ClewTool(name = "greet", description = "Greets someone by name, synchronously")
  public String greet(@Schema(description = "Who to greet") String name) {
    return "Hello, %s!".formatted(name);
  }

  @ClewTool(name = "slow_compute", description = "Works for a number of seconds, as a task")
  @ClewTask
  public String slowCompute(
      @Schema(description = "How many seconds to work") int seconds,
      @Nullable @Schema(description = "A label to echo") String label,
      ClewContext ctx) {
    String done =
        ctx.step(
            "compute",
            String.class,
            () -> {
              pause(seconds * 1000L);
              return "Computed after %d seconds".formatted(seconds);
            });
    return label == null ? done : "%s (%s)".formatted(done, label);
  }

  @ClewTool(name = "failing_job", description = "Works for about a second, then fails")
  @ClewTask(required = true)
  public String failingJob(ClewContext ctx) {
    ctx.step(
        "work",
        String.class,
        () -> {
          pause(FAILING_JOB_MILLIS);
          return "worked";
        });
    throw new ClewToolException("The job failed");
  }

  @ClewTool(name = "protocol_error_job", description = "Fails with a protocol error")
  @ClewTask
  public String protocolErrorJob(ClewContext ctx) {
    return ctx.step(
        "explode",
        String.class,
        () -> {
          throw new ClewProtocolException(ProtocolError.of(SERVER_ERROR, "The job crashed"));
        });
  }

  @ClewTool(name = "confirm_delete", description = "Asks for confirmation, then deletes a file")
  @ClewTask
  public String confirmDelete(
      @Schema(description = "The file to delete") String filename, ClewContext ctx) {
    String found = ctx.step("lookup", String.class, () -> filename);
    Confirm answer =
        ctx.elicit("confirm", "Delete %s?".formatted(found), Confirm.class).orElseThrow();
    return answer.confirm() ? "Deleted %s".formatted(found) : "Kept %s".formatted(found);
  }

  @ClewTool(name = "multi_input", description = "Asks two questions, one after the other")
  @ClewTask
  public String multiInput(ClewContext ctx) {
    ctx.step("prepare", String.class, () -> "prepared");
    Answer first = ctx.elicit("first", "First answer?", Answer.class).orElseThrow();
    Answer second = ctx.elicit("second", "Second answer?", Answer.class).orElseThrow();
    return "Answers: %s, %s".formatted(first.name(), second.name());
  }

  @ClewTool(name = "test_tool_with_task", description = "Asks for a name, then greets it as a task")
  @ClewTask(required = true)
  public String toolWithTask(ClewContext ctx) {
    Name answer = ctx.elicit("user_name", "What is your name?", Name.class).orElseThrow();
    return ctx.step("greet", String.class, () -> "Hello, %s!".formatted(answer.name()));
  }

  /** Waits, ending early with a failure if the task is cancelled meanwhile. */
  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while working", e);
    }
  }
}
