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

import java.time.Duration;
import java.util.List;
import org.jwcarman.clew.api.Theme;
import org.jwcarman.clew.autoconfigure.task.ClewTaskStores;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Clew's configuration properties, bound from the {@code clew.} prefix.
 *
 * @param server what the server reports about itself: its identity and its instructions
 * @param http the HTTP transport
 * @param replay journaled replay: the keys that seal {@code requestState} tokens and the limits on
 *     them
 * @param tasks tasks: how long they live, how they are polled and leased, and this node's ID
 * @param banner the startup banner
 * @param tools tool calls: whether arguments and results are checked against their schemas
 */
@ConfigurationProperties("clew")
public record ClewProperties(
    @DefaultValue Server server,
    @DefaultValue Http http,
    @DefaultValue Replay replay,
    @DefaultValue Tasks tasks,
    @DefaultValue Banner banner,
    @DefaultValue Tools tools) {

  /**
   * Tool calls.
   *
   * @param validateInput whether each call's arguments are checked against the tool's advertised
   *     input schema before they are bound; {@code true} by default. A call that breaks it gets an
   *     {@code isError} result listing the violations, and the tool never runs
   * @param validateOutput whether each structured result is checked against the tool's output
   *     schema; {@code false} by default, and meant for tests and CI. A result that breaks it
   *     becomes an {@code isError} result, "Tool result does not match its output schema", and a
   *     warning names the tool
   */
  public record Tools(
      @DefaultValue("true") boolean validateInput, @DefaultValue("false") boolean validateOutput) {}

  /**
   * The startup banner: one INFO log event when the application has started.
   *
   * @param enabled whether to log the banner; {@code true} by default
   */
  public record Banner(@DefaultValue("true") boolean enabled) {}

  /**
   * The server's identity.
   *
   * @param name the server name; when unset, {@code spring.application.name}, or {@code
   *     clew-server} if that is unset too
   * @param version the server version. When unset, the version of the application's {@code
   *     build-info} (Spring Boot's {@code BuildProperties}) if there is one, else {@code 0.0.0}
   * @param title an optional human-readable title
   * @param instructions what {@code server/discover} tells clients about using this server; none by
   *     default, and a blank value counts as none
   * @param includeServerInfo whether every response carries the server's identity in {@code
   *     _meta["io.modelcontextprotocol/serverInfo"]}; {@code true} by default
   * @param icons the server's icons, sent in the server's identity ({@code serverInfo.icons}); none
   *     by default. They appear in the {@code server/discover} result only, not in the server info
   *     every response carries. At most 8, each with a {@code src} that is an {@code https:} URI or
   *     a {@code data:} image URI, or startup fails
   */
  public record Server(
      String name,
      String version,
      String title,
      String instructions,
      @DefaultValue("true") boolean includeServerInfo,
      @DefaultValue List<Icon> icons) {}

  /**
   * One icon of the server.
   *
   * @param src required: the icon's location, an {@code https:} URI with a host and no user
   *     information, or a non-empty {@code data:image/...} URI that embeds the image, at most 64
   *     KiB in UTF-8. Clients render an SVG image, which can carry script, and clew does not
   *     sanitise it
   * @param mimeType the icon's MIME type, such as {@code image/png}; none by default
   * @param sizes the sizes the icon is available in, each {@code <width>x<height>} in positive
   *     whole numbers, such as {@code 48x48}, or {@code any}; none by default
   * @param theme the theme the icon is meant for, a {@link Theme}: {@code light}, {@code dark} or
   *     {@code default} (not stated), in any case; not stated by default
   */
  public record Icon(String src, String mimeType, @DefaultValue List<String> sizes, Theme theme) {}

  /**
   * The HTTP transport.
   *
   * @param path the endpoint path, {@code /mcp} by default. The controller maps {@code
   *     clew.http.path} itself, so this value only mirrors what is served
   * @param allowedOrigins the exact {@code Origin} values to accept, each {@code scheme://host}
   *     with an optional {@code :port}, in lower case and without the scheme's default port, as a
   *     browser sends it; empty means loopback only
   * @param maxRequestBytes the largest request body accepted, 4 MiB by default; at most {@code
   *     Integer.MAX_VALUE - 1} bytes
   * @param requestTimeout how long a request may run, five minutes by default; zero means no
   *     timeout
   */
  public record Http(
      @DefaultValue("/mcp") String path,
      @DefaultValue List<String> allowedOrigins,
      @DefaultValue("4MB") DataSize maxRequestBytes,
      @DefaultValue("5m") Duration requestTimeout) {

    /**
     * Rejects a path that is blank or does not start with a slash. The allowed origins are
     * validated once, by {@code ClewHttpSettings}, when the transport's settings are built.
     *
     * @throws IllegalArgumentException if the path is not usable as a request mapping
     */
    public Http {
      if (path == null || path.isBlank() || !path.startsWith("/")) {
        throw new IllegalArgumentException(
            "clew.http.path must start with '/', but is '%s'".formatted(path));
      }
    }
  }

  /**
   * Journaled replay: the {@code requestState} tokens a request waiting for input is resumed with.
   *
   * <p>Configure {@code activeKey} for more than one node, or for restarts that must not strand
   * waiting requests; with none, an ephemeral key is generated at startup. Rotate keys
   * periodically: make the new key active and move the old one to {@code previousKeys} for one
   * {@code tokenTtl}, then remove it.
   *
   * @param activeKey the key that seals new tokens ({@code clew.replay.active-key}): standard
   *     base64 of exactly 32 bytes, generated with {@code openssl rand -base64 32}. A blank key
   *     fails startup. When it and {@code previousKeys} are both unset (absent, not blank), an
   *     ephemeral key is generated at startup: tokens then open only in this process, so requests
   *     waiting for input do not survive a restart or work across nodes, and a handler that takes a
   *     {@code ClewContext} logs a warning
   * @param previousKeys keys that still open tokens sealed before a rotation, in the same format;
   *     they need an {@code activeKey}
   * @param tokenTtl how long a token stays valid after it is issued, ten minutes by default; must
   *     be positive
   * @param maxJournalSize the largest journal a round may build, 64KB by default; must be positive
   *     and at most {@code Integer.MAX_VALUE} bytes
   */
  public record Replay(
      String activeKey,
      @DefaultValue List<String> previousKeys,
      @DefaultValue("10m") Duration tokenTtl,
      @DefaultValue("64KB") DataSize maxJournalSize) {

    /**
     * Rejects a size that does not fit in an {@code int}. The key, TTL and positive-size checks are
     * made once, by {@code ReplayKeys} and {@code ReplaySettings}, when the beans are built.
     *
     * @throws IllegalArgumentException if the size is over {@code Integer.MAX_VALUE} bytes
     */
    public Replay {
      if (maxJournalSize != null && maxJournalSize.toBytes() > Integer.MAX_VALUE) {
        throw new IllegalArgumentException(
            "clew.replay.max-journal-size: must be at most %d bytes, but is %d"
                .formatted(Integer.MAX_VALUE, maxJournalSize.toBytes()));
      }
    }

    /**
     * The journal cap as an {@code int}. A size below {@code Integer.MIN_VALUE} is clamped, so it
     * is still rejected as not positive rather than wrapping to a positive number.
     */
    int maxJournalBytes() {
      return Math.clamp(maxJournalSize.toBytes(), Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /** Never prints a key: only whether one is set, and how many previous keys there are. */
    @Override
    public String toString() {
      return "Replay[activeKey=%s, previousKeys=%d, tokenTtl=%s, maxJournalSize=%s]"
          .formatted(
              activeKey == null || activeKey.isBlank() ? "unset" : "set",
              previousKeys == null ? 0 : previousKeys.size(),
              tokenTtl,
              maxJournalSize);
    }
  }

  /**
   * Tasks: the long-running calls of {@code @ClewTask} tools, which a client polls.
   *
   * @param ttl how long a task is kept after it is created, one hour by default; must be positive
   *     and at most 365 days
   * @param pollInterval how often a client is told to poll, one second by default; must be positive
   * @param leaseDuration how long a node's claim on a task lasts without renewal, 30 seconds by
   *     default; must be positive. A task whose lease lapses is taken over by another node
   * @param heartbeatInterval how often a node renews the leases it holds, 10 seconds by default;
   *     must be positive and at most half of {@code leaseDuration}
   * @param maxJournalSize the largest journal a task may build, 1MB by default; must be positive
   *     and at most {@code Integer.MAX_VALUE} bytes
   * @param nodeId this node's name in the leases it holds, which must be unique across the cluster;
   *     when unset, a random one is generated at startup. It must not be blank, and must be at most
   *     255 characters
   * @param store which store keeps the tasks: {@code memory}, {@code redis} or {@code jdbc}. When
   *     unset, a durable store module that is the only one on the classpath is used, and otherwise
   *     memory
   * @param maxRunning the most task executions this node runs at once, 256 by default; at least 1.
   *     A task created or resumed beyond it is stored with no lease and does not run here; the next
   *     read on a node with room claims it, whatever its takeover policy
   * @param statusInterval the least time between an execution's progress status messages, one
   *     second by default; must be positive
   * @param maxAttempts the most times a task is started, 5 by default; at least 1. Its first
   *     execution counts, and so does every start after it ran: crashes and graceful restarts both
   *     count, input rounds do not. A start past the limit fails the task with "Task exceeded its
   *     attempts" instead of running it
   * @param maxActive the most active tasks, neither terminal nor expired, across the cluster,
   *     10,000 by default; at least 1. A task tool call over it fails with JSON-RPC error -32000
   *     "Too many active tasks", and no task is stored. A node never passes it; calls racing on
   *     other nodes at the same instant can, by about one per node. Finished tasks do not count
   * @param maxActivePerOwner the most active tasks of one owner, 100 by default; at least 1. The
   *     anonymous tasks count as one owner. Over it, a call fails as over {@code maxActive}
   */
  public record Tasks(
      @DefaultValue("1h") Duration ttl,
      @DefaultValue("1s") Duration pollInterval,
      @DefaultValue("30s") Duration leaseDuration,
      @DefaultValue("10s") Duration heartbeatInterval,
      @DefaultValue("1MB") DataSize maxJournalSize,
      String nodeId,
      String store,
      @DefaultValue("256") int maxRunning,
      @DefaultValue("1s") Duration statusInterval,
      @DefaultValue("5") int maxAttempts,
      @DefaultValue("10000") int maxActive,
      @DefaultValue("100") int maxActivePerOwner) {

    /**
     * Rejects a size that does not fit in an {@code int}, and a store that is not one of the three.
     * The other checks are made once, by {@code TaskSettings}, when the settings bean is built.
     *
     * @throws IllegalArgumentException if the size is over {@code Integer.MAX_VALUE} bytes, or the
     *     store is not {@code memory}, {@code redis} or {@code jdbc}
     */
    public Tasks {
      if (store != null && !ClewTaskStores.VALID.contains(store)) {
        throw new IllegalArgumentException(
            "clew.tasks.store must be one of %s, but is '%s'"
                .formatted(String.join(", ", ClewTaskStores.VALID), store));
      }
      if (maxJournalSize != null && maxJournalSize.toBytes() > Integer.MAX_VALUE) {
        throw new IllegalArgumentException(
            "clew.tasks.max-journal-size: must be at most %d bytes, but is %d"
                .formatted(Integer.MAX_VALUE, maxJournalSize.toBytes()));
      }
    }

    /**
     * The journal cap as an {@code int}. A size below {@code Integer.MIN_VALUE} is clamped, so it
     * is still rejected as not positive rather than wrapping to a positive number.
     */
    int maxJournalBytes() {
      return Math.clamp(maxJournalSize.toBytes(), Integer.MIN_VALUE, Integer.MAX_VALUE);
    }
  }
}
