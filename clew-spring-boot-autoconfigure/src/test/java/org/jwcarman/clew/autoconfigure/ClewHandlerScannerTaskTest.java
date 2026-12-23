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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHandlerScannerTaskTest {

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A required task tool whose takeover fails the task, and a plain tool. */
  public static class Mixed {
    @ClewTool(description = "Report")
    @ClewTask(required = true, onTakeover = TakeoverPolicy.FAIL)
    public String report() {
      return "report";
    }

    @ClewTool(description = "Plain")
    public String plain() {
      return "plain";
    }
  }

  /** A task method that is not a tool. */
  public static class Orphan {
    @ClewTask
    public String lonely() {
      return "lonely";
    }
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  @Test
  void clew_task_reaches_the_registered_tool_and_only_that_tool() {
    runner
        .withBean(Mixed.class)
        .run(context -> {
          ToolRegistry tools = context.getBean(ToolRegistry.class);
          RegisteredTool report = tools.find("report").orElseThrow();
          RegisteredTool plain = tools.find("plain").orElseThrow();
          assertThat(report.taskOptions()).isPresent();
          assertThat(report.taskOptions().orElseThrow().required()).isTrue();
          assertThat(report.taskOptions().orElseThrow().onTakeover())
              .isEqualTo(TakeoverPolicy.FAIL);
          assertThat(plain.taskOptions()).isEmpty();
        });
  }

  @Test
  void clew_task_without_clew_tool_fails_startup_naming_the_method() {
    runner
        .withBean(Orphan.class)
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(rootCause(context.getStartupFailure()))
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining("@ClewTask")
              .hasMessageContaining("@ClewTool")
              .hasMessageContaining(Orphan.class.getName() + ".lonely");
        });
  }
}
