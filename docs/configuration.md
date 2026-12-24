# Configuration

Every clew setting is a `clew.*` property. They bind to `@ConfigurationProperties` records, so
Spring Boot's relaxed binding applies (`clew.tasks.max-running`, `CLEW_TASKS_MAXRUNNING`) and your
IDE completes them from the configuration metadata the autoconfigure module ships. A value that
breaks its rule fails startup, naming the property.

Clew's transports, stores and OAuth2 resource server are configured by these properties alone;
the encryption keys can also come from [a bean](guides/elicitation.md#the-encryption-key). A
duration is written as Spring Boot writes one (`30s`, `5m`, `PT1H`) and a size as `4MB`.

## Server

What the server reports about itself. See [Getting
Started](guides/getting-started.md#describing-the-server).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.server.name` | `String` | none | The server name; when unset, spring.application.name, or clew-server if that is unset too. |
| `clew.server.version` | `String` | none | The server version. When unset, the version of the application's build-info (Spring Boot's BuildProperties) if there is one, else 0.0.0. |
| `clew.server.title` | `String` | none | An optional human-readable title. |
| `clew.server.instructions` | `String` | none | What server/discover tells clients about using this server; none by default, and a blank value counts as none. |
| `clew.server.include-server-info` | `boolean` | `true` | Whether every response carries the server's identity in `_meta["io.modelcontextprotocol/serverInfo"]`. |
| `clew.server.icons` | `List<Icon>` | none | The server's icons, sent in the server's identity (serverInfo.icons); none by default. They appear in the server/discover result only. At most 8, each with a src that is an https: URI or a data:image/ URI, or startup fails. |
| `clew.server.icons[].src` | `String` | none | Required: the icon's location, an https: URI with a host and no user information, or a non-empty data:image/... URI that embeds the image, at most 64 KiB in UTF-8. Clients render an SVG image, which can carry script; clew does not sanitise it. |
| `clew.server.icons[].mime-type` | `String` | none | The icon's MIME type, such as image/png; none by default. |
| `clew.server.icons[].sizes` | `List<String>` | none | The sizes the icon is available in, each &lt;width&gt;x&lt;height&gt; in positive whole numbers, such as 48x48, or any; none by default. |
| `clew.server.icons[].theme` | `light, dark or default` | none | The theme the icon is meant for: light, dark or default (not stated), in any case; not stated by default. |

## HTTP transport

See [Transports](guides/transports.md#streamable-http).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.http.path` | `String` | `/mcp` | The endpoint path; must start with a slash. The controller maps clew.http.path itself. |
| `clew.http.allowed-origins` | `List<String>` | none | The exact Origin values to accept, each scheme://host with an optional :port and nothing else, in lower case and without the scheme's default port, as a browser sends it; empty means loopback only. |
| `clew.http.max-request-bytes` | `DataSize` | `4MB` | The largest request body accepted; at most 2147483646 bytes. |
| `clew.http.request-timeout` | `Duration` | `5m` | How long a request may run; zero means no timeout. |

## stdio transport

See [Transports](guides/transports.md#serving-over-stdio).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.stdio.enabled` | `boolean` | `true` | Whether the stdio transport runs when clew-stdio is on the classpath and the application is not a web application; adding the stdio starter is the opt-in. When unset, it is off inside a @SpringBootTest context. |
| `clew.stdio.max-message-bytes` | `DataSize` | `4MB` | The longest line accepted on standard input; a longer one is answered with -32600. At most 2147483646 bytes. |
| `clew.stdio.shutdown-grace` | `Duration` | `10s` | How long requests still running when standard input ends may take to answer before they are cancelled; must be positive. |

## Encryption

The secret keys that seal what clew hands to clients: `requestState` tokens and event cursors. See
[Elicitation](guides/elicitation.md#the-encryption-key).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.encryption.active-key` | `String` | none | Secret: the key that seals what clew hands to clients, requestState tokens and event cursors. Keep it in a secret manager or an environment variable, never in version control. Standard base64 of exactly 32 bytes (openssl rand -base64 32). When it and clew.encryption.previous-keys are both unset, an ephemeral key is generated at startup (a blank key fails startup): tokens then open only in this process, so requests waiting for input and event cursors do not survive a restart or work across nodes. Configure one for more than one node, or for restarts that must not strand them. An application's own EncryptionKeys bean replaces both properties. |
| `clew.encryption.previous-keys` | `List<String>` | none | Secret: keys that still open the requestState tokens and event cursors sealed before a rotation, in the same format as the active key; they need an active key. Keep them where the active key is kept, never in version control. Counted from when every server has the new active key, keep an old key for one clew.replay.token-ttl, or for the longest event retention if that is longer; with events from an application's own source, for as long as a client may go between polls. Without it a paused tool call cannot be resumed, and an event cursor starts again from now, truncated. Never put a leaked key here: remove it at once. |

## Replay

The `requestState` tokens a request waiting for input is resumed with. See
[Elicitation](guides/elicitation.md#how-a-call-replays).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.replay.token-ttl` | `Duration` | `10m` | How long a requestState token stays valid after it is issued; must be positive. |
| `clew.replay.max-journal-size` | `DataSize` | `64KB` | The largest journal a round may build; must be positive and at most 2147483647 bytes. |

## Tasks

See [Tasks and Task Stores](guides/tasks.md). The Redis and JDBC store properties are in the next
two sections.

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.tasks.ttl` | `Duration` | `1h` | How long a task is kept after it is created; must be positive and at most 365 days. |
| `clew.tasks.poll-interval` | `Duration` | `1s` | How often a client is told to poll; must be positive. |
| `clew.tasks.lease-duration` | `Duration` | `30s` | How long a node's claim on a task lasts without renewal; must be positive. A task whose lease lapses is taken over by another node. |
| `clew.tasks.heartbeat-interval` | `Duration` | `10s` | How often a node renews the leases it holds and looks for tasks a lost node left; must be positive and at most half of clew.tasks.lease-duration; node clocks must agree within the lease duration minus this. |
| `clew.tasks.max-journal-size` | `DataSize` | `1MB` | The largest journal a task may build; must be positive and at most 2147483647 bytes. |
| `clew.tasks.node-id` | `String` | none | This node's name in the leases it holds; it must be unique across the cluster, must not be blank, and must be at most 255 characters. When unset, a random one is generated at startup. |
| `clew.tasks.store` | `memory, redis or jdbc` | none | Which store keeps the tasks: memory, redis or jdbc. When unset, Redis if clew-task-redis is on the classpath, else JDBC if clew-task-jdbc is, else memory. A blank value fails startup. A durable store needs its connection: a Redis connection factory or a DataSource. |
| `clew.tasks.max-running` | `int` | `256` | The most task executions this node runs at once; at least 1. A task created or resumed beyond it is stored with no lease and does not run here; a node with room claims it within clew.tasks.heartbeat-interval, or at the next read, whatever its takeover policy. |
| `clew.tasks.status-interval` | `Duration` | `1s` | The least time between an execution's progress status messages; must be positive. |
| `clew.tasks.max-attempts` | `int` | `5` | The most times a task is started; at least 1. Its first execution counts, and so does every start after it ran: crashes and graceful restarts both count, input rounds do not. A start past the limit fails the task with "Task exceeded its attempts" instead of running it. |
| `clew.tasks.max-active` | `int` | `10000` | The most active tasks, neither terminal nor expired, across the cluster; at least 1. A task tool call over it fails with JSON-RPC error -32000 "Too many active tasks", and no task is stored. A node never passes it; calls racing on other nodes at the same instant can, by about one per node. Finished tasks do not count. |
| `clew.tasks.max-active-per-owner` | `int` | `100` | The most active tasks of one owner; at least 1. The anonymous tasks count as one owner. Over it, a call fails as over clew.tasks.max-active. |

### Redis task store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.tasks.redis.key-prefix` | `String` | `{clew:tasks}:` | What every Redis key of the task store starts with, when clew-task-redis keeps the tasks: tasks are at &lt;prefix&gt;task:&lt;id&gt;. It carries a Redis Cluster hash tag, so all the store's keys share one slot; a prefix without a non-empty {...} is wrapped in braces. |

### JDBC task store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.tasks.jdbc.table-name` | `String` | `clew_task` | The table that keeps the tasks, when clew-task-jdbc keeps them: an identifier, optionally schema-qualified. Create it from the schema script for your database; clew never runs DDL. |

## Tools

See [Tools](guides/tools.md#validation).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.tools.validate-input` | `boolean` | `true` | Whether each tool call's arguments are checked against the tool's advertised input schema before they are bound. A call that breaks it gets an isError result listing the violations, and the tool never runs. |
| `clew.tools.validate-output` | `boolean` | `false` | Whether each structured tool result is checked against the tool's output schema; meant for tests and CI. A result that breaks it becomes an isError result, "Tool result does not match its output schema", and a warning names the tool. |

## Apps

MCP Apps views. See [Apps](guides/apps.md).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.apps.listing` | `all or filtered` | `all` | Which clients `tools/list` shows the tools only a view calls, and `resources/list` the views: all lists them to every client; filtered only to a client that declares the io.modelcontextprotocol/ui extension. The default is all because a host that renders views need not declare the extension (basic-host declares it on no request); filtered suits deployments whose hosts all declare it. |
| `clew.apps.versioned-uris` | `boolean` | `false` | Whether each file view is served under its URI plus ?v= and the first 12 hex digits of the SHA-256 of its content, so a host never shows a stale copy. Off by default, because the host tested, basic-host, read the view again after a restart; off while reloading. Method views are never versioned. |
| `clew.apps.ttl` | `Duration` | `1h` | How long a host may cache a file view's content; zero while reloading. |
| `clew.apps.reload` | `boolean` | `false` | Whether a file view is read again on every resources/read, for development. It also sets the cache lifetime to zero and turns versioning off. |
| `clew.apps.size-warning` | `DataSize` | `1MB` | The size above which a file view logs a warning at startup, since hosts fetch a view whole; 0 turns the warning off, and a negative size fails startup. |
| `clew.apps.views.[<path>].title` | `String` | none | The view's title in resources/list; file views only. The key is the view's path, its URI after ui://, in brackets. A key that names no view fails startup. |
| `clew.apps.views.[<path>].description` | `String` | none | The view's description in resources/list; file views only. |
| `clew.apps.views.[<path>].csp.connect-domains` | `List<String>` | none | Origins the view may connect to (fetch, WebSocket), beyond the host's restrictive default. |
| `clew.apps.views.[<path>].csp.resource-domains` | `List<String>` | none | Origins the view may load scripts, styles, images and fonts from. |
| `clew.apps.views.[<path>].csp.frame-domains` | `List<String>` | none | Origins the view may embed as frames. |
| `clew.apps.views.[<path>].csp.base-uri-domains` | `List<String>` | none | Origins allowed as the view's base URI. |
| `clew.apps.views.[<path>].permissions` | `Set<AppPermission>` | none | The browser permissions the view asks for: camera, microphone, geolocation and clipboard-write. An unknown name fails startup. |
| `clew.apps.views.[<path>].domain` | `String` | none | The host-specific sandbox domain the view runs on; one value suits one host. |
| `clew.apps.views.[<path>].prefers-border` | `Boolean` | none | Whether the view prefers the host to draw a border around it. |
| `clew.apps.defaults.*` | | none | The same fields as a view's, but title and description, for every view. A view's own value replaces the default for its field; lists are not merged. |

## Skills

Agent Skills served from folders. See [Skills](guides/skills.md).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.skills.locations` | `List<String>` | `classpath*:skills/` | The Spring resource locations whose folders hold the skills, each starting with classpath*:, classpath: or file:; a skill is any folder holding SKILL.md, and its path is the folder's path below the location. A classpath: or classpath*: location whose path is skills/ serves only the application's own skills, those in a filesystem directory, in the boot jar's BOOT-INF/classes or a war's WEB-INF/classes, or in the jar holding the application's main class, never those inside another jar; every other location is taken whole, jars included. In a native image, classpath locations are fixed at build time; file: locations are read at startup. |
| `clew.skills.ttl` | `Duration` | `5m` | How long a client may cache a skill result or a skill file; 0 or more, and 0 in development keeps hosts from caching between restarts. A negative value fails startup. |

## Events

MCP events, a beta feature. See [Events](guides/events.md). The `clew.events.push` properties are for
[push](guides/events.md#push). The properties of the Redis, JDBC,
Kafka and NATS stores are in the next four sections.

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.events.enabled` | `boolean` | `false` | Beta: whether clew serves the application's @ClewEvent records to clients, which poll for them or have them pushed. Off by default, because the extension it implements is itself a beta. |
| `clew.events.store` | `memory, redis, jdbc, kafka or nats` | none | Which store keeps the published events: memory, which is per node and lost on restart, redis, jdbc, kafka or nats. When unset, Redis if clew-event-redis is on the classpath, else JDBC if clew-event-jdbc is, else Kafka if clew-event-kafka is, else NATS if clew-event-nats is, else memory. A blank value fails startup. Redis needs a Redis connection factory; JDBC needs a DataSource and its transaction manager; Kafka needs spring.kafka.* and a topic for each event; NATS needs a Connection bean and a stream for each event. The application's own EventStore bean replaces it. |
| `clew.events.retention` | `Duration` | `1h` | How long a published event is kept, unless its annotation says; must be positive and at least twice the event's poll interval. |
| `clew.events.poll-interval` | `Duration` | `30s` | How long a client is asked to wait between polls, unless the event's annotation says; must be positive. |
| `clew.events.default-max-events` | `int` | `100` | The most events one poll returns to a client that does not say; at least 1 and at most clew.events.max-events. |
| `clew.events.max-events` | `int` | `1000` | The most events one poll returns, whatever the client asks for; at least 1. |
| `clew.events.scan-limit` | `int` | `10000` | The most stored events one poll reads, whether they match the subscription or not; at least 1. |
| `clew.events.trim-interval` | `Duration` | `1m` | How often events older than their retention are removed from the store; must be positive. |
| `clew.events.memory.capacity` | `int` | `10000` | The most events the in-memory store keeps of each name; at least 1. The oldest go first. |
| `clew.events.push.enabled` | `boolean` | `true` | Whether published events are also pushed, to the clients that keep an events/stream request open. Without it, clients poll. |
| `clew.events.push.read-interval` | `Duration` | `1s` | How often each node reads the store for new events of each event name that it has a stream of, whatever the number of streams; must be positive. |
| `clew.events.push.heartbeat` | `Duration` | `30s` | How long a stream is quiet before it sends a heartbeat; at least 5s. Keep it below the time after which a proxy or load balancer closes a quiet connection. A client may ask for a shorter one, down to 5 seconds, but not for a longer one. The access bean is asked again as often. |
| `clew.events.push.max-duration` | `Duration` | `1h` | The longest a stream stays open, after which its client opens the next one; must be positive. Each stream ends up to a tenth earlier, at random, so that not all clients come back at once, and no later than the caller's access token expires, if that time is known. |
| `clew.events.push.max-streams` | `int` | `4000` | The most streams each node keeps open; at least 1. A stream may hold a connection of its own, so keep this well below what the web server accepts. |
| `clew.events.push.max-streams-per-caller` | `int` | `100` | The most streams one caller has open on each node; at least 1. Anonymous callers cannot be told apart, so only clew.events.push.max-streams applies to them. |
| `clew.events.push.max-catch-ups` | `int` | `4` | The most streams on each node that read the store for themselves at the same time, because they open with an old cursor or have fallen far behind; at least 1. The others wait their turn. With JDBC each read takes a connection of the pool, so keep this well below its size. |
| `clew.events.push.buffer-size` | `DataSize` | `4MB` | About how much of the newest events each node keeps in memory for each event name that has a stream open; 0 keeps only what was read last. A client that comes back soon is served from it. At worst a node keeps this size times the number of event names with an open stream, and about twice that for text outside Latin-1: lower it for many event names on a small heap. |

### Redis event store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.events.redis.key-prefix` | `String` | `clew:events:` | What every Redis key of the event store starts with, when clew-event-redis keeps the events: each event name has one stream, at &lt;prefix&gt;&lt;name&gt;. Redis must be 7.0 or later. |

### JDBC event store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.events.jdbc.read-timeout` | `Duration` | `30s` | How long a read of the event store may take, when clew-event-jdbc keeps the events, before clew asks the database to end it; whole seconds, at least 1s. It does not limit publishing. |
| `clew.events.jdbc.table-prefix` | `String` | `clew_` | What the names of the two event tables start with, when clew-event-jdbc keeps the events: an identifier, optionally schema-qualified. Create the tables from the schema script for your database; clew never runs DDL. |

### Kafka event store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.events.kafka.topic-prefix` | `String` | `clew.events.` | What the name of every Kafka topic of the event store starts with, when clew-event-kafka keeps the events: each event name has one topic, &lt;prefix&gt;&lt;name&gt;. Create the topics with one partition and message.timestamp.type=LogAppendTime; clew never creates one. |

### NATS event store

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.events.nats.subject-prefix` | `String` | `clew.events.` | What the subject of every NATS stream of the event store starts with, when clew-event-nats keeps the events: each event name has one stream, whose only subject is &lt;prefix&gt;&lt;name&gt;. Create the streams with allow_direct; clew never creates one. NATS must be 2.11 or later. |

## Observability

What clew's observations record. See [Observability](guides/observability.md#client-address).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.observability.record-client-address` | `boolean` | `false` | Whether each request's span carries `client.address` and `client.port`. Off by default, because a client's IP address is personal data. They go on spans only, never on metrics. Behind a proxy, set the server's forwarded-header strategy so they describe the real client. |

## Banner

The startup banner.

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.banner.enabled` | `boolean` | `true` | Whether to log the startup banner when the application has started. |

With [MCP Apps](guides/apps.md) views, the banner has an `apps` row naming them by path; with
[skills](guides/skills.md), a `skills` row naming them by path, such as
`skills 2  labyrinth-guide, labyrinth-guide/expedition-planning`; with
[events](guides/events.md), an `events` row with their count and their store. See
[At startup](guides/getting-started.md#at-startup) for the other rows.

## OAuth2 resource server

With `clew-oauth2` on the classpath. See [Security](guides/security.md).

| Property | Type | Default | Meaning |
|---|---|---|---|
| `clew.oauth2.resource` | `String` | none | This server's resource identifier (RFC 8707), which every token's aud must contain exactly: an absolute https URI, or http on localhost or 127.0.0.1. Required with clew-oauth2. |
| `clew.oauth2.authorization-servers` | `List<String>` | none | The authorization servers whose tokens this server accepts, listed in the protected resource metadata; when unset, spring.security.oauth2.resourceserver.jwt.issuer-uri. |
| `clew.oauth2.scopes` | `List<String>` | none | The scopes the protected resource metadata and the WWW-Authenticate challenges advertise; each without whitespace, quotes or backslashes. |
| `clew.oauth2.identity-claims` | `List<String>` | none | The token claims copied into the caller's ClewIdentity; none when unset. |

## Spring properties clew reads

- `spring.application.name`: the server name when `clew.server.name` is unset.
- `spring.security.oauth2.resourceserver.jwt.issuer-uri` and `jwk-set-uri`: Boot builds the
  `JwtDecoder` from them; `issuer-uri` is also the default of `clew.oauth2.authorization-servers`.
- `spring.kafka.*`: the [Kafka event store](guides/events.md#kafka) makes its own clients from them.
- `spring.mvc.servlet.path`: the servlet path the MCP endpoint sits below.
- `spring.main.web-application-type`: the stdio starter defaults it to `none`.
- `management.observations.enable.*`, `management.metrics.enable.*`,
  `management.metrics.distribution.*` and `management.auditevents.enabled`: see
  [Observability](guides/observability.md).
- `server.request.header.forwarded.strategy` and `management.otlp.metrics.export.base-time-unit`:
  see [Client address](guides/observability.md#client-address) and
  [Prometheus and OTLP](guides/observability.md#prometheus-and-otlp).

`clew.http.request-timeout` replaces `spring.mvc.async.request-timeout` for the MCP endpoint.
