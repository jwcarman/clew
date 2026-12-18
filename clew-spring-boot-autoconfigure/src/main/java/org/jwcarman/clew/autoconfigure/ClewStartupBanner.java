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
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * Logs a one-shot summary of the server at INFO once the application is ready: the clew version,
 * the MCP version, the transport, the primitives that were registered and how the replay key is
 * set. It is one log call, so lines from other threads cannot interleave with it.
 *
 * <p>It listens for {@link ApplicationReadyEvent}, which every {@code SpringApplication} publishes,
 * with or without a web server. It never prints a key, a key ID or any other secret.
 */
final class ClewStartupBanner implements ApplicationListener<ApplicationReadyEvent> {

  private static final Logger LOG = LoggerFactory.getLogger(ClewStartupBanner.class);

  /** The most names of one primitive the banner lists; more than this shows the count only. */
  private static final int MAX_NAMES = 10;

  private static final String DEV_VERSION = "dev";

  private static final List<String> ART =
      List.of(
          "      _",
          "  ___| | _____      __",
          " / __| |/ _ \\ \\ /\\ / /",
          "| (__| |  __/\\ V  V /",
          " \\___|_|\\___| \\_/\\_/");

  private final ToolRegistry tools;
  private final PromptRegistry prompts;
  private final ResourceRegistry resources;
  private final CompletionRegistry completions;
  private final ReplayKeys replayKeys;
  private final String transport;
  private final boolean enabled;

  ClewStartupBanner(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      ReplayKeys replayKeys,
      String transport,
      boolean enabled) {
    this.tools = tools;
    this.prompts = prompts;
    this.resources = resources;
    this.completions = completions;
    this.replayKeys = replayKeys;
    this.transport = transport;
    this.enabled = enabled;
  }

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (enabled) {
      LOG.info("{}", banner());
    }
  }

  private String banner() {
    StringBuilder text = new StringBuilder("\n");
    ART.forEach(line -> text.append(line).append('\n'));
    text.append('\n');
    lines().forEach(line -> text.append("  ").append(line).append('\n'));
    return text.toString();
  }

  /**
   * The banner's lines under the art, in order. A feature that belongs in the banner adds its own
   * line here.
   */
  private List<String> lines() {
    List<String> lines = new ArrayList<>();
    lines.add("clew " + version(clewVersion()) + " (MCP " + ProtocolVersion.CURRENT + ")");
    lines.add("transport " + transport);
    lines.add(primitive("tools", tools.all(), tool -> tool.signature().name()));
    lines.add(primitive("prompts", prompts.all(), prompt -> prompt.signature().name()));
    lines.add(primitive("resources", resources.resources(), r -> r.signature().name()));
    lines.add(primitive("resource templates", resources.templates(), t -> t.signature().name()));
    lines.add(primitive("completions", completions.all(), c -> completionName(c.signature())));
    lines.add("replay " + replay());
    return lines;
  }

  /**
   * {@code "<label> <count>"}, followed by the names in registration order in parentheses when
   * there are at most {@value #MAX_NAMES}.
   */
  private static <T> String primitive(String label, List<T> entries, Function<T, String> name) {
    String line = label + " " + entries.size();
    if (entries.isEmpty() || entries.size() > MAX_NAMES) {
      return line;
    }
    return line + " (" + String.join(", ", entries.stream().map(name).toList()) + ")";
  }

  private String replay() {
    if (replayKeys.isEphemeral()) {
      return "ephemeral key";
    }
    int count = replayKeys.count();
    return count + (count == 1 ? " key" : " keys") + " configured";
  }

  /** What a completer completes, as {@code <prompt or template>.<argument>}. */
  static String completionName(CompletionSignature signature) {
    return signature.ref().name() + "." + signature.argument();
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
