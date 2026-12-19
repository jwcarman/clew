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

package org.jwcarman.clew.engine.discover;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.DiscoverResult;
import org.jwcarman.clew.model.Implementation;
import org.jwcarman.clew.model.ProtocolVersion;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.ServerCapabilities;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The {@code server/discover} method handler. */
public final class DiscoverHandler {

  private static final String SERVER_INFO_KEY = "io.modelcontextprotocol/serverInfo";

  private final Implementation serverInfo;
  private final ServerCapabilities capabilities;
  private final ObjectMapper json;
  private final String instructions;

  /** Creates a handler that reports the given identity and capabilities, and no instructions. */
  public DiscoverHandler(
      Implementation serverInfo, ServerCapabilities capabilities, ObjectMapper json) {
    this(serverInfo, capabilities, json, null);
  }

  /**
   * Creates a handler that reports the given identity, capabilities and instructions.
   *
   * @param instructions what the server tells its clients about using it, or null to send none
   */
  public DiscoverHandler(
      Implementation serverInfo,
      ServerCapabilities capabilities,
      ObjectMapper json,
      String instructions) {
    this.serverInfo = Objects.requireNonNull(serverInfo, "serverInfo");
    this.capabilities = Objects.requireNonNull(capabilities, "capabilities");
    this.json = Objects.requireNonNull(json, "json");
    this.instructions = instructions;
  }

  /**
   * Returns the capabilities for the registered handlers: a primitive's capability is present
   * exactly when at least one of its handlers is registered (its methods are registered then too),
   * and every other capability is absent.
   *
   * <p>No list changes after startup, so {@code listChanged} is false. Resource subscriptions are
   * not implemented, so {@code resources.subscribe} is absent. The {@code completions} capability,
   * present when there is a completer, is an empty object. The tasks extension, an empty object
   * under {@code extensions}, is present exactly when {@code tasks} is true: at least one task tool
   * is registered, so the task methods are registered too.
   */
  public static ServerCapabilities capabilitiesFor(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions,
      boolean tasks) {
    ServerCapabilities.Tools toolsCapability =
        tools.all().isEmpty() ? null : new ServerCapabilities.Tools(false);
    ServerCapabilities.Prompts promptsCapability =
        prompts.all().isEmpty() ? null : new ServerCapabilities.Prompts(false);
    ServerCapabilities.Resources resourcesCapability =
        resources.isEmpty() ? null : new ServerCapabilities.Resources(null, false);
    ServerCapabilities.Completions completionsCapability =
        completions.isEmpty() ? null : ServerCapabilities.Completions.of();
    Map<String, Map<String, Object>> extensions =
        tasks ? Map.of(TasksExtension.ID, Map.of()) : null;
    return new ServerCapabilities(
        null,
        completionsCapability,
        promptsCapability,
        resourcesCapability,
        toolsCapability,
        extensions);
  }

  /**
   * Registers {@code server/discover}.
   *
   * <p>The result is built here, once: it never varies by request. The same node is handed to every
   * request; nothing downstream mutates a result node (the codec only wraps it), so sharing is
   * safe. Keep it that way, or deep-copy it per request.
   */
  public void registerWith(MethodRegistry registry) {
    JsonNode result = json.valueToTree(discoverResult());
    registry.register("server/discover", (params, ctx, sink) -> result);
  }

  private DiscoverResult discoverResult() {
    // Spec CacheScope: "private" is reusable only within one authorization context, the least
    // sharing; "public" lets any client or intermediary serve it across contexts. Since clew does
    // not yet know whether discovery differs per caller, it picks "private" (as for tools/list).
    return new DiscoverResult(
        Map.of(SERVER_INFO_KEY, serverInfo),
        ResultType.COMPLETE,
        0L,
        CacheScope.PRIVATE,
        List.of(ProtocolVersion.CURRENT),
        capabilities,
        instructions);
  }
}
