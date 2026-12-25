# Tasks and Task Stores

A task is a long-running tool call that the client polls instead of waiting on. Clew implements the
`io.modelcontextprotocol/tasks` extension (SEP-2663). By default a task lives in memory on one node
and is lost on restart. With a Redis or JDBC store, tasks are shared between nodes and survive
restarts, and a node that is lost has its tasks resumed by another.

## A task tool

`@ClewTask` goes beside `@ClewTool` on a method (alone it fails startup, naming the method):

```java
@ClewTask
@ClewTool(description = "Surveys a trail checkpoint by checkpoint")
public SurveyReport surveyTrail(
    @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
    @Schema(description = "How many checkpoints to walk, 1 to 10") @Positive @Max(10)
        int checkpoints,
    ClewToolContext ctx) {
  List<String> notes = new ArrayList<>();
  for (int n = 1; n <= checkpoints; n++) {
    int checkpoint = n;
    notes.add(ctx.step("checkpoint-" + n, String.class, () -> walk(trailId, checkpoint)));
    ctx.progress(Progress.of(n).withTotal(checkpoints).withMessage("Checkpoint " + n));
  }
  return new SurveyReport(trailId, checkpoints, notes);
}
```

For a client that declares the extension, the tool runs synchronously until its first
`ctx.step`. That step hands the call off to a task: the client gets a `CreateTaskResult` to poll,
and the handler resumes in the background from the top, with earlier answers and step results
replayed rather than run again. A tool that returns before any step gives an ordinary result and
no task, and a tool with no `ClewToolContext` parameter, which cannot step, becomes a task before it
runs. An elicitation before the first step is answered in ordinary rounds (see
[Elicitation](elicitation.md)). The task keeps the call's execution ID, so `StepKey`s are the same
across the handoff.

`@ClewTask` has two attributes:

- `required` (default `false`): when `true`, a client that did not declare the tasks extension
  gets -32021 before the handler runs. When `false`, that client's call runs synchronously, as an
  ordinary tool call.
- `onTakeover` (default `TakeoverPolicy.RESUME`): what happens when the node running the task is
  lost. `RESUME` replays the task from its journal on another node. `FAIL` fails the task with
  "Task execution was lost", for a tool whose work must not be replayed.

The server alone decides whether a call becomes a task: a client's `task` request parameter is
ignored. `server/discover` advertises the extension, and the methods `tasks/get`, `tasks/update`
and `tasks/cancel` exist, only when at least one task tool is registered.

### What a task runs as

