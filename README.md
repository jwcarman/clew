<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo/lockup-dark.svg">
    <img alt="clew" src="docs/assets/logo/lockup.svg" width="420">
  </picture>
</h1>

[![CI](https://github.com/jwcarman/clew/actions/workflows/maven.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/maven.yml)
[![Conformance](https://github.com/jwcarman/clew/actions/workflows/conformance.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/conformance.yml)
[![Maven Central](https://img.shields.io/maven-central/v/org.jwcarman.clew/clew-streamable-http-spring-boot-starter)](https://central.sonatype.com/namespace/org.jwcarman.clew)
[![Javadoc](https://img.shields.io/badge/javadoc-API-blue)](https://jwcarman.org/clew/api/latest/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java](https://img.shields.io/badge/dynamic/xml?url=https://raw.githubusercontent.com/jwcarman/clew/main/pom.xml&query=//*[local-name()='java.release']/text()&label=Java&color=orange)](https://github.com/jwcarman/clew/blob/main/pom.xml)
[![CodeQL](https://github.com/jwcarman/clew/actions/workflows/codeql.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/jwcarman/clew/badge)](https://scorecard.dev/viewer/?uri=github.com/jwcarman/clew)

[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=sqale_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Reliability Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=reliability_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=security_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=coverage)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)

Durable MCP servers for Spring Boot.

Clew is a from-scratch Spring Boot framework for building
[Model Context Protocol](https://modelcontextprotocol.io) servers. It targets MCP
2026-07-28, Java 25 and Spring Boot 4. It is pre-1.0 and under active development.

**Status:** nothing is released yet. Over Streamable HTTP or stdio (see
[Serving over stdio](#serving-over-stdio)), clew serves tools, prompts,
resources, resource templates and completions, with progress notifications and cancellation. A
handler can ask the user a question mid-call (elicitation) and run journaled steps that replay
safely. Long-running tasks (the `io.modelcontextprotocol/tasks` extension) run on one node with
the default in-memory store, or on many nodes with a Redis or JDBC store (see
[Durable tasks](#durable-tasks)). With `clew-oauth2` the endpoint is an OAuth2 resource server (see
[Securing a server](#securing-a-server)). Caps bound the active tasks per owner and in all, never passed on
one node; still put task tools behind authentication or rate limiting. Requests, task rounds and
steps are Micrometer observations, with MDC keys in the logs, and Actuator gains a task store
health check, an info contributor and audit events (see [Observability](#observability) and
[Health, info and audit](#health-info-and-audit)). A clew server builds as a GraalVM native image,
over HTTP or stdio (see [Native image](#native-image)). The other pieces of the roadmap are still
to come.

## Modules

| Module | Purpose |
|---|---|
| `clew-bom` | Bill of materials for version alignment |
| `clew-api` | The user-facing contract: what a server author writes against |
| `clew-model` | Protocol data model; public API: tools return its content types, built with its static factories |
| `clew-engine` | Protocol engine (internal) |
| `clew-http` | Streamable HTTP transport (internal) |
| `clew-stdio` | stdio transport (internal) |
| `clew-spring-boot-autoconfigure` | Spring Boot auto-configuration (internal) |
| `clew-streamable-http-spring-boot-starter` | The one dependency to add for a server over HTTP; it brings Spring MVC on Tomcat |
| `clew-stdio-spring-boot-starter` | The one dependency to add for a server a client launches over stdio |
| `clew-task-redis` | Redis `TaskStore`; public API: `RedisTaskStore` |
| `clew-task-jdbc` | JDBC `TaskStore` for PostgreSQL, MySQL, MariaDB and H2, with a reference schema script for each; public API: `JdbcTaskStore` |
| `clew-oauth2` | OAuth2 resource server for the HTTP transport: JWT bearer tokens bound by audience, RFC 9728 metadata, `ClewIdentity` from the token; public API: `ClewOAuth2Configurer`, `ClewOAuth2Settings`, `JwtIdentityResolver` |
| `clew-task-tck` | `TaskStoreContract`: the tests every `TaskStore` must pass, for anyone writing a custom store |
| `clew-conformance` | Conformance suite (not published) |
| `clew-benchmarks` | JMH benchmarks of the request path (not published) |
| `clew-stdio-it` | Subprocess tests of a server on the stdio starter, over real pipes (not published) |
| `examples/` | Runnable example apps (not published) |

## Durable tasks

A `@ClewTask` tool hands off to a background task at its first `ctx.step`. By default the task
lives in memory on one node and is lost on restart. To share tasks between nodes and keep them
across restarts, add a store module (they are optional dependencies of clew's auto-configuration)
and the Spring Boot starter for its backend.

Redis:

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-task-redis</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

JDBC (PostgreSQL, MySQL 8.0 or later, MariaDB 10.6 or later, or H2):

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-task-jdbc</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-jdbc</artifactId>
</dependency>
```

**Choosing the store.** `clew.tasks.store` takes `memory`, `redis` or `jdbc`. With it unset, a
store module that is the only durable one on the classpath is used. If both modules are present,
set the property. If a module is present but its `RedisConnectionFactory` or `DataSource` bean is
missing, startup fails and names the cause, rather than quietly falling back to memory; set
`clew.tasks.store=memory` to choose memory on purpose.

**Redis.** Each task is one hash at `<prefix>task:<taskId>`. `clew.tasks.redis.key-prefix` sets the
prefix (default `{clew:tasks}:`). For the active-task caps the store also keeps sorted sets beside
the tasks: `<prefix>active` and one per owner, `<prefix>active:<SHA-256 hex of the owner>` (the
owner's text never appears in a key), so stores with different prefixes on one Redis count apart.
A count drops the set members that have expired by the counting node's clock, so a node whose clock
runs ahead drops the tasks within its skew of expiry from every node's counts. Redis must keep
these keys until they expire: use the `noeviction` policy, or a `volatile-*` one, never
`allkeys-*`, which may evict tasks and skew the counts.

**Redis Cluster.** The store runs on standalone, replicated and clustered Redis alike. The prefix
carries a hash tag, so every key of the store hashes to one slot and every script's keys sit on
one node: a prefix with a non-empty `{...}` is used as it is, and any other is wrapped in braces
(`app:` becomes `{app:}`). Every script declares every key it touches. One slot means one node
holds all of a store's tasks; to spread tasks across a cluster, run several applications with
different prefixes.

**JDBC.** The table is yours to create: clew never runs DDL. `clew-task-jdbc` ships one reference
script per database, `org/jwcarman/clew/task/jdbc/schema-postgresql.sql`, `schema-mysql.sql`,
`schema-mariadb.sql` or `schema-h2.sql`, to apply with Flyway, Liquibase, `spring.sql.init` or by
hand. Each can run on every startup: it does nothing if the table exists (the PostgreSQL and H2
scripts also add a missing index). With `spring.sql.init`:

```properties
spring.sql.init.mode=always
spring.sql.init.schema-locations=classpath:org/jwcarman/clew/task/jdbc/schema-postgresql.sql
```

The store is created after Spring Boot's database initialization, so a table that Flyway,
Liquibase or `spring.sql.init` creates is there in time; a migration you run some other way (from
a bean of your own, say) must be done before the store is created. If the table does not exist,
startup fails naming the script for the database and `clew.tasks.jdbc.table-name`. That check
queries the database at startup, so it must be reachable then, and it uses Spring Boot's JDBC
module, which the JDBC starter brings.

**Table name.** To use another name, replace `clew_task` throughout the script (the table and
the index names) and set `clew.tasks.jdbc.table-name` (default `clew_task`; an identifier,
optionally `schema.name`) to the same name.

**The schema.** Times are epoch milliseconds, and `expires_at` is `created_at + ttl_ms`; the JSON
columns hold `TaskJson` text. The `owner` column holds the task's owner key, `owner_hash` the
lowercase hex SHA-256 of its UTF-8 bytes (null when anonymous), and `attributes` its free-form JSON;
`attempts` is the count `clew.tasks.max-attempts` is checked against. Three indexes serve the
queries that scan: `expires_at` for the expiry sweep, `(state, expires_at)` for the active-task
total, and `(owner_hash, state, expires_at)` for one owner's count, which compares the owner itself
as well (an owner is too long for an index key on MySQL and MariaDB). On MySQL the
table uses `utf8mb4_0900_bin`, so that IDs, owners and keys compare exactly, as on the other
databases, rather than ignoring case and accents. One MariaDB schema serves every version from
10.6: it uses `utf8mb4_nopad_bin`, so MariaDB compares exactly like MySQL and PostgreSQL.

Each store call that writes runs in a transaction of its own, so a task created inside an
application transaction is kept even if that transaction rolls back. A read, such as each
`tasks/get` poll, is one `SELECT` outside any transaction: a caller's transaction is suspended, not joined, so it sees what
is committed. Either way the `DataSource` must be able to hand out a second connection to a thread
that already holds one.

**Limits.** `clew.tasks.max-running` (default `256`) is the most task executions one node runs at
once. A task created or resumed on a full node is stored without a lease; the next `tasks/get` or
`tasks/update` on a node with room claims and runs it. `clew.tasks.status-interval` (default `1s`)
is the least time between an execution's progress status messages. A failed task's status message is
its error's message. `clew.tasks.max-attempts` (default `5`, at least 1) is the most times a task is
started: its first execution counts, and so does every start after it has run, whether its node
crashed or shut down gracefully: a graceful restart releases the lease and a crash leaves it to
expire, and either way the next takeover counts. An input round does not count: a task resumed after
the client answers starts again for free, and so does a task parked on a full node before it ever
ran. A start past the limit fails the task with `-32603` "Task exceeded its attempts" instead of
running it again, so a step that crashes its node, ends it gracefully (an out-of-memory exit, a
killed pod) or always outlives its lease is not replayed for the task's whole ttl. Size the limit
for the restarts and rolling deploys a task may live through.

**Identity.** A task belongs to the caller that created it. Its owner is the caller's
`ClewIdentity.key()`, the JSON array text `["<issuer>","<subject>"]` (`[null,"<subject>"]` with no
issuer, null when anonymous), and only that owner may `tasks/get`, `tasks/update` or `tasks/cancel`
it. Its attributes hold the whole identity, written through clew's wire mapper as
`{"identity":{"issuer":...,"subject":...,"claims":{...}}}`, with no `identity` for an anonymous
caller. On every node, takeovers included, the handler's `ctx.identity()` is rebuilt from them,
claims and all (null claims are dropped), with one Java type per JSON kind on every store: `String`,
`Boolean`, `Long` for an integral number (`BigInteger` past its range), `Double` for a fraction
(`2.0` included) and `List<String>` for an array of strings. The claims are a snapshot taken when the task is created and never refreshed, so a handler
that authorizes on them inside a task acts on the authority of that moment. A task whose rebuilt key
is not exactly its owner fails with `-32603` and its handler never runs; that check catches an
inconsistent record, not tampering, since the store is trusted. The claims sit in the store in plain
text until the task expires, so copy only the claims tasks need. No access token is stored, so a
tool that needs the caller's credentials is not a task tool.

**Active-task caps.** A task is active until it is completed, failed, cancelled or past its ttl.
`clew.tasks.max-active-per-owner` (default `100`, at least 1) caps one owner's active tasks, with
every anonymous caller counted as one owner, and `clew.tasks.max-active` (default `10000`, at
least 1) caps them across the cluster. Both are checked when a task tool hands off, before the task
is created: over either, `tools/call` fails with JSON-RPC error `-32000` "Too many active tasks"
and nothing is stored. A node counts the task starts it has in flight along with the stored
tasks, so calls on one node never pass a cap, and no call waits on another's store round trip;
calls racing on other nodes at the same instant can pass a cap, by about one per node. The
caps bound active tasks only: a finished task is not counted and stays in the store until its ttl,
journal (up to `clew.tasks.max-journal-size`, 1 MiB by default) and all. They are no substitute
for authentication or rate limiting.

**Expiry.** A task past its ttl is gone: `tasks/get`, `tasks/update` and `tasks/cancel` treat it as
unknown on every store, whether or not the store has deleted it yet. Status messages are stored
without NUL characters (PostgreSQL text cannot hold one); the error a task failed with keeps them.

**Running several nodes.** All nodes share one store and the same `clew.replay` keys. Every node
needs its own `clew.tasks.node-id`, unique across the cluster and at most 255 characters (a random
one is generated when it is unset, so only a fixed ID needs care). If a node is lost, another
resumes its tasks from the journal when a client next reads them; a task whose tool sets
`@ClewTask(onTakeover = FAIL)` is failed instead of resumed. A takeover is logged at INFO and a
failure by `FAIL` at WARN. A node that does not have a task's tool, as during a rolling deploy that
adds one, runs nothing of the task: it keeps an answer from `tasks/update`, and a node that has the
tool claims and runs the task on its next read. A node that shuts down gracefully releases the
leases of its `RESUME` tasks, so the next read on any node takes them over at once (each such
takeover counts an attempt); a `FAIL` task keeps its lease until it expires and is then failed,
since its work must not be replayed. Keep the store client's command timeout shorter than
`clew.tasks.lease-duration`, so that a hung store call ends before the lease it renews runs out.

**Clocks.** Each node judges a lease by its own clock, so the nodes' clocks must agree within
`clew.tasks.lease-duration` minus `clew.tasks.heartbeat-interval` (20 seconds at the defaults of
30 and 10). A node whose clock runs further ahead sees a healthy lease as expired, fails its
`FAIL` tasks and takes over its `RESUME` tasks. Startup fails unless the heartbeat interval is at
most half the lease duration. Run NTP (or chrony) on every node. The Redis store
gives each task key an expiry the node computes from its own clock, and Redis deletes the key
when its clock passes it, so a Redis clock ahead of the nodes deletes tasks early; lease checks
use the node's clock. The stores judge a read's expiry, and the JDBC store sweeps expired tasks, by
the node's clock.

Every time clew reads (replay tokens, leases, task timestamps, and the stores' expiry checks and
sweeps) comes from the application's `java.time.Clock` bean when exactly one exists, else from the
system UTC clock; one marked `@Primary` counts as the one. A test can control task timing with a
fixed or mutable `Clock` (a fixed clock freezes lease expiry and status throttling), and a clock
that corrects for skew can be supplied the same way. Keep the clock near real time: Redis judges
the expiry the node computes by its own wall clock, so a clock far behind deletes task keys at
once and one far ahead keeps them. clew registers no `Clock` bean of its own.

**Your own store.** `TaskStore` is a set of typed operations, each with a guard that the store
checks and applies as one atomic step. Declare a `TaskStore` bean to use one, and run
`TaskStoreContract` from `clew-task-tck` against it; its `sweep()` hook runs the store's deletion
of expired tasks, or does nothing where the backend expires them itself. A task's owner is an
opaque string, compared exactly (null is anonymous); its `attributes` are a JSON object the store
keeps and returns untouched. `get` returns nothing for a task past its ttl, judged by the store's
clock. `countActive(owner, now)` counts the owner's and all tasks that are neither terminal nor
expired, for the caps. `claim` counts one more attempt when it replaces an expired lease, and none
when the task has no lease; `releaseLease` expires a running task's lease at `now`, so the next
claim counts.
Store the names of `TaskState` and `TakeoverPolicy` freely: they are frozen. After 1.0, `TaskStore`
gains no abstract method: a new operation arrives as a `default` method that keeps today's behaviour
or throws `UnsupportedOperationException`, so an existing store keeps working. Build the records a
store returns (`TaskRecord`, `TaskRequest`, `TaskPhase`, `TaskInput`, `Lease`, `ActiveCounts`)
through their builders, such as `TaskRecord.builder()`, which check what the constructors check:
the builders are the stable construction path, and the canonical constructors may gain components
after 1.0. A component added then has a builder default (null or zero), so an existing store keeps
compiling; data a store need not know about can travel in the attributes instead.

## Examples

Four runnable apps under [`examples/`](examples), each with a README and requests to send. Build what
one needs with `./mvnw install -DskipTests -pl examples/<name> -am`, then run it from its directory.

| Example | Shows | Port |
|---------|-------|------|
| [`http`](examples/http) | Tools, steps, elicitation, resources and a prompt over Streamable HTTP | 8093 |
| [`tasks`](examples/tasks) | A `@ClewTask` on a memory, Redis or PostgreSQL store | 8094 |
| [`secured`](examples/secured) | OAuth2 resource server with Keycloak and `@PreAuthorize` | 8095 |
| [`stdio`](examples/stdio) | A server a client launches over stdio | none |

## Serving over stdio

A client such as a desktop app or an IDE can launch the server as a subprocess and talk to it
over standard input and output: newline-delimited JSON-RPC, one message per line. Add the stdio
starter instead of the HTTP one:

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-stdio-spring-boot-starter</artifactId>
</dependency>
```

The same handlers serve both transports. Adding the starter is the opt-in: the transport runs
whenever `clew-stdio` is on the classpath and the application is not a web application, unless
`clew.stdio.enabled=false`. It brings no web stack and defaults
`spring.main.web-application-type` to `none`. Pick one starter per application: with both,
the application is a web application, so it serves HTTP only and logs one INFO line saying
stdio is off (set `spring.main.web-application-type=none` to serve stdio instead).

**Standard output is protocol-only, and guarded for you.** Before logging starts, clew captures
the real standard output for the transport and points `System.out` at standard error. From then
on, Spring Boot's console logging, the Spring banner and any `System.out.println` in your code or
a library all land on standard error. Spring Boot has no property that sends console logging to
standard error; the guard does that for you, so no logging configuration is needed. A few writers
bypass `System.out` and are out of the guard's reach:

- **The JVM's own logging** goes to standard output by default (a class-data-sharing or AOT-cache
  warning, for example). Start the JVM with `-Xlog:disable -Xlog:all=warning:stderr`, and add
  `-XX:+DisplayVMOutputToStderr` if you take thread dumps. These are JVM options: a native binary
  takes none (see [Native image](#native-image)).
- **Logback's status messages** print to standard output while logback starts, before clew runs,
  whenever a configuration file has a problem or sets `debug="true"`. Name your file
  `logback-spring.xml` (so Spring Boot loads it, and `<springProfile>` works), not `logback.xml`,
  and leave `debug` off.
- **A stream a library kept** from before startup (a static `PrintStream` captured early).

| Property | Default | Meaning |
|---|---|---|
| `clew.stdio.enabled` | `true` | Run the transport when `clew-stdio` is on the classpath; unset, it is off in a `@SpringBootTest` |
| `clew.stdio.max-message-bytes` | `4MB` | The longest line accepted; a longer one gets -32600, and the next line is read as usual |
| `clew.stdio.shutdown-grace` | `10s` | How long requests still running at the end of input may take to answer |

A client's configuration names the command and its arguments, for example:

```json
{
  "mcpServers": {
    "weather": {
      "command": "java",
      "args": [
        "-Xlog:disable", "-Xlog:all=warning:stderr",
        "-jar", "/path/to/weather-server.jar"
      ]
    }
  }
}
```

- **Requests are anonymous.** One process serves the one client that launched it, so there is no
  credential to check: `ctx.identity()` is `ClewIdentity.ANONYMOUS`, and tasks belong to the
  anonymous owner. `clew-oauth2` does not apply. With Spring Security on the classpath, handlers
  run as an `AnonymousAuthenticationToken`, so only handlers that anonymous callers may use are
  listed (see [Method security](#method-security)).
- **No `Mcp-Param-*` headers.** stdio carries no headers, so a `@ClewParam(header = ...)`
  argument is not checked against one; the same handler still serves HTTP, where it is.
- **Shutdown.** The client shuts the server down by closing its standard input. Requests still
  running then have `clew.stdio.shutdown-grace` to answer, so `echo '<request>' | java -jar app`
  gets its response. Any request left after that is cancelled (its thread is interrupted and it
  writes nothing more), the application context closes, and the JVM exits on its own.
- **Cancellation is tasks-only.** `notifications/cancelled` is accepted and ignored, as over
  HTTP; cancel a task with `tasks/cancel`.
- **Errors.** A line that is not JSON gets -32700 without an id. One that is not a valid request
  gets -32600, with its id when the line has a readable one (a string or an integer), since over
  stdio the id is the client's only link to the error; without one the error has no id. A blank
  line is ignored, and a JSON-RPC response from the client is
  dropped, since the server sends no requests of its own. Each request runs on its own virtual
  thread, so a slow tool never holds up the next line, and output lines never interleave.
- **The runner blocks.** The transport serves from an `ApplicationRunner` ordered last, and it
  returns only once the context has closed. So `ApplicationReadyEvent` never fires, runners
  ordered after it run only after the context has closed, and code after
  `SpringApplication.run(...)` in `main` runs after shutdown. Use `ApplicationStartedEvent` for
  warm-up work.
- **Testing.** In a `@SpringBootTest`, standard input and output belong to the test runner, so the
  transport and the guard stay off unless you set `clew.stdio.enabled=true`. Outside Spring Boot's
  test support (a test that calls `SpringApplication.run` itself), set
  `clew.stdio.enabled=false`. To test the protocol end to end, launch the server as a subprocess.

## Securing a server

`clew-oauth2` makes the HTTP transport an OAuth2 resource server, as the MCP authorization spec
asks. Spring Security does the work (JWT validation, the RFC 9728 metadata filter, the bearer
challenges). clew adds what MCP needs on top: the audience check, the metadata and challenge
contents, header-only tokens, a fail-closed startup check and the caller's `ClewIdentity`. Boot 4.2.1
brings Spring Security 7.2.1. Only JWT access tokens are supported, not opaque ones.

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-oauth2</artifactId>
</dependency>
```

```properties
spring.security.oauth2.resourceserver.jwt.issuer-uri=https://auth.example.com/realms/clew
clew.oauth2.resource=https://mcp.example.com/mcp
clew.oauth2.scopes=mcp:read,mcp:write
```

Boot builds the `JwtDecoder` from `issuer-uri` (or `jwk-set-uri`), or declare your own bean. With no
`SecurityFilterChain` of your own, clew registers one: the metadata URLs are open and everything
else needs a token.

| Property | Default | Meaning |
|---|---|---|
| `clew.oauth2.resource` | none, required | This server's resource identifier: an absolute `https` URI (`http` only on `localhost` or `127.0.0.1`), with no user information, query or fragment. Every token's `aud` must contain it exactly |
| `clew.oauth2.authorization-servers` | the `issuer-uri` | The servers listed in the metadata; at least one is required |
| `clew.oauth2.scopes` | none | Scopes the metadata and challenges advertise; never `offline_access` |
| `clew.oauth2.identity-claims` | none | Token claims copied into `ClewIdentity.claims()` |

A value that breaks its rule fails startup, naming the property.

### What a token must have

- A valid signature and the `JwtDecoder`'s own checks (the issuer when `issuer-uri` is set).
- `exp` and `nbf` windows, with 60 seconds of clock skew. clew checks them itself, so they hold even
  when your decoder's own validator replaced Spring's defaults.
- `exp`, `iss` and `sub`, the last two non-blank strings.
- `clew.oauth2.resource` in `aud`, matched exactly: no case folding, no trailing-slash matching.
  The check is always on and has no property to turn it off.

Anything else gets 401 `invalid_token`. The token comes from the `Authorization` header only. A
token in `?access_token=` is not read (the request has no token, so 401), and a token in both the
header and the query gets 400 `invalid_request`.

### Metadata and challenges

The metadata is served at `/.well-known/oauth-protected-resource` and at the same URL suffixed
with `clew.http.path`, such as `/.well-known/oauth-protected-resource/mcp`. It names the
`resource`, the `authorization_servers` and the `scopes_supported` (when there are scopes), with
`bearer_methods_supported: ["header"]` and `tls_client_certificate_bound_access_tokens: false`.

```
HTTP/1.1 401 Unauthorized
WWW-Authenticate: Bearer resource_metadata="https://mcp.example.com/.well-known/oauth-protected-resource/mcp", scope="mcp:read mcp:write"
```

A 403 for a token that lacks a scope your rules require is `error="insufficient_scope"` with the same
`resource_metadata` and `scope`. A 401 for a bad token also carries `error="invalid_token"`.

`resource_metadata` comes from `clew.oauth2.resource` and the servlet context path, never from
request headers, so a forged `Host` or `X-Forwarded-Prefix` cannot point a client elsewhere. It is
the RFC 9728 §3.1 URL: the well-known segment goes between the host and the resource's path. Under
a servlet context path (`/app`) it names where the application serves the metadata,
`https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp`. A client that skips the
header and builds the §3.1 URL itself then needs a proxy that maps the host-root URL to that one.
With a servlet path (`spring.mvc.servlet.path`, or the path of a `DispatcherServlet` registration of
your own), the endpoint is `clew.http.path` below it.

Behind a proxy, set Boot 4.2's `server.request.header.forwarded.*` properties (for example
`strategy=framework`, and `use-prefix=true` for `X-Forwarded-Prefix`) so the application sees the
request as the client sent it. They change how requests are routed and matched, not the URLs above.

### Your own filter chain

Apply the configurer to your own chain. Inject it from the auto-configuration:

```java
@Bean
SecurityFilterChain security(HttpSecurity http, ClewOAuth2Configurer clew) {
  return http.with(clew, withDefaults())
      .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
      .authorizeHttpRequests(authorize -> authorize
          .requestMatchers("/.well-known/oauth-protected-resource/**").permitAll()
          .anyRequest().authenticated())
      .build();
}
```

- **Authentication is required on the MCP path by construction.** The configurer adds a filter that
  gives an anonymous request to `clew.http.path`, and to every path below it such as `/mcp/`, the
  401 challenge, so `permitAll()`, no rules at all, or a later filter that strips a trailing slash
  (Spring's `UrlHandlerFilter`) cannot open it. Open the metadata URLs yourself, as above.
- **Any authentication satisfies that filter.** Session login, HTTP Basic or remember-me on the same
  chain pass it too, and give an identity with no issuer, keyed `[null,"<name>"]`. With session
  login, exempting `/mcp` from CSRF leans on the transport's required headers and JSON content type.
  Prefer a stateless chain for `/mcp` that takes bearer tokens only.
- **Startup fails closed.** It fails, naming the fix, when:
  - no Spring Security filter chain is registered: keep `spring-boot-security` and its
    auto-configuration, or register the chain with `@EnableWebSecurity`
    (`@EnableWebSecurity(debug = true)` hides the chain from the check);
  - no chain matches the MCP path or the MCP path with a trailing `/` (`/mcp/`), or the first one
    that does has not applied the configurer: apply it with
    `http.with(clewOAuth2Configurer, withDefaults())` to a chain that matches `/mcp/**`, or order
    that chain first;
  - a chain's request matcher cannot be evaluated at startup: the message names it. Narrow it by
    path.
- **To run without any of this**, such as in some tests, exclude the auto-configuration with
  `spring.autoconfigure.exclude=org.jwcarman.clew.autoconfigure.oauth2.ClewOAuth2AutoConfiguration`.
  The endpoint is then open.
- **CSRF.** Spring exempts requests that carry a bearer token, but a `POST` with none fails CSRF
  with a plain 403 before it can get the 401 challenge. Exempt the MCP path in your chain, as above
  (`/mcp/**` also covers `/mcp/` and the other paths below it that clew guards). The default chain
  exempts the MCP path and every path below it.

### Scopes are your decision

clew advertises scopes; it does not decide which tool needs which. Make that decision in your own
authorization rules or with [method security](#method-security). The MCP spec's rule to account for scope hierarchies
binds whoever makes that decision, which is the application.

### Method security

With Spring Security on the classpath, Spring's own annotations work on handlers. There are no clew
annotations and no `@EnableMethodSecurity` is needed.

```java
@ClewTool(description = "Delete an order")
@PreAuthorize("hasAuthority('SCOPE_orders:write')")
public String deleteOrder(String id) { ... }

@ClewResource(uri = "orders://all", name = "orders")
@PostFilter("filterObject.owner == authentication.name")
public List<Order> orders() { ... }
```

Supported: `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, `@PostFilter`, `@Secured` and JSR-250
(`@RolesAllowed`, `@PermitAll`, `@DenyAll`), on tools, prompts, resources, resource templates and
completers. clew enforces them itself with Spring's authorization managers and expression handler,
so no proxy is needed. The call still goes through the bean reference, so `@Transactional` and other
advice keep working.

| Topic | Behaviour |
|---|---|
| Lists | `tools/list`, `prompts/list`, `resources/list` and `resources/templates/list` leave out what the caller may not use |
| Hidden | Same error as a name that never existed: -32602 `Unknown tool`, `Unknown prompt` or `Resource not found` |
| Denied during a call | -32001 `Forbidden`, no data. Covers argument-dependent checks, `@PostAuthorize` and downstream secured beans |
| Completers | A denied completer looks like no completer (an empty result). A hidden prompt or template is unknown |
| `#variable` in an expression | The handler is listed to everyone and checked at call time, with the bound arguments |
| No `#variable` | The check also filters lists, and runs when the call starts, before binding and schema checks |
| Role prefix | `GrantedAuthorityDefaults` is honoured, unless you supply your own `AuthorizationManagerFactory` or expression handler |
| Denial events | Published through your `AuthorizationEventPublisher` bean, if any. Grants are not published. See [Health, info and audit](#health-info-and-audit) |
| Your translator | A `ClewExceptionTranslator<AccessDeniedException>` of yours outranks clew's -32001 mapping |

Not supported:
- `@AuthorizeReturnObject` on a handler, its class or a meta-annotation fails startup, naming the
  handler: clew writes the result as it is, so the annotations on the result's own methods would
  not be checked. Return a DTO that holds only what the caller may see, or secure the result's
  consumers instead.
- `@HandleAuthorizationDenied` is ignored (a denial always throws).
- `SecurityContextHolder` `MODE_GLOBAL`, and `MODE_INHERITABLETHREADLOCAL` over stdio, where each
  request's thread would inherit a context set on the thread that started the transport.

**Double evaluation.** If your app also proxies the handler bean with `@EnableMethodSecurity`, the
checks run twice. The result is the same, but a `@bean` method with side effects in an expression
runs twice.

**Tasks.**
- Access is decided once, when the task is accepted. Revoking a role afterwards does not stop an
  accepted task. Resumes and takeovers do not check again; ownership still applies.
- On a `@ClewTask` tool, `@PostAuthorize`, `@PostFilter`, `@PreFilter` and any expression that uses
  an argument fail startup, naming the handler.

**The `Authentication` a handler sees.** A live request uses Spring's `SecurityContextHolder`. A
task run (every run, on every node) and a transport with no request principal (stdio) get one
rebuilt from the `ClewIdentity` by `IdentityAuthentications`, a bean you can replace:

| Identity | Rebuilt as |
|---|---|
| `ANONYMOUS` | `AnonymousAuthenticationToken` |
| With an issuer (`clew-oauth2`) | A synthetic `Jwt` (token value `clew-rebuilt`, header `alg: none`), converted by your `JwtAuthenticationConverter` bean or Spring's default |
| Otherwise | `UsernamePasswordAuthenticationToken`, no authorities |

- Authorities come only from claims in `clew.oauth2.identity-claims`. List `scope` there to get
  `SCOPE_` authorities in tasks.
- A converter set inline on the filter chain is not seen; declare it as a bean.
- Rebuilt JWT callers carry Spring Security 7's `FACTOR_BEARER` authority.
- The synthetic `Jwt` is never sent anywhere. Token relay during a task run would send
  `Bearer clew-rebuilt`, which downstream rejects. Use your own client credentials.

**stdio.** Every request is anonymous, so only handlers that anonymous callers may use are listed.

**Cost.** With Spring Security present a call costs about 0.05 µs more, and each gated entry in a
list about 0.4 µs.

### The caller

`ctx.identity()` returns a `ClewIdentity`: the token's `iss` as `issuer()`, its `sub` as
`subject()`, and a snapshot of the claims named in `clew.oauth2.identity-claims`.

```java
@ClewTool(description = "Who am I")
public String whoami(ClewContext ctx) {
  ClewIdentity me = ctx.identity();
  return me.subject() + " at " + me.issuer() + ", " + me.claims().get("email");
}
```

A claim is copied when it has one of these kinds: `String`, `Boolean`, `Long` (`BigInteger` past its
range), `Double`, `List<String>`. An `Instant` such as `exp`, `iat` or `nbf` becomes its epoch
second as a `Long`. Anything else, `null` included, is left out. Claims are copied once, when the
request arrives; the token itself is never copied. The caller is the request's user principal or,
without one, the authenticated `Authentication` in Spring Security's context.

These kinds are `ClewIdentity`'s own contract, so a `ClewIdentityResolver` of your own gets the same
claims on a plain call and in a task. Its constructor turns `Integer`, `Short` and `Byte` into
`Long` and `Float` into `Double`, copies a `List<String>` into an immutable list, and rejects any
other value with `IllegalArgumentException`. It also rejects a blank subject or issuer (no issuer is
null), and claims or an issuer without a subject.

A task belongs to the caller's issuer and subject, so a second user cannot read, update or cancel
it. A task's `ctx.identity()` is the snapshot taken when it was created, claims included, on every
node. Those claims stay in the task store in plain text until the task expires, so name only the
claims your task tools need. No token is stored: a tool that needs the caller's credentials is not
a task tool. See [Durable tasks](#durable-tasks).

Never forward the incoming access token to another service. It was issued for this server's
audience. To call an upstream API, use your own client credentials (Spring's OAuth2 client).

### Keycloak

clew is tested against Keycloak 26. Keycloak needs a few settings:

- **Audience.** Keycloak ignores the RFC 8707 `resource` parameter, so a token has no `aud` for your
  server by default. Add an Audience mapper (`oidc-audience-mapper`) to the client, with the
  included custom audience set to `clew.oauth2.resource`.
- **Stable issuer.** Without `KC_HOSTNAME`, the `iss` follows the host of each token request and the
  `issuer-uri` check fails. Set it in production.
- **Keep the `basic` client scope.** It carries `sub`, which clew requires. A realm import that
  lists `clientScopes` replaces Keycloak's defaults, `basic` included.
- **Token type.** Access tokens have header `typ: JWT`, not RFC 9068's `at+jwt`. clew does not
  check `typ`.

## Tool schemas, identity and metadata

### Required fields

In a tool's input and output schemas, every record component or bean property that the binding
mapper reads is `required` at every depth, under its wire name, just as a top-level parameter is. A
field is optional only when you say so, with any of these:

- an `Optional` (or `OptionalInt`, `OptionalLong`, `OptionalDouble`);
- a known `@Nullable` (see below);
- `@JsonProperty(isRequired = OptBoolean.FALSE)`.

clew knows these `@Nullable` annotations and matches them by type, so another annotation named
`Nullable` is ignored: `org.jspecify.annotations`, `jakarta.annotation`, `javax.annotation`
(JSR-305), `org.springframework.lang`, `org.jetbrains.annotations`,
`org.checkerframework.checker.nullness.qual`, `androidx.annotation` and
`edu.umd.cs.findbugs.annotations`. clew needs none of them as a dependency.

The annotation may sit on the field, getter, setter or creator parameter, or come from a mixin.

```java
public record Address(String street, String city, @Nullable String line2) {}
```

An optional field that is not a primitive (an `Optional` or a `@Nullable`) may also be `null`: its
schema admits `null` (`"type": ["string", "null"]`, say), in input and output schemas alike, so a
result the mapper writes with `"line2": null` still validates. A top-level tool parameter of any
`Optional` kind, or a non-primitive `@Nullable` one, is optional: left out or sent as `null`, it
receives the empty `Optional` or `null`, and its schema admits `null` unless it is mirrored into a
header. `OptionalInt` and `OptionalLong` are described as `integer`, `OptionalDouble` as `number`.

A field opted out only by `isRequired = OptBoolean.FALSE` is not made nullable, so a result field
the mapper may write as `null` (under the default `ALWAYS` inclusion, any reference field that is
`null`) should be `@Nullable` or `Optional`, or its `null` will not match the output schema.

A result's schema is stricter about what it promises. A property is `required` there only if the
mapper always writes it: the effective `@JsonInclude` (resolved in Jackson's order) is `ALWAYS`, or
the field is a primitive under `NON_NULL`, `NON_ABSENT` or `NON_EMPTY`. A field the mapper may
leave out is never listed. A bean property with a field initialiser is still required on input.
`@JsonUnwrapped` is not handled; where the generated schema is wrong for a type, supply your own
with `@ClewTool(inputSchema = "schemas/my-tool.json")`.

### Server identity and instructions

`server/discover` reports the server's name, version and title. Set them, and the instructions
that tell a client how to use the server:

```properties
clew.server.name=orders
clew.server.title=Order service
clew.server.version=1.4.0
clew.server.instructions=Look an order up by id before you change it.
```

`clew.server.name` falls back to `spring.application.name`, then `clew-server`. The version comes
from `clew.server.version`, else Spring Boot's `BuildProperties` (add the `build-info` goal of the
Spring Boot Maven plugin), else `0.0.0`. `clew.server.instructions` has no default; a blank value
counts as none. It is sent in `server/discover` only.

Every response, a result or an error, over plain JSON or SSE, also carries the server's identity
(name, version and title) in `_meta["io.modelcontextprotocol/serverInfo"]`. In an error it sits
in `error.data._meta`. Set `clew.server.include-server-info=false` to turn that off; `server/discover`
still reports the identity. A result or error that has no JSON object to hold it, and the bodyless
HTTP statuses (403, 406, 413 and 415), carry nothing.

The version is your application's build version by default, so every caller learns it, including
one whose request was malformed; behind `clew-oauth2` only authenticated callers see responses. To
disclose less, set `clew.server.include-server-info=false`, or set `clew.server.version` to what you
are willing to publish; `server/discover` reports the identity either way.

### Tool hints

`@ClewTool` states what a tool does to its environment, for clients that decide whether to ask the
user first. Each hint is a `Hint`: `DEFAULT` (not stated), `TRUE` or `FALSE`.

```java
@ClewTool(name = "delete_order", description = "Deletes an order",
    readOnly = Hint.FALSE, destructive = Hint.TRUE, idempotent = Hint.TRUE)
```

The attributes are `readOnly`, `destructive`, `idempotent` and `openWorld`; `destructive` and
`idempotent` are meaningful only when the tool is not read-only. Only stated hints are sent, as
`annotations` on the tool in `tools/list`; with none stated, `annotations` is left out. Hints are
advisory, and clew sends contradictory ones as written. The tool's title still comes from
`@ClewTool(title)`.

### Icons

Put a repeatable `@ClewIcon` on a tool, prompt, resource or resource-template method:

```java
@ClewTool(name = "search", description = "Searches the catalog")
@ClewIcon(src = "https://example.com/search.png", mimeType = "image/png", sizes = "48x48")
@ClewIcon(src = "https://example.com/search-dark.png", theme = Theme.DARK)
```

Set the server's own icons with `clew.server.icons[n].*`:

```properties
clew.server.icons[0].src=https://example.com/logo.png
clew.server.icons[0].mime-type=image/png
clew.server.icons[0].sizes[0]=48x48
clew.server.icons[0].theme=light
```

Startup fails, naming the handler or property, when an icon is invalid:

- `src` must be an `https:` URI with a host, no user information and a port, if any, from 1 to
  65535, or a `data:image/<subtype>[;params],<data>` URI with data, of at most 64 KiB in UTF-8 (it
  rides on every list result); a server icon's `src` is required;
- a handler, and the server, may have at most 8 icons;
- `theme` is a `Theme`: `DEFAULT` (not stated, not sent), `LIGHT` or `DARK`; the
  `clew.server.icons[n].theme` property binds to it in any case (`light`, `DARK`, `default`);
- each `sizes` entry is `<width>x<height>` in positive whole numbers, or `any`.

Clients render an SVG image, which can carry script, and clew does not sanitise it. The server's
icons appear in the `server/discover` result only, so a large `data:` icon is not sent on every
response.

## Schemas

A tool's `inputSchema` and `outputSchema` are generated from its Java signature. Jakarta
Validation and Swagger annotations on a parameter, or on a record component or bean property of an
argument or result type, add the keywords the signature cannot carry:

```java
public record Stay(
    @Size(min = 1, max = 40) String guest,
    @Pattern(regexp = "[A-Z]{3}") String airport,
    @Schema(description = "Nights to stay", minimum = "1", maximum = "30") int nights) {}

@ClewTool(name = "book_room", description = "Books a room")
public Booking book(@ClewParam(description = "Where to send the receipt") @Email String email,
    @Positive int rooms, Stay stay) {
  return bookings.create(email, rooms, stay);
}
```

`@Size`, `@Min`, `@Max`, `@DecimalMin`, `@DecimalMax`, `@Positive`, `@Negative`, `@NotBlank`,
`@NotEmpty`, `@Email` and `@Pattern` become `minLength`, `maxLength`, `minItems`, `maxItems`,
`minProperties`, `maxProperties`, `minimum`, `maximum`, `exclusiveMinimum`, `exclusiveMaximum`,
`format` and `pattern`. `@Schema` gives `title`, `description`, `examples`, inclusive and
exclusive bounds, `multipleOf`, `minLength`, `maxLength`, `format`, `pattern`, allowable values
and `default`, and `@ArraySchema` gives `minItems`, `maxItems` and `uniqueItems`. A parameter and
a record component get the same keywords from the same annotations. Neither jar is a dependency
of clew: add the ones you use, and with neither on the classpath the schemas are what they were.

- `@Pattern` keeps its Jakarta meaning, a match of the whole value: `@Pattern(regexp = "[A-Z]{3}")`
  is written `"pattern": "^(?:[A-Z]{3})$(?![\\s\\S])"`, so `"xxABCxx"` and `"ABC\n"` are
  rejected: the lookahead ends the input under JDK and ECMA-262 regex alike. `@Email(regexp)` is
  anchored the same way. The flags `CASE_INSENSITIVE`, `MULTILINE` and `DOTALL` become a modifier
  group (`^(?i:[a-z]+)$(?![\s\S])`); `UNICODE_CASE` is dropped, leaving case folding ASCII-only;
  `UNIX_LINES`, `COMMENTS` and `CANON_EQ` fail startup naming the tool. A `@Schema(pattern)` is
  written as given, unanchored, as OpenAPI means it.
- A flagged `@Pattern` advertises an ES2025 modifier group such as `(?i:`, which older ECMA
  engines reject (Node 22 and below, older Safari), so a client that compiles the schema with one,
  such as ajv in the MCP TypeScript SDK for an `outputSchema`, may fail on it. A pattern without
  flags uses `(?:`, which every engine reads.

- The annotations are metadata. No Bean Validation provider runs, and `@NotNull` leaves `required`
  to clew (see [Required fields](#required-fields)). `@Schema(requiredMode = REQUIRED)` and
  `@Schema(nullable = true)` add to clew's rule rather than replace it, on a parameter as on a
  component; `nullable` on a primitive parameter changes nothing. On a result field the
  mapper may leave out, `requiredMode = REQUIRED` makes output validation reject a valid result.
- `@ClewParam(required = true)` on an `Optional` or a `@Nullable` parameter changes nothing: the
  `Optional` or `@Nullable` wins.
- A `URI` argument is `format: uri-reference`, since the mapper reads relative URIs; a `URL` is
  `uri`.
- A mapper that writes `java.time` values as timestamps still gets string schemas for them. Supply
  `@ClewTool(inputSchema)` for such a type.

### Validation

Each `tools/call` is checked against the tool's advertised input schema, generated or supplied,
after the `Mcp-Param-*` header check and before binding. Validation is strict: JSON that a lax
client relies on Jackson to coerce (`"42"` for an `int`, `null` for a non-nullable) is not
accepted. A call that breaks the schema gets an `isError` result with one text item, a
`<JSON pointer>: <message>` line per violation (at most 20, then `…and N more`), and the tool never
runs.

```properties
clew.tools.validate-input=true
clew.tools.validate-output=false
```

- `clew.tools.validate-input=false` turns the check off.
- `clew.tools.validate-output=true` checks each structured result against the output schema; a
  mismatch becomes an `isError` result, "Tool result does not match its output schema", and a
  warning names the tool. It is off by default and meant for tests and CI.
- Each schema is compiled once at startup. One the validator rejects (a bad `pattern`, a `$ref` it
  cannot resolve) fails startup naming the tool. References are never fetched, so a remote or file
  `$ref` fails startup.
- All patterns of one call share a step budget. A pattern that exhausts it (`(a+)+$` against a long
  input) fails the call with "pattern too costly to evaluate". A `format: regex` value over 1,000
  characters is a violation without being compiled. A number a double cannot hold (`1e400`) is
  "number is out of range", and non-finite numbers are rejected.
- The work of one call is bounded. It stops once one list of errors holds 10,000, with "too many
  violations; checking stopped" first and the violations found until then after it. Each `anyOf`,
  `oneOf`, `not` or `if` branch has its own list, dropped once the branch is decided, so a large
  valid value is not refused for them. It also stops once 1,000,000 errors were built in all,
  branches thrown away included, which bounds the time; a value one of whose branches fails
  10,000 times, or whose branches fail 1,000,000 times in all, is refused, valid or not. A
  `format` check that overflows the stack (`hostname` on a huge string) is "value too large to
  check".

## Forms

`ctx.elicit` turns a flat record into the form the client shows. The same annotations shape it:
`@ClewParam(title, description)` gives the field's title and description, and `@Size`, `@Min`,
`@Max`, `@Email` and `@Schema` give `minLength`, `maxLength`, `minimum`, `maximum`, `minItems`,
`maxItems`, `format` and `default`. A record holds strings, URIs, dates (`LocalDate`,
`OffsetDateTime`, `ZonedDateTime`, `Instant`), booleans, numbers, enums, and `Optional` of those.
`@ClewParam` text resolves `${...}` placeholders as tool descriptions do.

Defaults and choices that are known only when the handler runs go in an `ElicitOptions`:

```java
public record Trip(
    @ClewParam(title = "City") String city,
    @ClewParam(title = "Travellers", description = "Up to nine") @Min(1) @Max(9) int count,
    @ClewParam(title = "Extras") List<String> extras) {}

@ClewTool(name = "plan_trip", description = "Plans a trip")
public String plan(ClewContext ctx) {
  ElicitOptions options = ElicitOptions.create()
      .defaultValue("count", 3)
      .choices("city", List.of(Choice.of("cle", "Cleveland"), Choice.of("cin", "Cincinnati")))
      .choices("extras", List.of(Choice.of("bag"), Choice.of("meal")));
  Trip trip = ctx.elicitOrThrow("trip", "Plan your trip", Trip.class, options);
  return "Planned " + trip.city() + " for " + trip.count();
}
```

Choices on a `String` become a single choice (`oneOf` with `const` and `title`); on a
`List<String>` or `Set<String>`, a multi-select (`anyOf`), and such a component can be asked only
with choices. An answer outside the choices is rejected. A component that does not exist, choices
on another type, or a default that does not fit fail with the record and component named. A
default must satisfy the component's bounds too, and be one of its choices. Options are not part of
the elicit's identity, so they may differ from one round to the next. Each distinct options value
costs one schema compile in the elicit it is passed to, so options built from per-call data are
compiled on every request.

- The form carries only the vocabulary the MCP elicitation form allows. A `pattern`, an exclusive
  bound (`@Positive`) or an example is not shown, but the answer is also validated against the
  full schema a tool parameter of the type would get, so they are still enforced.
- Forms use `format: uri` for a `URI` (the answer must be absolute), where a tool argument is
  `uri-reference`.
- An `OptionalInt`, `OptionalLong`, `OptionalDouble` or `@Nullable` component is not `required`.

## Prompt templates

A prompt that builds a long message is easier to read as a template file. Inject
`ClewPromptTemplates` into the bean that holds the prompt, load the template once in the
constructor, and render it with the prompt's arguments:

```java
@Component
public class GreetingPrompts {

  private final ClewPromptTemplate greeting;

  GreetingPrompts(ClewPromptTemplates templates) {
    this.greeting = templates.load("prompts/greeting.txt");
  }

  @ClewPrompt(name = "greeting", description = "Greets someone")
  public String greet(
      @ClewParam(description = "Who to greet") String name,
      @ClewParam(description = "Their language") Optional<String> language) {
    Map<String, Object> values = new HashMap<>();
    values.put("name", name);
    language.ifPresent(value -> values.put("language", value));
    return greeting.render(values);
  }
}
```

With `prompts/greeting.txt` on the classpath (read as UTF-8 from the root of the application's
class loader; a missing or malformed file fails with an `IllegalArgumentException` naming the
path):

```text
Greet ${name} warmly, in ${language:English}.
```

When the client sends no `language`, the map has no such key, so the default applies.

`templates.compile(text)` does the same for text you already hold. A compiled template is
immutable, so keep it and render it from any thread.

The syntax is Spring's:

| Write | You get |
|---|---|
| `${name}` | the value of `name` |
| `${name:default}` | the value of `name`, or `default` when it is missing; the default may be a placeholder |
| `\${name}` | the literal text `${name}` |

A placeholder whose value is missing (absent or `null`) and that has no default makes `render`
throw `IllegalArgumentException("Prompt template value 'name' is missing")`. Text that is not a
well-formed placeholder, such as an unclosed `${`, is literal. A placeholder whose name would be
built from a value, as in `${${key}}`, counts as missing, and its error names no key, so client
text is never echoed. A value renders with `String.valueOf`, with no formatting and no escaping.

A template sees only the values you pass to `render`: never the Spring `Environment`, system
properties or environment variables. Each value is inserted literally, so a value containing
`${...}` is never expanded. Prompt arguments come from the client, and expanding them would let a
client read your configuration.

To use another template engine, declare your own `ClewPromptTemplates` bean; clew's default backs
off.

### Placeholders in annotations

The `title` and `description` of `@ClewTool`, `@ClewPrompt`, `@ClewResource` and
`@ClewResourceTemplate`, and the `description` of `@ClewParam`, can hold `${...}` placeholders.
They resolve once at startup against the Spring `Environment`, so a description can follow
configuration:

```java
@ClewTool(name = "search", description = "Searches ${app.catalog.name:the catalog}")
```

A placeholder with no value and no default fails startup, naming the handler and the attribute.
To keep a literal `${`, escape it with a backslash. In a Java string literal a single `\$` is not a
legal escape, so write two backslashes; Spring sees `\${` and advertises `${`:

```java
@ClewTool(name = "expand", description = "Expands \\${HOME} in paths")
```

Template files are not Java, so they keep the single backslash: `\${name}`.

Nothing else resolves. A name, URI, URI template, `inputSchema` or header is a handler's identity
and routing, and must not change with configuration: a name containing `${x}` is advertised
literally, a `@ClewResource` URI containing `${x}` is rejected as not absolute, and in a
`@ClewResourceTemplate` URI template `${x}` is a literal `$` followed by the variable `{x}`, so
startup fails for want of a parameter `x`.

## Observability

The engine makes Micrometer observations itself, with no clew API around them. Add Spring Boot
Actuator (`spring-boot-starter-actuator`) and clew uses Boot's `ObservationRegistry`: the default
handlers turn each observation into a timer, and a tracer (a Micrometer Tracing bridge) into a
span. Without a registry nothing is observed, at no measurable cost.

| Observation | One per | Span name |
|---|---|---|
| `mcp.server.operation.duration` | request (a SERVER span) | `{method} {target}` for `tools/call` and `prompts/get` (`tools/call get_weather`), else the method |
| `clew.task.round` | task execution round, and the failing of an abandoned task | |
| `clew.step` | executed step; a step replayed from the journal runs nothing and is not observed | |

The names and keys follow the OpenTelemetry MCP semantic conventions, with a `clew.` prefix for
clew's own. Low-cardinality keys, which become metric tags, are always present, with `none` when
they do not apply, so every meter of one name has the same tag keys, as Prometheus requires:

| Key | Value |
|---|---|
| `mcp.method.name` | The method, when registered; else `_OTHER` |
| `gen_ai.tool.name`, `gen_ai.prompt.name` | The registered tool or prompt; a name the client made up is never a value |
| `gen_ai.operation.name` | `execute_tool` on `tools/call` |
| `error.type` | The JSON-RPC error code, `tool_error` for an `isError` result, or the class of an `Error` that escaped with no response |
| `rpc.response.status_code` | The JSON-RPC error code |
| `network.transport` | `tcp` over HTTP, `pipe` over stdio |
| `rpc.system.name`, `jsonrpc.protocol.version` | `jsonrpc`, `2.0` |
| `clew.task.outcome` | On `clew.task.round`: `completed`, `failed`, `cancelled`, `input_required`, `lease_lost` or `handed_off`; `none` on `clew.step` |

High-cardinality keys go on spans only: `jsonrpc.request.id` (control characters removed, at most
64 characters), `mcp.protocol.version`, `mcp.resource.uri` (sanitised the same way),
`clew.task.id` and `clew.step.name`. `clew.task.id` is always the short task ID: the full ID is the
bearer capability for the task, so it never appears in an observation, an MDC key or a log line.
Session attributes (clew is stateless), the client's name and address, and argument, result and
prompt values are never recorded.

A refused call is attributed to the tool it named, since that is a registered name. A
`tasks/cancel` that takes effect is recorded on its request (`clew.task.id`), and the round it
stops ends `cancelled` as well. A round stopped because its lease was lost reports `lease_lost`,
even when the reason was a cancel on another node. The first round of a task runs on its own
thread and is not a child of the `tools/call` span that created it. A request that ends with no
response, because the client went away, has `error.type=none`; the audit records it as
`incomplete`.

**Trace context.** A client can put `traceparent`, `tracestate` and `baggage` in the request's
`_meta`. The request observation reads them from there, so with a tracer the client's span is the
parent, over HTTP and stdio alike. Without them, the parent is what the tracer's propagator falls
back to: with the OpenTelemetry bridge, the current span, which over HTTP is the server span of
the HTTP request.

**Duration buckets.** The request timer gets the semantic conventions' advisory boundaries, 0.01,
0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120 and 300 seconds, from a `MeterFilter` bean
named `clewOperationDurationBuckets`.
`management.metrics.distribution.slo.mcp.server.operation.duration` wins over them. To replace
them, declare your own `MeterFilter` bean with that name.

**Your own names and keys.** Declare a `ClewRequestObservationConvention` or
`ClewTaskObservationConvention` bean, usually extending `DefaultClewRequestObservationConvention`
or `DefaultClewTaskObservationConvention`. `GlobalObservationConvention`, `ObservationFilter` and
`ObservationPredicate` beans apply as Boot applies them to any observation. A task convention
whose `getName()` returns a name renames rounds and steps alike, which is why steps carry
`clew.task.outcome=none` too.

**Turning observations off.** `management.observations.enable.*` and `ObservationPredicate` beans
see each observation's name. `enable.mcp=false` turns off requests (`mcp.server.operation.duration`)
only; `enable.clew=false` turns off task rounds and steps; `enable.clew.task=false` turns off rounds
only, and `enable.clew.step=false` steps only. A task convention that renames them is switched by
its own name. Turning off requests or rounds also turns off their audit (see
[Health, info and audit](#health-info-and-audit)); to drop a metric only, use
`management.metrics.enable.*`.

**MDC.** While it handles a request or runs a task round, the engine sets these MDC keys, then
restores each key's previous value. It never clears the MDC, so your keys and the tracer's
`traceId` and `spanId` stay.

| Key | Set |
|---|---|
| `mcp.method` | On every request |
| `mcp.request.id` | On every request, sanitised and capped as `jsonrpc.request.id` |
| `mcp.tool` | During a `tools/call`, and in a task round |
| `mcp.execution.id` | During a `tools/call`, from when its execution ID is assigned, and in a task round |
| `mcp.task.id` | In a task round, on the runner's thread: the short ID |

`mcp.method` is `_OTHER` for a method that is not registered, and `mcp.tool` is set only for a
tool the caller may use. Over stdio the keys are set on the request's own thread, as over HTTP. To
show them in Boot's log pattern:

```properties
logging.pattern.level=%5p [%X{mcp.method:-},%X{mcp.request.id:-},%X{mcp.task.id:-}]
```

## Health, info and audit

With Actuator on the classpath, clew contributes to Boot's own endpoints. None of them needs a web
server, and each backs off to a bean of your own: one named `clewTaskStoreHealthIndicator` or
`clewInfoContributor`.

**Health.** The `clewTaskStore` contributor reads a task ID that does not exist through the store,
so it checks that the store can read its tasks (the table, the key prefix), beside Boot's own `db`
and `redis` connection checks. The in-memory store is always UP and is never called. The details
hold only `store` (`memory`, `redis`, `jdbc`, or the class name of your own store). A failure is
DOWN with `error`, the exception's class name, never its message, which can hold a JDBC URL or a
host, since the health response is often public; the whole exception is logged at WARN, as Boot's
own indicators log it, on every failing check. There is no timeout of clew's own: Boot bounds no
contributor, and a hung backend hangs Boot's `db` or `redis` check too. Turn it off with
`management.health.clewtaskstore.enabled=false`.

The contributor is in no health group. Add it to the readiness group only on purpose: a store
outage then takes every node out of the load balancer at once.

```properties
management.endpoint.health.group.readiness.include=readinessState,clewTaskStore
```

**Info.** `/actuator/info` gains `clew`: `protocolVersion`, `server` (`name`, `version`), the
counts `tools`, `prompts`, `resources`, `resourceTemplates`, `completions` and `taskTools`,
`transport` (`Streamable HTTP at /mcp`, `stdio`, or `engine only`), `auth` and `tasks.store`.
Counts, never names, since the info endpoint is often public. `auth` is `oauth2` when `clew-oauth2`
is configured and `none` otherwise; `none` means clew's OAuth2 is not in use, not that the
endpoint is open (your own filter chain may secure it). Turn it off with
`management.info.clew.enabled=false`.

**stdio.** An application on the stdio starter has no HTTP endpoint. It can read health and info
over JMX: set `spring.jmx.enabled=true` and
`management.endpoints.jmx.exposure.include=health,info`.

**Audit.** With an `AuditEventRepository` bean (and `management.auditevents.enabled` not false, the
conditions of Boot's own `AuditListener`), each call and each task state change is an
`AuditApplicationEvent`, stored in that repository. The types and keys are constants in
`ClewAuditEvents`, the one stable type in clew's actuate package.

| Type | When |
|---|---|
| `MCP_TOOL_CALL`, `MCP_PROMPT_GET`, `MCP_RESOURCE_READ` | A call that names a registered tool, prompt, resource or resource template; one naming nothing registered is a protocol error and is not audited |
| `MCP_TASK_STATE` | A task became `working`, `input_required`, `completed`, `failed` or `cancelled`, reported once across the cluster by the node whose store write made the change |

- **Principal:** the caller's `ClewIdentity.subject()`, or `anonymousUser` (always over stdio).
- **Call data:** `name` (a resource's registered URI or URI template, never the expanded URI: the
  entry that served the caller, so a hidden resource a template stands in for is never named);
  `outcome`, one of `success`, `tool_error`, `error` (with `code`, the JSON-RPC code) and
  `incomplete` (no response was sent: the call was cancelled or the client went away); `issuer`
  when the identity has one.
- **Task data:** `task` (the short ID), `tool`, `state` (the wire name) and `issuer`.
- Never: argument values, request IDs, tokens, claims, error messages or data.
- Each event carries the time its change happened. A task's `working` is published when its
  request ends, which can be after its first round has published `completed`, so order a task's
  states by timestamp.

**Audit rides on the observations.** clew's audit is an `ObservationHandler`: it sees only the
observations the registry makes. Turning off `mcp.server.operation.duration` (with
`management.observations.enable.mcp=false`, `enable.all=false` or an `ObservationPredicate`) also
turns off the call audit, and turning off `clew.task.round` turns off the task-state audit of
rounds. To drop the metric and keep the audit, deny the meter instead:
`management.metrics.enable.mcp.server.operation.duration=false`.

An `isError` result is `outcome=tool_error` in the audit, a call that reached the tool and failed
there, and `error.type=tool_error` on the observation. Neither is an infrastructure failure: a
dashboard of `error.type` values counts tool errors and JSON-RPC errors apart.

**Denials** are Spring Security's own events. Declare an `AuthorizationEventPublisher` bean and a
call that method security refuses publishes an `AuthorizationDeniedEvent`, which Boot's
`AuthorizationAuditListener` stores as `AUTHORIZATION_FAILURE`:

```java
@Bean
AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher publisher) {
  return new SpringAuthorizationEventPublisher(publisher);
}
```

The refused call is also an `MCP_TOOL_CALL` (or prompt or resource) with `outcome=error`: a record
of the call, beside the record of the denial. Only a refused call is published, never a handler
left out of a list.

**Securing the endpoints.** With `clew-oauth2` and no filter chain of your own, clew's chain covers
`/actuator/**` too, and Boot's management security backs off. Every Actuator endpoint then needs
a token, and any valid MCP token, even a read-only one, can read an exposed `/actuator/auditevents`,
which lists every caller's subject and calls. Platform health probes also need a token. Declare your
own chain that opens what your platform probes and limits the rest to an authority. A chain of
your own replaces clew's default one, so declare the MCP chain as well (see
[Your own filter chain](#your-own-filter-chain)):

```java
@Bean
@Order(1)
SecurityFilterChain actuator(HttpSecurity http) {
  return http.securityMatcher("/actuator/**")
      .authorizeHttpRequests(authorize -> authorize
          .requestMatchers("/actuator/health/**").permitAll()
          .anyRequest().hasAuthority("SCOPE_ops"))
      .oauth2ResourceServer(oauth2 -> oauth2.jwt(withDefaults()))
      .build();
}
```

## Native image

A clew application builds as a GraalVM native image, over HTTP and over stdio. CI builds four images
every week and on demand (Liberica NIK 25), not on pull requests or pushes: the conformance app, against which the full MCP
conformance suite runs; a secured app with OAuth2, method security, validation, prompts, tasks and
Actuator, once on JDBC and once on Redis; and a stdio app, driven as a subprocess.

Contributors run the same four legs with `./native-acceptance.sh`. It installs Liberica NIK 25 and
Node.js LTS with [mise](https://mise.jdx.dev) (never touching your mise config), builds the images,
runs each against its tests (the redis leg starts a `redis:8-alpine` container, which needs Docker)
and prints a table of results, test counts, build times and binary sizes. `--leg <name>` (repeatable:
`conformance`, `jdbc`, `redis`, `stdio`) runs only some legs; `--host <ssh-host>` runs the committed
`HEAD` on another machine, over a git bundle and a throwaway clone; `--keep` keeps the binaries (or,
with `--host`, the remote clone). Logs are in `target/native-acceptance/`.

Build with Spring Boot's `native` profile. With `spring-boot-starter-parent` as the parent:

```bash
./mvnw -Pnative native:compile
```

Without that parent, run the `spring-boot-maven-plugin`'s `process-aot` goal and the
`native-maven-plugin`'s `compile-no-fork` goal in a profile of your own, as `clew-native-smoke`'s
`pom.xml` does.

Handlers need nothing: at build time clew registers the reflection for every handler method, its
parameter and return types (schemas are still generated at startup, from those hints), every
`@ClewTool(inputSchema)` file, clew's own model types, templates under `prompts/**` and the JDBC
reference scripts (so `spring.sql.init` finds them). Method security works without
`@EnableMethodSecurity`: clew registers Spring Security's own hints for `@bean` references in
expressions, and each superclass and interface that declares a handler method, so an annotation
on the interface or superclass method a handler implements is found in an image as on the JVM
(on its class and as a meta-annotation, it needs nothing). What remains is yours:

- **Types a handler names only in its body.** AOT sees a handler's signature, not its code.
  Register these with Spring's `@RegisterReflectionForBinding` on any configuration class:
  - elicited types (`ctx.elicit(..., Answer.class)`);
  - step result types, including the element types of a `TypeRef` (`new TypeRef<List<Receipt>>() {}`
    needs `Receipt`);
  - error data you put in a `ClewToolException`, `ClewProtocolException` or `TranslatedError`.

  ```java
  @Configuration(proxyBeanMethods = false)
  @RegisterReflectionForBinding({Answer.class, Receipt.class, Problem.class})
  class NativeBindings {}
  ```

  A record without hints fails with GraalVM's own error, `UnsupportedFeatureError: Record components
  not available for record class <Type>`, which names it; the server logs it at ERROR and the client
  gets -32603. A plain class (not a record) used as error data fails silently instead: it is
  written as `{}`.
- **Templates outside `prompts/**`.** A native image holds only the resources registered at build
  time. Register other paths yourself (`load` says so when a template is missing in an image):

  ```java
  @Configuration(proxyBeanMethods = false)
  @ImportRuntimeHints(TemplateHints.class)
  class NativeTemplates {}

  class TemplateHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints.resources().registerPattern("templates/mcp/*.txt");
    }
  }
  ```
- **The concrete type on `@Bean` methods that return handler beans.** AOT knows a bean by the
  declared return type of its `@Bean` method; one declared as an interface or a supertype hides the
  handlers of the class behind it, and in an image they are not there at all.

**Fixed at build time.** Spring AOT evaluates conditions when the image is built, so whatever a
condition reads is frozen into the image: `clew.tasks.store` and which store module is present,
`clew-oauth2`, the transport, `clew.stdio.enabled`, `spring.main.web-application-type`, the profiles
active at build time, and your own `@Profile` and `@ConditionalOnProperty` handler beans. Build one
image per configuration (the smoke app builds one per store, with the store's profile passed to
`process-aot`). Setting `clew.stdio.enabled=false` on a stdio binary turns off only the stdout
guard, which reads it at run time; the transport stays on. Profile-specific configuration files are
still read at run time. A `${...}` placeholder in a property that a condition reads, such as
`spring.security.oauth2.resourceserver.jwt.public-key-location`, needs a value when the image is
built, even if a different one is used at run time.

**A native stdio binary.** A client runs it as the command itself; the `-Xlog` options in
[Serving over stdio](#serving-over-stdio) are JVM options and do not apply:

```json
{ "mcpServers": { "weather": { "command": "/path/to/weather-server" } } }
```

It answers its first request in tens of milliseconds, against about half a second on the JVM. Do
not build a stdio binary with GraalVM's `-R:MissingRegistrationReportingMode=Warn`: its reports go
to standard output before the guard is in place.

**Spring AOT on the JVM.** With `-Dspring.aot.enabled=true`, the handler scan looks only at the
beans AOT processing marked as holding handlers. A handler bean registered some other way, such
as from an `ApplicationContextInitializer` or at run time, is not scanned.

**Problems in other libraries.** clew ships no hints or flags for other libraries' internals. Three
gaps showed up in our native runs; this is what our test app does about each:

- **Redis (Lettuce, Netty) on JDK 25.** The image hangs on shutdown in Lettuce's event-loop threads:
  Netty frees direct buffers through a shared arena, which a native image does not support unless
  asked ([netty#17172](https://github.com/netty/netty/issues/17172)). `clew-native-smoke` builds
  with `-H:+UnlockExperimentalVMOptions -H:+SharedArenaSupport` (experimental; it works on Liberica
  NIK 25.0.5.1). Moving Netty's `CleanerJava25` to run-time initialization is refused, since Netty's
  own metadata initializes it at build time.
- **`authentication.name` with JWT callers.** Spring Security registers
  `AbstractAuthenticationToken`'s public methods, but not those of the resource server's
  `JwtAuthenticationToken`, which declares its own `getName()`. In an image, an expression such as
  `#signer == authentication.name` fails with `EL1008E` and the call is refused. Our test app
  registers the type:

  ```java
  @Configuration(proxyBeanMethods = false)
  @ImportRuntimeHints(JwtAuthenticationHints.class)
  class SecurityHints {}

  class JwtAuthenticationHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints.reflection()
          .registerType(JwtAuthenticationToken.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
  }
  ```
- **Actuator's JVM metrics** log one WARN at startup, `GC notifications will not be available`,
  since a native image has no garbage-collector MXBean. It is harmless.

## Building

```bash
./mvnw -Pci verify
```

### Benchmarks

`clew-benchmarks` holds JMH benchmarks of the request path: `tools/call` with no arguments,
`tools/call` with a nested record argument, and `tools/list` with fifty tools, with fifty tools
behind method-security gates, and with two hundred. Each call builds the
request context, runs `ClewEngine.handle` and encodes the response, below the HTTP layer. They
report the average time per call. No build phase runs them, and the module is never published.
Build the jar, then run it:

```bash
./mvnw -pl clew-benchmarks -am -DskipTests -DskipITs package
java -jar clew-benchmarks/target/clew-benchmarks.jar
```

Add `-rf json -rff jmh-result.json` to write the results to a file, or `-f 1 -wi 1 -i 2 -w 2s -r 2s`
for a quick run. Treat the numbers as a baseline on your machine, not as a promise. A workflow runs
the benchmarks on every push to `main` that changes more than docs: it comments on a benchmark
that is 20% slower than the last run and fails on one that is 50% slower.

## What's in a name?

A *clew* is a ball of thread, and the word is the source of *clue*. In the Greek myth, Ariadne
gave Theseus a ball of thread before he went into the Labyrinth to face the Minotaur. He unwound
it as he went, and followed it back out. That is the library's design:

| The myth | clew |
|---|---|
| The thread Theseus unwinds | The replay journal |
| Each knot along it | A finished step, recorded as it completes |
| Following the thread back | After a node is lost, another replays the journal and resumes the task at its first unfinished step |
| Ariadne's ball, held outside the labyrinth | The shared task store (Redis or JDBC), which outlives any one node |

## Acknowledgements

Mutation testing runs on [PIT](https://pitest.org) with [Arcmutate](https://www.arcmutate.com),
which reports surviving mutants on every pull request. Arcmutate provides clew's licence free of
charge. Thank you.

## License

[Apache License 2.0](LICENSE)
