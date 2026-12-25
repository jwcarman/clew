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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jwcarman.clew.api.Theme;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.engine.event.StreamLimits;
import org.jwcarman.clew.model.apps.AppPermission;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Clew's configuration properties, bound from the {@code clew.} prefix.
 *
 * @param server what the server reports about itself: its identity and its instructions
 * @param http the HTTP transport
 * @param encryption the secret keys that seal what clew hands to clients: {@code requestState}
 *     tokens and event cursors
 * @param replay journaled replay: the limits on {@code requestState} tokens
 * @param tasks tasks: how long they live, how they are polled and leased, and this node's ID
 * @param banner the startup banner
 * @param tools tool calls: whether arguments and results are checked against their schemas
 * @param observability what clew's observations record beyond the semantic conventions' defaults
 * @param apps MCP Apps: how views are listed, cached, versioned and reloaded, and their metadata
 * @param skills Skills: where the skill folders are found and how long a client may cache them
 * @param events Events (beta): whether they are served, and how they are kept and polled
 */
@ConfigurationProperties("clew")
public record ClewProperties(
    @DefaultValue Server server,
    @DefaultValue Http http,
    @DefaultValue Encryption encryption,
    @DefaultValue Replay replay,
    @DefaultValue Tasks tasks,
    @DefaultValue Banner banner,
    @DefaultValue Tools tools,
    @DefaultValue Observability observability,
    @DefaultValue Apps apps,
    @DefaultValue Skills skills,
    @DefaultValue Events events) {

  /**
   * Skills: folders holding a {@code SKILL.md}, served as {@code skill://} resources and listed by
   * {@code skills/list}. A skill is any folder under a location that holds {@code SKILL.md}; its
   * path is the folder's path below the location.
   *
   * @param locations the Spring resource locations whose folders hold the skills, {@code
   *     classpath*:skills/} by default, each starting with {@code classpath*:}, {@code classpath:}
   *     or {@code file:}. A {@code classpath:} or {@code classpath*:} location whose path is {@code
   *     skills/} serves only the application's own skills: those in a filesystem directory, in the
   *     boot jar's {@code BOOT-INF/classes} or a war's {@code WEB-INF/classes}, or in the jar
   *     holding the application's main class, never those inside another jar. Every other location
   *     is taken whole, jars included. In a native image, classpath locations are fixed at build
   *     time; {@code file:} locations are read at startup
   * @param ttl how long a client may cache a skill result or a skill file, five minutes by default;
   *     0 or more, and 0 in development keeps hosts from caching between restarts
   */
  public record Skills(
      @DefaultValue("classpath*:skills/") List<String> locations,
      @DefaultValue("5m") Duration ttl) {

    /**
     * Rejects a negative ttl.
     *
     * @throws IllegalArgumentException if {@code ttl} is negative
     */
    public Skills {
      if (ttl.isNegative()) {
        throw new IllegalArgumentException(
            "clew.skills.ttl is %s; set it to 0 or more".formatted(ttl));
      }
    }
  }

  /**
   * Events (beta): the records with {@code @ClewEvent}, which clients list, poll and get pushed. A
   * bound that is not positive fails startup.
   *
   * @param enabled whether clew serves events; {@code false} by default, because the extension it
   *     implements is itself a beta
   * @param store which store keeps the published events: {@code memory}, {@code redis}, {@code
   *     jdbc}, {@code kafka} or {@code nats}. When unset, Redis if {@code clew-event-redis} is on
   *     the classpath, else JDBC if {@code clew-event-jdbc} is, else Kafka if {@code
   *     clew-event-kafka} is, else NATS if {@code clew-event-nats} is, else memory. A blank value
   *     fails startup. The application's own {@code EventStore} bean replaces it
   * @param retention how long an event is kept, one hour by default, unless its annotation says; at
   *     least twice the poll interval
   * @param pollInterval how long a client is asked to wait between polls, 30 seconds by default,
   *     unless the event's annotation says
   * @param defaultMaxEvents the most events one poll returns to a client that does not say, 100 by
   *     default; at most {@code maxEvents}
   * @param maxEvents the most events one poll returns, whatever the client asks for, 1000 by
   *     default
   * @param scanLimit the most stored events one poll reads, whether they match or not, 10,000 by
   *     default
   * @param trimInterval how often events older than their retention are removed, one minute by
   *     default
   * @param memory the in-memory store
   * @param push how events are pushed to the clients that keep a stream open
   */
  public record Events(
      @DefaultValue("false") boolean enabled,
      EventStoreType store,
      @DefaultValue("1h") Duration retention,
      @DefaultValue("30s") Duration pollInterval,
      @DefaultValue("100") int defaultMaxEvents,
      @DefaultValue("1000") int maxEvents,
      @DefaultValue("10000") int scanLimit,
      @DefaultValue("1m") Duration trimInterval,
      @DefaultValue Memory memory,
      @DefaultValue Push push) {

    /**
     * Rejects a bound that is not positive, and a default above the maximum.
     *
     * @throws IllegalArgumentException naming the property
     */
    public Events {
      requirePositive("retention", retention);
      requirePositive("poll-interval", pollInterval);
      requirePositive("default-max-events", defaultMaxEvents);
      requirePositive("max-events", maxEvents);
      requirePositive("scan-limit", scanLimit);
      requirePositive("trim-interval", trimInterval);
      if (defaultMaxEvents > maxEvents) {
        throw new IllegalArgumentException(
            "clew.events.default-max-events is %d, more than clew.events.max-events, which is %d"
                .formatted(defaultMaxEvents, maxEvents));
      }
    }

    /**
     * The in-memory store.
     *
     * @param capacity the most events it keeps of each name, 10,000 by default; the oldest go first
     */
    public record Memory(@DefaultValue("10000") int capacity) {

      /**
       * Rejects a capacity that is not positive.
       *
       * @throws IllegalArgumentException if {@code capacity} is less than 1
       */
      public Memory {
        requirePositive("memory.capacity", capacity);
      }
    }

    /**
     * Push delivery: a client keeps an {@code events/stream} request open, and gets each event as
     * it comes. Only the events clew stores are pushed; one that a source supplies is polled.
     *
     * @param enabled whether events are pushed; {@code true} by default. Without it {@code
     *     events/stream} is answered as unsupported, and clients poll
     * @param readInterval how often each node reads the store for new events of each event name
     *     that it has a stream of, one second by default; however many streams there are
     * @param heartbeat how long a stream is quiet before it sends a heartbeat, 30 seconds by
     *     default; keep it below the time after which a proxy or load balancer closes a quiet
     *     connection. A client may ask for a shorter one, down to 5 seconds, but not for a longer
     *     one. The access bean is asked again as often
     * @param maxDuration the longest a stream stays open, one hour by default, after which its
     *     client opens the next one; each ends up to a tenth earlier, at random. A stream ends
     *     before that when the caller's access token expires. If that time is not known, as for an
     *     opaque token, this is what bounds how long an expired one keeps working
     * @param maxStreams the most streams each node keeps open, 4000 by default; keep it below what
     *     the web server allows in connections
     * @param maxStreamsPerCaller the most streams one caller has open on each node, 100 by default;
     *     anonymous callers cannot be told apart, so only {@code maxStreams} applies to them
     * @param maxCatchUps the most streams on each node that read the store for themselves at the
     *     same time, 4 by default: those that open with an old cursor, or have fallen far behind.
     *     Each read may take a connection that the application's own work needs too
     * @param bufferSize about how much of the newest events each node keeps in memory for each
     *     event name that has a stream open, 4 MB by default. A client that comes back soon is
     *     served from it. Text outside Latin-1 takes up to twice as much. With 0 only what was read
     *     last is kept
     */
    public record Push(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("1s") Duration readInterval,
        @DefaultValue("30s") Duration heartbeat,
        @DefaultValue("1h") Duration maxDuration,
        @DefaultValue("4000") int maxStreams,
        @DefaultValue("100") int maxStreamsPerCaller,
        @DefaultValue("4") int maxCatchUps,
        @DefaultValue("4MB") DataSize bufferSize) {

      /** The longest time; a little more no longer fits in a count of nanoseconds. */
      private static final int MOST_DAYS = 100_000;

      /**
       * Rejects a bound that is not positive, a time too long to be counted, a heartbeat under 5
       * seconds, and a negative size.
       *
       * @throws IllegalArgumentException naming the property
       */
      public Push {
        requirePositive("push.read-interval", readInterval);
        requireCountable("push.read-interval", readInterval);
        if (heartbeat.compareTo(StreamLimits.LEAST_HEARTBEAT) < 0) {
          throw new IllegalArgumentException(
              "clew.events.push.heartbeat is %s; set it to at least %d seconds"
                  .formatted(heartbeat, StreamLimits.LEAST_HEARTBEAT.toSeconds()));
        }
        requireCountable("push.heartbeat", heartbeat);
        requirePositive("push.max-duration", maxDuration);
        requireCountable("push.max-duration", maxDuration);
        requirePositive("push.max-streams", maxStreams);
        requirePositive("push.max-streams-per-caller", maxStreamsPerCaller);
        requirePositive("push.max-catch-ups", maxCatchUps);
        if (bufferSize.isNegative()) {
          throw new IllegalArgumentException(
              "clew.events.push.buffer-size is %s; set it to 0 or more".formatted(bufferSize));
        }
      }

      private static void requireCountable(String property, Duration value) {
        if (value.compareTo(Duration.ofDays(MOST_DAYS)) > 0) {
          throw new IllegalArgumentException(
              "clew.events.%s is %s; set it to at most %d days"
                  .formatted(property, value, MOST_DAYS));
        }
      }
    }

    private static void requirePositive(String property, Duration value) {
      if (!value.isPositive()) {
        throw notPositive(property, value);
      }
    }

    private static void requirePositive(String property, int value) {
      if (value < 1) {
        throw notPositive(property, value);
      }
    }

    private static IllegalArgumentException notPositive(String property, Object value) {
      return new IllegalArgumentException(
          "clew.events.%s is %s; set it to more than 0".formatted(property, value));
    }
  }

  /**
   * MCP Apps: the views tools link to with {@code @ClewApp}. A view no method declares is loaded
   * from {@code classpath:ui/<path>.html}, where {@code <path>} is its URI after {@code ui://}.
   *
   * @param listing which clients {@code tools/list} shows the tools only a view calls: {@code all},
   *     the default, lists every tool to every client, because a host that renders views need not
   *     declare the {@code io.modelcontextprotocol/ui} extension; {@code filtered} lists them, and
   *     lists views, only to a client that declares it, which suits deployments whose hosts all
   *     declare it. {@code all} departs on purpose from the Apps spec's SHOULD to check client
   *     capabilities before registering UI-enabled tools
   * @param versionedUris whether each file view is served under its URI plus {@code ?v=} and the
   *     first 12 hex digits of the SHA-256 of its content, so a host never shows a stale copy;
   *     {@code false} by default, because the host tested, basic-host, re-read the view on reload,
   *     and off while reloading. Method views are never versioned
   * @param ttl how long a host may cache a file view's content, one hour by default; zero while
   *     reloading
   * @param reload whether a file view is read again on every {@code resources/read}, for
   *     development; {@code false} by default. It also sets the cache lifetime to zero and turns
   *     versioning off
   * @param sizeWarning the size above which a file view logs a warning at startup, since hosts
   *     fetch a view whole; 1MB by default, and 0 turns the warning off. A negative size fails
   *     startup
   * @param defaults the metadata of every view, which a view's own value replaces field by field
   * @param views each view's own title, description and metadata, keyed by its path, the URI after
   *     {@code ui://}, in brackets: {@code clew.apps.views.[labyrinth/map].title}. A key that names
   *     no view fails startup. A value replaces the default for its field; lists are not merged
   */
  public record Apps(
      @DefaultValue("all") AppListing listing,
      @DefaultValue("false") boolean versionedUris,
      @DefaultValue("1h") Duration ttl,
      @DefaultValue("false") boolean reload,
      @DefaultValue("1MB") DataSize sizeWarning,
      @DefaultValue Defaults defaults,
      Map<String, View> views) {

    /** An unset map of views is an empty one; the map keeps its order. */
    public Apps {
      views = views == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(views));
    }
  }

  /**
   * One view's own title, description and metadata; an unset field takes the default from {@code
   * clew.apps.defaults}, and is omitted if that is unset too.
   *
   * @param title the view's title in {@code resources/list}; file views only, as a method view's
   *     comes from its annotation
   * @param description the view's description in {@code resources/list}; file views only
   * @param csp the origins the view may reach, beyond the host's restrictive default
   * @param permissions the browser permissions the view asks for: {@code camera}, {@code
   *     microphone}, {@code geolocation} and {@code clipboard-write}. An unknown name fails startup
   * @param domain the host-specific sandbox domain the view runs on
   * @param prefersBorder whether the view prefers the host to draw a border around it
   */
  public record View(
      String title,
      String description,
      Csp csp,
      Set<AppPermission> permissions,
      String domain,
      Boolean prefersBorder) {}

  /**
   * The metadata of every view, which a view's own value replaces field by field; no title or
   * description, which belong to one view.
   *
   * @param csp the origins every view may reach, beyond the host's restrictive default
   * @param permissions the browser permissions every view asks for: {@code camera}, {@code
   *     microphone}, {@code geolocation} and {@code clipboard-write}. An unknown name fails startup
   * @param domain the host-specific sandbox domain the views run on
   * @param prefersBorder whether the views prefer the host to draw a border around them
   */
  public record Defaults(
      Csp csp, Set<AppPermission> permissions, String domain, Boolean prefersBorder) {}

  /**
   * The origins a view may reach, beyond the host's restrictive default. Each list is one field: a
   * view's own list replaces the default list whole.
   *
   * @param connectDomains origins the view may connect to ({@code fetch}, WebSocket)
   * @param resourceDomains origins the view may load scripts, styles, images and fonts from
   * @param frameDomains origins the view may embed as frames
   * @param baseUriDomains origins allowed as the view's base URI
   */
  public record Csp(
      List<String> connectDomains,
      List<String> resourceDomains,
      List<String> frameDomains,
      List<String> baseUriDomains) {}

  /**
   * Observability.
   *
   * @param recordClientAddress whether each request's span carries {@code client.address} and
   *     {@code client.port}; {@code false} by default, because a client's IP address is personal
   *     data. They go on spans only, never on metrics. Behind a proxy, set {@code
   *     server.request.header.forwarded.strategy} so they describe the real client
   */
  public record Observability(@DefaultValue("false") boolean recordClientAddress) {}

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
   * The secret keys that seal what clew hands to clients: the {@code requestState} tokens a request
   * waiting for input is resumed with, and event cursors. Keep them in a secret manager or an
   * environment variable, never in version control. An application's own {@code EncryptionKeys}
   * bean replaces both properties, which are then not read.
   *
   * <p>Configure {@code activeKey} for more than one node, or for restarts that must not strand
   * waiting requests or event cursors; with none, an ephemeral key is generated at startup. A key
   * that leaked is removed at once, never moved to {@code previousKeys}.
   *
   * @param activeKey the key that seals new tokens ({@code clew.encryption.active-key}): standard
   *     base64 of exactly 32 bytes, generated with {@code openssl rand -base64 32}. A blank key
   *     fails startup. When it and {@code previousKeys} are both unset (absent, not blank), an
   *     ephemeral key is generated at startup: tokens then open only in this process, so requests
   *     waiting for input and event cursors do not survive a restart or work across nodes, and a
   *     handler that takes a {@code ClewInteractiveContext} logs a warning
   * @param previousKeys keys that still open tokens sealed before a rotation, in the same format;
   *     they need an {@code activeKey}
   */
  public record Encryption(String activeKey, @DefaultValue List<String> previousKeys) {

    /** Never prints a key: only whether one is set, and how many previous keys there are. */
    @Override
    public String toString() {
      return "Encryption[activeKey=%s, previousKeys=%d]"
          .formatted(
              activeKey == null || activeKey.isBlank() ? "unset" : "set",
              previousKeys == null ? 0 : previousKeys.size());
    }
  }

  /**
   * Journaled replay: the {@code requestState} tokens a request waiting for input is resumed with.
   *
   * @param tokenTtl how long a token stays valid after it is issued, ten minutes by default; must
   *     be positive
   * @param maxJournalSize the largest journal a round may build, 64KB by default; must be positive
   *     and at most {@code Integer.MAX_VALUE} bytes
   */
  public record Replay(
      @DefaultValue("10m") Duration tokenTtl, @DefaultValue("64KB") DataSize maxJournalSize) {}

  /**
   * Tasks: the long-running calls of {@code @ClewTask} tools, which a client polls.
   *
   * @param ttl how long a task is kept after it is created, one hour by default; must be positive
   *     and at most 365 days
   * @param pollInterval how often a client is told to poll, one second by default; must be positive
   * @param leaseDuration how long a node's claim on a task lasts without renewal, 30 seconds by
   *     default; must be positive. A task whose lease lapses is taken over by another node
   * @param heartbeatInterval how often a node renews the leases it holds and looks for tasks a lost
   *     node left, 10 seconds by default; must be positive and at most half of {@code
   *     leaseDuration}
   * @param maxJournalSize the largest journal a task may build, 1MB by default; must be positive
   *     and at most {@code Integer.MAX_VALUE} bytes
   * @param nodeId this node's name in the leases it holds, which must be unique across the cluster;
   *     when unset, a random one is generated at startup. It must not be blank, and must be at most
   *     255 characters
   * @param store which store keeps the tasks: {@code memory}, {@code redis} or {@code jdbc}. When
   *     unset, Redis if {@code clew-task-redis} is on the classpath, else JDBC if {@code
   *     clew-task-jdbc} is, else memory. A blank value fails startup. A durable store needs its
   *     connection: a Redis connection factory or a {@code DataSource}
   * @param maxRunning the most task executions this node runs at once, 256 by default; at least 1.
   *     A task created or resumed beyond it is stored with no lease and does not run here; a node
   *     with room claims it within {@code heartbeatInterval}, or at the next read, whatever its
   *     takeover policy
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
      TaskStoreType store,
      @DefaultValue("256") int maxRunning,
      @DefaultValue("1s") Duration statusInterval,
      @DefaultValue("5") int maxAttempts,
      @DefaultValue("10000") int maxActive,
      @DefaultValue("100") int maxActivePerOwner) {}

  /** The stores that can keep events, as {@code clew.events.store} names them, in any case. */
  public enum EventStoreType {
    /** This node's memory: per node, and lost on restart. */
    MEMORY,
    /** Redis, through {@code clew-event-redis}. */
    REDIS,
    /** The application's database, through {@code clew-event-jdbc}. */
    JDBC,
    /** Kafka, through {@code clew-event-kafka}. */
    KAFKA,
    /** NATS JetStream, through {@code clew-event-nats}. */
    NATS
  }

  /** The stores that can keep tasks, as {@code clew.tasks.store} names them, in any case. */
  public enum TaskStoreType {
    /** This node's memory: single-node, and lost on restart. */
    MEMORY,
    /** Redis, through {@code clew-task-redis}. */
    REDIS,
    /** A relational database, through {@code clew-task-jdbc}. */
    JDBC
  }

  /**
   * Returns {@code size} in bytes as an {@code int}, for a size that a component holds as one.
   *
   * @param size the configured size
   * @param property the property's name, for the message
   * @return the size in bytes
   * @throws IllegalArgumentException naming {@code property}, if the size is not positive or is
   *     over {@code Integer.MAX_VALUE} bytes
   */
  static int intBytes(DataSize size, String property) {
    long bytes = size.toBytes();
    if (bytes <= 0 || bytes > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(
          "%s must be positive and at most %d bytes, but is %d bytes"
              .formatted(property, Integer.MAX_VALUE, bytes));
    }
    return (int) bytes;
  }
}