After the handoff the task runs on a background virtual thread with no request context: no request
attributes and no MDC, on every node, the creating node included. With Spring Security, its
`SecurityContext` holds an `Authentication` [rebuilt from the creator's
identity](security.md#the-authentication-a-handler-sees), so `@PreAuthorize` works in a task.
The handler starts again from the top there, so even its code before the first step runs without
that context. Put side effects in steps, and pass `key.value()` downstream as an idempotency key:
a step can still run twice if the node is lost before its result is recorded.

No access token is stored, so a tool that needs the caller's credentials is not a task tool. Tool
arguments come from the client, so they are never proof of identity, and they are stored with the
task until its ttl.

### The protocol

- `tasks/get` returns the task's status and status message, with `inputRequests` while it is
  `input_required`, `result` when `completed` and `error` when `failed`. A task is `working`,
  `input_required`, `completed`, `failed` or `cancelled`; the last three are final.
- `tasks/update` delivers `inputResponses`. The answer to the pending prompt resumes the task
  exactly once however many updates race; an answer to any other key is ignored; the update is
  acknowledged either way. A task asks for one input at a time.
- `tasks/cancel` sets a `cancelled` status and acknowledges; a final task is acknowledged
  unchanged. The node running the task interrupts it at once; any other node running it sees the
  cancellation within one heartbeat. Either way `ctx.isCancelled()` turns true and anything the
  execution produces afterwards is discarded. **`tasks/cancel` is the only way to cancel:**
  `notifications/cancelled` is ignored. The interrupt never cuts short a store write of clew's
  own, but it does cut short yours: a JDBC call your task is waiting in can lose its connection,
  which the pool then replaces.
- All three require the extension on the request (else -32021). A task ID that is malformed,
  unknown, expired or owned by another caller gets the same -32602 "Task not found".
  `tasks/result` and `tasks/list` are not methods.
- Progress reported inside a task becomes its status message, not a notification, written at most
  once per `clew.tasks.status-interval`; a write the store fails on is dropped with a warning and
  the task goes on. A failed task's status message is its error's message.

A returned value, a `ClewToolException`, a translated exception, an argument error and any other
unexpected exception complete the task with a `CallToolResult` (an `isError` one for the failures,
as for a plain call). A `ClewProtocolException`, a replay divergence (-32602), a journal over
`clew.tasks.max-journal-size` (-32603) and a lost node under `FAIL` fail the task with that error.
Status messages are stored without NUL characters, which PostgreSQL text cannot hold; the error a
task failed with keeps them.

## Choosing a store

Add a store module (they are optional dependencies of clew's auto-configuration) and the Spring
Boot starter for its backend.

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

`clew.tasks.store` takes `memory`, `redis` or `jdbc` (any case). Left unset:

1. If `clew-task-redis` is on the classpath, the Redis store is used. **Redis wins over JDBC** when
   both modules are present.
2. Otherwise, if `clew-task-jdbc` is, the JDBC store is used.
3. Otherwise, the in-memory store is used.

Set the property to choose on purpose; `clew.tasks.store=memory` always means memory. Mistakes fail
startup rather than fall back to memory quietly:

- a named durable store whose module is absent (`clew.tasks.store=redis` without `clew-task-redis`)
  fails, naming the missing dependency;
- a durable module without its connection (no `RedisConnectionFactory`, no `DataSource`) fails
  with Spring's own missing-bean message;
- a blank `clew.tasks.store` fails.

Declare a `TaskStore` bean of your own and it replaces all of these.

The in-memory store is single-node: tasks are lost on restart, not shared between nodes, and kept
until their ttl.

### Redis

Each task is one hash at `<prefix>task:<taskId>`. `clew.tasks.redis.key-prefix` sets the prefix
(default `{clew:tasks}:`). For the active-task caps the store also keeps sorted sets beside the
tasks: `<prefix>active` and one per owner, `<prefix>active:<SHA-256 hex of the owner>` (the owner's
text never appears in a key), so stores with different prefixes on one Redis count apart. A count
drops the set members that have expired by the counting node's clock, so a node whose clock runs
ahead drops the tasks within its skew of expiry from every node's counts. One more set,
`<prefix>leases`, holds the working tasks by when their lease expires, to find lost ones. It has no
expiry, so a `volatile-*` policy cannot evict it. Redis must keep the other keys until they expire:
use the `noeviction` policy, or a `volatile-*` one, never `allkeys-*`, which may evict tasks and
skew the counts.

**Redis Cluster.** The store runs on standalone, replicated and clustered Redis alike. The prefix
carries a hash tag, so every key of the store hashes to one slot and every script's keys sit on one
node: a prefix with a non-empty `{...}` is used as it is, and any other is wrapped in braces
(`app:` becomes `{app:}`). One slot means one node holds all of a store's tasks; to spread tasks
across a cluster, run several applications with different prefixes.

### JDBC

The table is yours to create: clew never runs DDL. `clew-task-jdbc` ships one reference script per
database, `org/jwcarman/clew/task/jdbc/schema-postgresql.sql`, `schema-mysql.sql`,
`schema-mariadb.sql` or `schema-h2.sql`, to apply with Flyway, Liquibase, `spring.sql.init` or by
hand. Each can run on every startup: it does nothing if the table exists (the PostgreSQL and H2
scripts also add a missing index). With `spring.sql.init`:

```properties
spring.sql.init.mode=always
spring.sql.init.schema-locations=optional:classpath:schema.sql,classpath:org/jwcarman/clew/task/jdbc/schema-postgresql.sql
```

`schema-locations` replaces Spring Boot's default, `schema.sql`: list your own scripts too, as
here. With `mode=always` your scripts, and a `data.sql`, also run at every startup.

The store is created after Spring Boot's database initialization, so a table that Flyway,
Liquibase or `spring.sql.init` creates is there in time; a migration you run some other way must be
done before the store is created. If the table does not exist, startup fails naming the script for
the database and `clew.tasks.jdbc.table-name`. That check queries the database at startup, so it
must be reachable then.

**Table name.** To use another name, replace `clew_task` throughout the script (the table and the
index names) and set `clew.tasks.jdbc.table-name` (default `clew_task`; an identifier, optionally
`schema.name`) to the same name.

**The schema.** Times are epoch milliseconds, and `expires_at` is `created_at + ttl_ms`; the JSON
columns hold `TaskJson` text. The `owner` column holds the task's owner key, `owner_hash` the
lowercase hex SHA-256 of its UTF-8 bytes (null when anonymous), and `attributes` its free-form
JSON; `attempts` is the count `clew.tasks.max-attempts` is checked against. Three indexes serve the
queries that scan: `expires_at` for the expiry sweep, `(state, expires_at)` for the active-task
total, and `(owner_hash, state, expires_at)` for one owner's count, which compares the owner itself
as well. On MySQL the table uses `utf8mb4_0900_bin`, so that IDs, owners and keys compare exactly,
as on the other databases. One MariaDB schema serves every version from 10.6: it uses
`utf8mb4_nopad_bin`, so MariaDB compares exactly like MySQL and PostgreSQL.

Each store call takes its own connection, not the one a caller's JDBC or JPA transaction holds. A
call that writes runs in a transaction of its own, so a task created inside an application
transaction is kept even if that transaction rolls back. A read, such as each `tasks/get` poll, is
one `SELECT` outside any transaction; inside a caller's transaction it runs in one of its own. The
`DataSource` must therefore be able to hand out a second connection to a thread that already holds
one. Under JTA, give the store a `DataSource` that is not XA, in a `JdbcTaskStore` bean of your own:
an XA pool enlists every connection in the caller's transaction. Expired rows are deleted after a
task is created, at most once a minute.

## Limits

- `clew.tasks.max-running` (default `256`) is the most task executions one node runs at once. A
  task created or resumed on a full node is stored without a lease; a node with room finds it within
  `clew.tasks.heartbeat-interval`, or at the next `tasks/get` or `tasks/update`, and runs it.
- `clew.tasks.ttl` (default `1h`, at most 365 days) is how long a task is kept after it is created,
  and `clew.tasks.poll-interval` (default `1s`) the poll interval clients are told.
- `clew.tasks.max-journal-size` (default `1MB`) bounds a task's journal.
- `clew.tasks.status-interval` (default `1s`) is the least time between an execution's progress
  status messages.
- `clew.tasks.max-attempts` (default `5`, at least 1) is the most times a task is started: its
  first execution counts, and so does every start after it has run, whether its node crashed or
  shut down gracefully. An input round does not count, and neither does a task parked on a full
  node before it ever ran. A start past the limit fails the task with -32603 "Task exceeded its
  attempts" instead of running it again, so a step that crashes its node, or always outlives its
  lease, is not replayed for the task's whole ttl. Size the limit for the restarts and rolling
  deploys a task may live through.

### Active-task caps

A task is active until it is completed, failed, cancelled or past its ttl.
`clew.tasks.max-active-per-owner` (default `100`) caps one owner's active tasks, with every
anonymous caller counted as one owner, and `clew.tasks.max-active` (default `10000`) caps them
across the cluster. Both are checked when a task tool hands off, before the task is created: over
either, `tools/call` fails with JSON-RPC error -32000 "Too many active tasks" and nothing is
stored. A node counts the task starts it has in flight along with the stored tasks, so calls on one
node never pass a cap; calls racing on other nodes at the same instant can, by about one per node.
The caps bound active tasks only: a finished task is not counted and stays in the store until its
ttl, journal and all. They are no substitute for authentication or
[rate limiting](security.md#rate-limiting), so put task tools behind one.

### Expiry

A task past its ttl is gone: `tasks/get`, `tasks/update` and `tasks/cancel` treat it as unknown on
every store, whether or not the store has deleted it yet.

## Identity

A task belongs to the caller that created it. Its owner is the caller's `ClewIdentity.key()`, the
JSON array text `["<issuer>","<subject>"]` (`[null,"<subject>"]` with no issuer, null when
anonymous), and only that owner may `tasks/get`, `tasks/update` or `tasks/cancel` it. Its
attributes hold the whole identity, `{"identity":{"issuer":...,"subject":...,"claims":{...}}}`,
with no `identity` for an anonymous caller. On every node, takeovers included, the handler's
`ctx.identity()` is rebuilt from them, claims and all, with one Java type per JSON kind on every
store: `String`, `Boolean`, `Long` for an integral number, `Double` for a fraction (`2.0`
included) and `List<String>` for an array of strings.

The claims are a snapshot taken when the task is created and never refreshed, so a handler that
authorizes on them inside a task acts on the authority of that moment. A task whose rebuilt key is
not exactly its owner fails with -32603 and its handler never runs; that check catches an
inconsistent record, not tampering, since the store is trusted. The claims sit in the store in
plain text until the task expires, so copy only the claims tasks need (see
[Security](security.md#the-caller)).

## Running several nodes

All nodes share one store and the same `clew.encryption` keys. Every node needs its own
`clew.tasks.node-id`, unique across the cluster and at most 255 characters (a random one is
generated when it is unset, so only a fixed ID needs care).

The node running a task holds a lease that a heartbeat (`clew.tasks.heartbeat-interval`, default
`10s`) renews for `clew.tasks.lease-duration` (default `30s`). Every node with room for another task
also looks for lost ones, once per heartbeat interval: `working` tasks whose lease has expired, or
that wait for a node with room. It claims each atomically, so one node gets it, and a `tasks/get` or
`tasks/update` that reads such a task claims it at once. So a task is finished even if its client
never comes back: with the defaults, a crashed node's tasks go on within about 40 seconds of the
crash, on another node or on the same one after a restart. A node starts to look when Spring starts
`@Scheduled` methods: every lifecycle bean and the web server have started, but an
`ApplicationRunner` may still be running. A client that no longer wants a task cancels it. With
`onTakeover = RESUME` the handler replays from the journal, so recorded steps and answers return at
once and work continues at the first unfinished step; with `FAIL` the task is failed. A takeover is
logged at INFO and a failure by `FAIL` at WARN. The heartbeat never waits on one task's store call:
a renewal that finds a write of the task in flight is made by that write before it lets go, so a
task that writes all the time keeps its lease.

A node that does not have a task's tool, as during a rolling deploy that adds one, runs nothing of
the task: it keeps an answer from `tasks/update`, and a node that has the tool claims and runs the
task. A tool you remove for good leaves its unfinished tasks `working` until their ttl. A search
looks at no more than `clew.tasks.max-running` tasks, so if that many are left, it may not reach
the others behind them until those expire; a client's read still does. Let a tool's tasks finish
before you remove it. A node that shuts down gracefully releases the leases of its `RESUME` tasks,
so another node takes them over within a heartbeat interval, or at the next read (each such takeover
counts an attempt); a
`FAIL` task keeps its lease until it expires and is then failed, since its work must not be
replayed. Keep the store client's command timeout shorter than `clew.tasks.lease-duration`, so that
a hung store call ends before the lease it renews runs out.

**Clocks.** Each node judges a lease by its own clock, so the nodes' clocks must agree within
`clew.tasks.lease-duration` minus `clew.tasks.heartbeat-interval` (20 seconds at the defaults). A
node whose clock runs further ahead sees a healthy lease as expired, fails its `FAIL` tasks and
takes over its `RESUME` tasks. Startup fails unless the heartbeat interval is at most half the
lease duration. Run NTP (or chrony) on every node. The Redis store gives each task key an expiry
the node computes from its own clock, and Redis deletes the key when its clock passes it, so a
Redis clock ahead of the nodes deletes tasks early.

Every time clew reads (replay tokens, leases, task timestamps, and the stores' expiry checks and
sweeps) comes from the application's `java.time.Clock` bean when exactly one exists (one marked
`@Primary` counts as the one), else from the system UTC clock; two `Clock` beans fail startup. A
test can control task timing with a fixed or mutable `Clock`. Keep the clock near real time: a
clock far behind deletes Redis task keys at once and one far ahead keeps them. clew registers no
`Clock` bean of its own.

An application with no task tool starts no heartbeat thread and no runner. The lease renewals and
the search for lost tasks each run on a scheduler clew builds from Boot's
`SimpleAsyncTaskSchedulerBuilder`, on a daemon thread of its own (`clew-heartbeat-1-1` renews and
`clew-heartbeat-2-1` searches), so a slow search delays no renewal. The scheduler logs whatever a
tick throws, an `Error` included, and runs the next tick as scheduled.

## Your own store

`TaskStore` (`org.jwcarman.clew.engine.task`) is a set of typed operations, each with a guard that
the store checks and applies as one atomic step, or changes nothing, so a backend can implement
each as a single conditional write. It has twelve methods:

| Method | Does |
|---|---|
| `create` | Stores a new task; the guard is that no task with that ID exists |
| `get` | Returns the task as stored (expiry is the caller's to judge) |
| `claim` | Takes the lease of an abandoned `WORKING` task |
| `renewLease` | Renews the lease of a running task; a graceful shutdown renews it to a deadline of now, which releases it |
| `recordJournal` | Writes a running task's journal |
| `reportStatus` | Writes a running task's status message |
| `settle` | Settles a running task as `COMPLETED` or `FAILED` and clears its lease |
| `awaitInput` | Stops a running task to wait for input and clears its lease |
| `resume` | Resumes a task waiting for input with the client's answer |
| `cancel` | Cancels a task that is not final |
| `countActive` | Counts the active tasks, the owner's and the total, for the caps |
| `abandoned` | Lists up to a limit of the tasks `claim` would accept now, for the search each node makes |

**When the store fails.** An operation may throw any `RuntimeException` when its backend fails,
and clew then treats its outcome as unknown:

- A journal write or a settle is retried while the lease lasts. If it still fails, it is logged at
  WARN, the execution stops, and its lease lapses into a takeover.
- A claim, resume or lease renewal is read back to learn whether it applied.
- A status update is dropped with a warning; the task goes on.
- A task that was created but could not start is failed.
- Any other failure, such as a `get` or a `create`, reaches the transport, which answers the
  request with an internal error (-32603).

Declare a `TaskStore` bean to use one, and run `TaskStoreContract` from `clew-task-tck` against it:
it pins every guard, exact comparison of owners and keys, four races run 200 times each, expired
tasks being absent, the active counts, a 1 MiB journal and status messages with supplementary and
control characters. A test class extends it, supplies a store and implements `sweep()`, which
runs the store's deletion of expired tasks, or does nothing where the backend expires them itself.

A task's owner is an opaque string, compared exactly (null is anonymous); its `attributes` are a
JSON object the store keeps and returns untouched. `get` returns a task past its ttl as stored: the
caller judges expiry. `countActive(owner, now)` counts the owner's and all tasks that are neither
terminal nor expired. `abandoned(now, limit)` is asked every heartbeat interval by every node, so
give it an index or a set that leaves out the finished tasks. `claim` counts one more attempt when
it replaces an expired lease (a crashed one, or one a graceful shutdown released), and none when the
task has no lease. A store never mutates a JSON tree it is given. `TaskJson` writes the trees as
text and reads them back with their exact numbers.

Store the names of `TaskState` and `TakeoverPolicy` freely: they are frozen. After 1.0, `TaskStore`
gains no abstract method: a new operation arrives as a `default` method that keeps today's
behaviour or throws `UnsupportedOperationException`, so an existing store keeps working. Build the
records a store returns (`TaskRecord`, `TaskRequest`, `TaskPhase`, `TaskInput`) through their
builders, such as `TaskRecord.builder()`, which check what the constructors check: the builders
are the stable construction path, and the canonical constructors may gain components after 1.0. A
component added then has a builder default (null or zero), so an existing store keeps compiling;
data a store need not know about can travel in the attributes instead. `Lease` and `ActiveCounts`
are built through their constructors.
