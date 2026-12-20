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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.replay.ReplayKeys;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;

/**
 * Logs a one-shot summary of the server at INFO once the application has started: the clew version,
 * the MCP version and the transport on a header line, then the primitives that were registered,
 * with their names when there are few, the task tools if there are any, and how the replay key is
 * set. It is one log call, so lines from other threads cannot interleave with it.
 *
 * <p>It listens for {@link ApplicationStartedEvent}, which every {@code SpringApplication}
 * publishes, with or without a web server, and ignores the event of another context, such as a
 * child's. That event comes before the application runners, so the banner also shows for the stdio
 * transport, whose runner serves standard input until it ends and then closes the context, so that
 * no ready event ever follows. It never prints a key, a key ID or any other secret.
 */
final class ClewStartupBanner implements ApplicationListener<ApplicationStartedEvent> {

  private static final Logger LOG = LoggerFactory.getLogger(ClewStartupBanner.class);

  /** The most names of one primitive the banner lists; more than this shows the count only. */
  private static final int MAX_NAMES = 10;

  private static final String DEV_VERSION = "dev";

  private final ToolRegistry tools;
  private final PromptRegistry prompts;
  private final ResourceRegistry resources;
  private final CompletionRegistry completions;
  private final ReplayKeys replayKeys;
  private final String transport;
  private final ApplicationContext context;

  ClewStartupBanner(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      ReplayKeys replayKeys,
      String transport,
      ApplicationContext context) {
    this.tools = tools;
    this.prompts = prompts;
    this.resources = resources;
    this.completions = completions;
    this.replayKeys = replayKeys;
    this.transport = transport;
    this.context = context;
  }

  @Override
  public void onApplicationEvent(ApplicationStartedEvent event) {
    if (event.getApplicationContext() == context && LOG.isInfoEnabled()) {
      LOG.info("{}", banner());
    }
  }

  /** One row of the table under the header: a label, a count and the names, if any. */
  private record Row(String label, int count, List<String> names) {}

  private String banner() {
    List<Row> rows = new ArrayList<>();
    rows.add(row("tools", tools.all(), tool -> tool.signature().name()));
    rows.add(row("prompts", prompts.all(), prompt -> prompt.signature().name()));
    rows.add(row("resources", resources.resources(), r -> r.signature().name()));
    rows.add(row("templates", resources.templates(), t -> t.signature().name()));
    rows.add(row("completions", completions.all(), c -> completionName(c.signature())));
    List<RegisteredTool> taskTools =
        tools.all().stream().filter(tool -> tool.taskOptions().isPresent()).toList();
    if (!taskTools.isEmpty()) {
      rows.add(row("tasks", taskTools, tool -> tool.signature().name()));
    }
    String replay = "replay";
    int labelWidth =
        Math.max(replay.length(), rows.stream().mapToInt(r -> r.label().length()).max().orElse(0));
    int countWidth =
        rows.stream().mapToInt(r -> Integer.toString(r.count()).length()).max().orElse(1);

    List<String> lines = new ArrayList<>();
    lines.add(
        "clew %s · MCP %s · %s"
            .formatted(version(clewVersion()), ProtocolVersion.CURRENT, transport));
    for (Row row : rows) {
      String line = "  %-" + labelWidth + "s %" + countWidth + "d";
      String text = line.formatted(row.label(), row.count());
      lines.add(row.names().isEmpty() ? text : text + "  " + String.join(", ", row.names()));
    }
    lines.add(("  %-" + labelWidth + "s %s").formatted(replay, replay()));
    return "\n" + String.join("\n", lines);
  }

  /**
   * A row with the names in registration order when there are at most {@value #MAX_NAMES}, and the
   * count alone otherwise.
   */
  private static <T> Row row(String label, List<T> entries, Function<T, String> name) {
    boolean listed = !entries.isEmpty() && entries.size() <= MAX_NAMES;
    return new Row(label, entries.size(), listed ? entries.stream().map(name).toList() : List.of());
  }

  private String replay() {
    if (replayKeys.isEphemeral()) {
      return "ephemeral key";
    }
    int count = replayKeys.count();
    return count + (count == 1 ? " key" : " keys") + " configured";
  }

  /** What a completer completes, as {@code <prompt name or URI template>:<argument>}. */
  static String completionName(CompletionSignature signature) {
    return signature.ref().name() + ":" + signature.argument();
  }

  /** The version of this jar from its manifest, or {@code null} when it is not run from a jar. */
  private static String clewVersion() {
    return ClewStartupBanner.class.getPackage().getImplementationVersion();
  }

  /** The version to show: the jar's {@code Implementation-Version}, or {@code dev} without one. */
  static String version(String implementationVersion) {
    return implementationVersion == null || implementationVersion.isBlank()
        ? DEV_VERSION
        : implementationVersion;
  }
}
