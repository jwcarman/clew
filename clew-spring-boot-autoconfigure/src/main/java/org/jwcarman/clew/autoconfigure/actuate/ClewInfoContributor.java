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
package org.jwcarman.clew.autoconfigure.actuate;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.Implementation;
import org.jwcarman.clew.model.ProtocolVersion;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;

/**
 * The server under {@code info.clew}: the protocol version, the server's name and version, how many
 * of each primitive it serves, its transport, its authentication and its task store.
 *
 * <p>Counts, never names: {@code /actuator/info} is often open to anyone, and a tool's name can say
 * more about the server than its owner means to publish. The counts are read on each request, so
 * they are the ones the handler scan registered.
 */
public final class ClewInfoContributor implements InfoContributor {

  /** The key the details are under. */
  public static final String KEY = "clew";

  /** The {@code auth} value when clew's OAuth2 resource server protects the endpoint. */
  public static final String OAUTH2 = "oauth2";

  /** The {@code auth} value otherwise. */
  public static final String NONE = "none";

  /**
   * What the server serves.
   *
   * @param tools the tools, task tools among them
   * @param prompts the prompts
   * @param resources the resources and resource templates
   * @param completions the completers
   */
  public record Registries(
      ToolRegistry tools,
      PromptRegistry prompts,
      ResourceRegistry resources,
      CompletionRegistry completions) {}

  private final Registries registries;
  private final Implementation server;
  private final String transport;
  private final String auth;
  private final String store;

  /**
   * Creates the contributor.
   *
   * @param registries what the server serves
   * @param server the server's identity, as {@code server/discover} reports it
   * @param transport how clients reach the server, as the startup banner describes it
   * @param auth {@link #OAUTH2} or {@link #NONE}
   * @param store the task store
   */
  public ClewInfoContributor(
      Registries registries,
      Implementation server,
      String transport,
      String auth,
      TaskStore store) {
    this.registries = registries;
    this.server = server;
    this.transport = transport;
    this.auth = auth;
    this.store = ClewTaskStoreHealthIndicator.storeName(store);
  }

  @Override
  public void contribute(Info.Builder builder) {
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("protocolVersion", ProtocolVersion.CURRENT);
    details.put("server", Map.of("name", server.name(), "version", server.version()));
    details.put("tools", registries.tools().all().size());
    details.put("prompts", registries.prompts().all().size());
    details.put("resources", registries.resources().resources().size());
    details.put("resourceTemplates", registries.resources().templates().size());
    details.put("completions", registries.completions().all().size());
    details.put(
        "taskTools",
        Math.toIntExact(
            registries.tools().all().stream()
                .filter(tool -> tool.taskOptions().isPresent())
                .count()));
    details.put("transport", transport);
    details.put("auth", auth);
    details.put("tasks", Map.of("store", store));
    builder.withDetail(KEY, details);
  }
}
