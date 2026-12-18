# clew milestone 5: durable task stores and multi-node — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Tasks survive the loss of a node and work across a cluster. Two durable `TaskStore`
modules ship: `clew-task-redis` and `clew-task-jdbc` (PostgreSQL, MySQL/MariaDB and H2). Both
pass one published store contract kit. Testcontainers tests with two live nodes prove takeover,
cancel and exactly-once resume. The M4 carry-overs land: a per-node running cap, orphan settling,
a heartbeat that survives failures, throttled status writes and a diagnostic message on failed
tasks.

**Architecture:**
- **One serialized form.** `TaskRecordCodec` (public, in `engine.task`) turns a `TaskRecord` into
  versioned JSON text and back. Every durable store stores that text and nothing else of the
  record, apart from the version and expiry columns it needs. The codec is lossless:
  - instants and the ttl are ISO-8601 strings;
  - numbers are read exactly.
- **Optimistic compare-and-set, portable.** Both stores keep a `version` number beside the record.
  `update` works as follows:
  1. read the record and its version;
  2. apply the mutation;
  3. write only if the version is unchanged;
  4. otherwise re-read and retry, at most 64 times.

  Redis does the compare-and-set in a Lua script. JDBC does it with one conditional `UPDATE`. No
  locks are held and no database-specific locking SQL is used.
- **The contract is executable.** `clew-task-tck` publishes `TaskStoreContract`, an abstract
  JUnit 5 suite. The in-memory, Redis and JDBC stores each extend it. A third-party store can
  extend it too.
- **Selection is explicit when it must be.** Each store module auto-configures its store when it
  is the only durable store on the classpath, or when `clew.tasks.store` names it. A durable
  module that can't start, or two of them with no `clew.tasks.store`, fails startup with a message
  naming the fix. A durable store never silently falls back to memory.

**Tech Stack:** unchanged from M4: Java 25, Spring Boot 4.2.1 (BOM), Jackson 3, oss-parent 1.2.0.
New, all versions from the Spring Boot BOM:
- `spring-boot-data-redis` (Lettuce);
- `spring-boot-jdbc` (`JdbcClient`);
- Testcontainers 2.x (`testcontainers-junit-jupiter`, `testcontainers-postgresql`,
  `testcontainers-mysql`; Redis through `GenericContainer`);
- H2, PostgreSQL and MySQL drivers (test scope).

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md).
Read §9 (in full), §2, §5, §13, §14 and §15. Task 0 amends §9.2, §14, §17 and the module table;
read the amended text.
**Roadmap:** [`2026-12-17-clew-roadmap.md`](2026-12-17-clew-roadmap.md), row 5.
**Carry-overs:** [`2026-12-18-clew-m4-carryovers.md`](2026-12-18-clew-m4-carryovers.md).

## Findings that shape this plan

1. **A durable store hands back decoded trees.** Today `TaskRunner.settled(...)` (three call
   sites) checks an update took effect by comparing the outcome tree with `Objects.equals`. The
   comparison holds in memory, because the store returns the same objects. After an encode and a
   decode, number node kinds can differ: a `DoubleNode` `1.5` read exactly is a `DecimalNode`. The
   check would then report that a successful settle failed. Task 1 compares
   `executionId`, `state` and `lastUpdatedAt` instead. A store that round-trips every call proves
   it.
2. **`create` can run inside the application's transaction.** The handoff happens inside the
   handler, within `ctx.step`. If the tool method is `@Transactional`, a JDBC `INSERT` that joins
   that transaction is invisible until commit, and gone on rollback. That breaks SEP-2663's strong
   create. So every JDBC store call runs in its own `REQUIRES_NEW` transaction, on a transaction
   manager the store owns.
3. **Task IDs are 22 characters** (16 random bytes, base64url, `TaskIds.newId()`).
   `VARCHAR(64)` leaves room for a third-party ID scheme.
4. **Expiry is the engine's job.** Design §9.2: the backend's own TTL is garbage collection only.
   Redis sets `PEXPIREAT` to `createdAt + ttl`. JDBC deletes expired rows on a timer. Every read
   still goes through `TaskRecord.expired(now)` in the engine.

## Revision: each store owns its representation (James, 2026-12-18; supersedes Decisions 2–5 and the bullets below where they differ)

- The engine imposes no storage format.
- `TaskJson` (public, `engine.task`) is only a helper for JSON trees: `write(JsonNode)` and `read(String)`, with exact reads, normalised floats and stable text.
- Each store maps `TaskRecord` itself and writes only what changed. Redis uses one hash of fields plus `version`. JDBC uses one column per part, with times as epoch-millisecond `BIGINT`s.
- The TCK compares records by content: scalars with `equals`, trees by their `TaskJson` text.
- The task records hold millisecond instants.
- The SPI became typed, guarded operations (`claim`, `renewLease`, `settle`, and so on) in place of `update(UnaryOperator)`.
- The bullets that follow are the Redis and JDBC layouts, not a shared engine API.

### Earlier per-field draft (layout guidance only)

- **`TaskFields` replaces `TaskRecordCodec`** in `engine.task` (public). It maps a record to a flat map of named fields and back, and computes what changed.
  - `toFields(TaskRecord)` returns a `Map<String,String>` with null parts omitted.
  - `fromFields(Map<String,String>)` rebuilds the record.
  - `changes(TaskRecord before, TaskRecord after)` returns the changed fields. A null value means remove.

  The field names are snake_case constants:
  - `task_id`, `execution_id`, `tool_name`, `principal`, `on_takeover`;
  - `created_at`, `ttl_ms`, `state`, `status_message`, `last_updated_at`;
  - `lease_owner`, `lease_expires_at`, `pending_key`;
  - the trees: `arguments`, `client_capabilities`, `outcome`, `pending_request`, `input_responses`, `journal`.

  Instants are epoch milliseconds; trees are exact JSON text, with floats normalised as the codec does today.
- **Records hold millisecond instants.** `TaskRequest`, `TaskPhase` and `Lease` truncate instants and the ttl to milliseconds on construction, so millisecond storage is lossless.
- **Redis:** one hash per task holding those fields plus `version`. Create is a Lua script that writes all fields only if the key is absent. Update is a Lua script that checks `version`, `HSET`s the changed fields, `HDEL`s the removed ones and bumps `version`. Reads use `HGETALL`.
- **JDBC:** one column per field. Times are `BIGINT` epoch milliseconds, trees use the platform text type, and `version` and `expires_at` are added. An update is `UPDATE … SET <changed columns>, version = ? WHERE task_id = ? AND version = ?`. Column names come from the fixed field list, never from input.
- **Only changed fields are written:** a lease renewal writes the two lease fields and `version`.
- **The TCK compares records through `TaskFields.toFields`.**

## Decisions (controller, 2026-12-18; Decision 1 is James's)

1. **Module names are `clew-task-redis` and `clew-task-jdbc`** (James). Each module holds its
   store. The auto-configuration and the `clew.tasks.<store>.*` properties live in
   `clew-spring-boot-autoconfigure`, which depends on both store modules as optional
   dependencies; a user adds the store module and Boot's Redis or JDBC starter.
2. **Codec format:** a JSON object with `"v": 1` and the record's fields by name. The nested
   records are objects; trees are embedded as-is; instants use `Instant.toString()`; the ttl uses
   `Duration.toString()`; enums use their Java names. Decoding rejects an unknown `v` with
   `IllegalArgumentException`. The mapper is a private `JsonMapper` that reads floats as
   `BigDecimal` (`USE_BIG_DECIMAL_FOR_FLOATS`) without stripping trailing zeros, and integers at
   their natural size. The tests are the contract: `1.10` stays `1.10`, and `2^70` stays exact.
   - It is neither the application mapper nor the HTTP wire mapper (two mappers rule: record
     trees are never bound user types).
3. **The round-trip contract:** `encode(decode(encode(r))).equals(encode(r))`. Equality of
   records after a round trip is not promised (Finding 1).
4. **Redis layout:**
   - one HASH per task at `<prefix><taskId>`, with the prefix from `clew.tasks.redis.key-prefix`
     (default `clew:task:`);
   - fields `v` (the version, starting at 1) and `r` (the codec text);
   - create is one Lua script: fail if the key exists, else `HSET v 1 r <text>` and
     `PEXPIREAT <expiry ms>`;
   - update is one Lua script: compare `v`, then `HSET` and `PEXPIREAT`; it returns 1 or 0.

   Scripts are inline Java strings, not classpath resources (one fewer native hint at M7).
   One key per operation keeps Redis Cluster safe without hash tags.
5. **JDBC table:**

   ```sql
   CREATE TABLE <table> (
     task_id    VARCHAR(64) NOT NULL PRIMARY KEY,
     version    BIGINT      NOT NULL,
     expires_at BIGINT      NOT NULL,
     record     <text type> NOT NULL
   );
   CREATE INDEX <table>_expires_at ON <table> (expires_at);
   ```

   - The text type is `TEXT` on PostgreSQL, `LONGTEXT` on MySQL/MariaDB and `CLOB` on H2. The
     scripts are `org/jwcarman/clew/task/jdbc/schema-{postgresql,mysql,h2}.sql`; MariaDB uses
     `mysql`.
   - `expires_at` is epoch milliseconds of `createdAt + ttl`.
   - The table name comes from `clew.tasks.jdbc.table-name` (default `clew_task`). It must match
     `[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)?`; anything else fails at startup. That
     makes interpolating it into SQL safe.
6. **JDBC compare-and-set:**
   - `UPDATE <table> SET record = ?, version = ?, expires_at = ? WHERE task_id = ? AND version = ?`.
     An update count of 0 means the record changed under us, so re-read and retry.
   - A `ConcurrencyFailureException` (serialization failure or deadlock) counts as a lost
     compare-and-set.
   - A `DuplicateKeyException` on create becomes `IllegalStateException("Task already exists: <id>")`,
     the same as in memory.
   - READ COMMITTED is enough. The version always changes, so MySQL's "rows matched vs changed"
     setting can't produce a false 0.
7. **JDBC housekeeping:**
   - `clew.tasks.jdbc.initialize-schema` is Spring's `DatabaseInitializationMode`, default
     `embedded`. The platform comes from `clew.tasks.jdbc.platform`, or else from the
     DataSource's product name through Spring Boot's `DatabaseDriver`. An unsupported platform
     with initialization on fails startup naming the property.
   - `clew.tasks.jdbc.cleanup-interval` (default `1m`) runs
     `DELETE FROM <table> WHERE expires_at < ?` on one daemon thread named `clew-task-jdbc-cleanup`.
     It is idempotent, so every node may run it.
8. **Store selection:**
   - `clew.tasks.store` takes `memory`, `redis` or `jdbc`. With the property unset, a store module
     activates when it is the only durable store module on the classpath. It detects the other by
     class presence: `org.jwcarman.clew.task.redis.RedisTaskStore` and
     `org.jwcarman.clew.task.jdbc.JdbcTaskStore`.
   - The in-memory bean keeps `@ConditionalOnMissingBean`. When it would be created with the
     property unset while a durable store class is present, it throws `IllegalStateException`
     naming the cause:
     - two durable stores: "set clew.tasks.store to redis or jdbc";
     - a missing `RedisConnectionFactory` or `DataSource`.
   - `clew.tasks.store=memory` always means memory.
9. **The running cap is per node, and back-pressure is the lease** (M4 carry-over).
   - `clew.tasks.max-running` (default `256`) bounds the executions running on a node.
   - A handoff or resume on a node at its cap still creates or resumes the task, but with a lease
     that has already expired. It starts no execution there.
   - M4's lazy takeover makes any node's next `tasks/get` or `tasks/update` claim the task when it
     has room. A node with no room leaves the task alone.
   - No error code is invented. The per-principal cap waits for M6 identity.
10. **Status throttle:**
    - `clew.tasks.status-interval` (default `1s`): an execution writes a progress status message
      at most once per interval. A newer message replaces an unwritten older one.
    - The settle writes its own status, so no flush is needed.
    - A failed task's `statusMessage` is its error's `message` (SEP-2663 SHOULD), set by
      `TaskRecord.settle` for `FAILED`.
11. **The heartbeat re-arms itself.** It runs as one-shot `schedule(...)` calls, re-armed in a
    `finally`, so an `Error` in a tick can't stop later ticks. A `RuntimeException` in a tick is
    logged at WARN once per tick and the heartbeat goes on. Nothing catches `Error` (Sonar S1181).
12. **Multi-node tests live in one non-published module, `clew-task-multinode`.**
    - Like `clew-conformance`, it skips deploy, publishing and the SBOM.
    - It runs two Spring Boot nodes on random ports, sharing one store: a parameterized run over
      Redis and PostgreSQL.
    - `clew-task-tck` stays store-level, so it carries no Spring Boot test dependencies.
13. **No coverage aggregation** (James, 2026-12-18). Each module covers itself with its own tests.
    Store modules run the TCK against Testcontainers in their own `*IT` classes; those count, as
    they are the module's own tests.

## Global Constraints

Carried from M4 (see its plan), plus:
- **Clean authorship (design §15).** Never open any file under `~/IdeaProjects/mocapi` or
  `~/IdeaProjects/ripcurl`. Spring Session JDBC's *documented* table approach is public prior art;
  read its docs, not its source.
- **Protocol:** `2026-07-28` only. Nothing deprecated. Cancellation is tasks-only.
- **Every task ends with `./mvnw -Pci clean verify` passing in a detached worktree**, with 0
  output lines matching ` DEBUG `, `^\s+at `, ` WARN ` or ` ERROR `. Docker must be running:
  Testcontainers ITs are part of the build, never skipped or disabled when Docker is absent.
- **Sonar:** zero open issues. In particular:
  - S6213: no `record`, `var` or `yield` as a name;
  - S7467: an unused catch parameter is `_`;
  - S5778: one throwing call per `assertThatThrownBy` lambda;
  - S1192: no literal repeated three times;
  - S1181: never catch `Error` or `Throwable`;
  - S3077: no `volatile` non-primitive fields; use `AtomicReference`;
  - S6878: use record patterns;
  - S1845: no names differing only by case.
- **Never suppress a warning. No star imports. No FQNs.** No constructor or bean method takes
  more than 7 parameters.
- **Tests:**
  - snake_case names, `@DisplayNameGeneration(ReplaceUnderscores.class)` and `@Nested`;
  - JUnit 5 and AssertJ, no mocks;
  - time comes from an injected `Clock`; no test sleeps longer than 2 s; ITs bind and target
    `127.0.0.1`;
  - containers are started once per test class (`static` with `@Container`).
- **Public API:** `TaskStore`, `TaskRecord` (and its parts), `TaskRecordCodec`,
  `TaskStoreContract`, `RedisTaskStore` and `JdbcTaskStore` are semver contract. Every other
  package says "Internal" in its `package-info.java`. Every public type has a one-line Javadoc,
  and `javadoc:javadoc` passes.
- **CHANGELOG `[Unreleased]`:** Added only, present tense, no plan vocabulary.
- **Commits** end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Push only at
  the milestone merge (standing authorization).

## Review Focus

1. **A number that changes kind in the store.** A tool returns `1.5` from a step, and a
   durable store holds the task. The task completes, `tasks/get` shows `1.5`, and there is no
   "lost" WARN. *Task 1: `a_settle_through_a_serializing_store_is_seen_as_settled`.*
2. **A task tool inside `@Transactional` that rolls back.** The task created by the handoff still
   exists and runs to completion. *Task 5:
   `create_inside_a_rolled_back_transaction_still_persists`.*
3. **Sixty-four nodes racing one update.** Every mutation is applied exactly once in total order;
   no lost update. *Task 2 (contract):
   `concurrent_updates_apply_every_mutation_exactly_once`,* with 16 threads × 50 increments of a
   counter in `statusMessage`.
4. **A node at its cap.** The handoff still returns `CreateTaskResult`. A second node's `tasks/get`
   runs the task to completion, and the full node never starts it. *Task 7:
   `a_full_node_leaves_the_task_to_another`.*
5. **A hostile table name.** `clew.tasks.jdbc.table-name=clew_task; DROP TABLE x` fails startup
   before any SQL runs. *Task 5:
   `an_unsafe_table_name_fails_startup`.*

## Carry-over map

| Carry-over (m4-carryovers.md) | Where |
|---|---|
| `clew.tasks.max-active` cap | Decision 9; Task 6 (per node). Per-principal goes to M6 |
| Orphan when `runner.start` throws after `create` | Task 6 |
| `Error` in the heartbeat ends the schedule | Decision 11; Task 6 |
| Throttle status-message writes | Decision 10; Task 6 |
| Diagnostic `statusMessage` on failed tasks | Decision 10; Task 6 |
| Multi-node tests | Decision 12; Task 7 |
| M6 identity items | **Not in M5** |
| Deferred cosmetic minors | **Not in M5**: still listed in m4-carryovers.md |

---

## File structure

```
clew-engine/src/main/java/org/jwcarman/clew/engine/task/
  TaskRecordCodec.java            NEW  public, versioned JSON text <-> TaskRecord
  TaskRunner.java                 MOD  settled() compares ids/state/time; cap; orphan; throttle
  TaskRecord.java                 MOD  settle(FAILED) sets statusMessage
  TaskSettings.java               MOD  maxRunning, statusInterval
clew-task-tck/                    NEW  published; TaskStoreContract (JUnit 5 + AssertJ, compile)
clew-task-redis/                  NEW  RedisTaskStore
clew-task-jdbc/                   NEW  JdbcTaskStore, schema-*.sql, sweep of expired rows
clew-task-multinode/              NEW  not published; two-node ITs over Redis and PostgreSQL
clew-spring-boot-autoconfigure/   MOD  clew.tasks.store, max-running, status-interval;
                                       store auto-configurations and clew.tasks.redis/jdbc
                                       properties (store modules are optional deps);
                                       ConditionalOnClewTaskStore; memory guard; heartbeat
clew-bom/pom.xml, pom.xml         MOD  new published modules
```

---

### Task 0: Design and roadmap amendments

**Files:** `docs/superpowers/specs/2026-12-17-clew-design.md`, `docs/superpowers/plans/2026-12-17-clew-roadmap.md`

- [ ] **Step 1: Module table.** Replace the `clew-redis` row with two rows, `clew-task-redis`
  (Redis `TaskStore`) and `clew-task-jdbc` (JDBC `TaskStore`: PostgreSQL, MySQL/MariaDB, H2).
  Add `clew-task-tck` (published store contract tests). Fix every other `clew-redis` mention: §2
  "Redis only in", §13 native, §14.
- [ ] **Step 2: §9.2 Implementations.** In-memory; Redis (Decision 4: Lua compare-and-set on a
  version field); JDBC (Decisions 5–7: a portable conditional `UPDATE` on a version column, its
  own `REQUIRES_NEW` transaction, an expiry sweep). All three store the `TaskRecordCodec` text.
  Add the store selection rule (Decision 8).
- [ ] **Step 3: §9.3.** Add the per-node running cap and its lease back-pressure (Decision 9),
  and the status throttle (Decision 10).
- [ ] **Step 4: §14 Multi-node.** "Two engines sharing one store, run over Redis and PostgreSQL",
  plus foreign-principal isolation across nodes.
- [ ] **Step 5: §17.** Remove "Redis atomicity mechanism" (decided: Lua).
- [ ] **Step 6: Roadmap row 5.** Title "Durable task stores and multi-node"; contents
  `clew-task-redis`, `clew-task-jdbc`, `clew-task-tck`, multi-node tests, M4 carry-overs; plan
  link to this file.
- [ ] **Step 7: Commit** `docs: milestone 5 design amendments`.

### Task 1: `TaskRecordCodec`, and a runner that survives serialization

**Files:** Create `engine/task/TaskRecordCodec.java`, `test/.../task/TaskRecordCodecTest.java`,
`test/.../task/SerializingTaskStore.java`. Modify `TaskRunner.java`.

**Interfaces:**
- Produces:

  ```java
  public final class TaskRecordCodec {
    public static String encode(TaskRecord task);
    public static TaskRecord decode(String text);  // IllegalArgumentException on bad text or unknown "v"
  }
  ```

  Test-only: `SerializingTaskStore implements TaskStore` wraps an `InMemoryTaskStore` and passes
  every record in and out through `decode(encode(...))`.

- [ ] **Step 1: Failing codec tests** in `TaskRecordCodecTest`:
  - `a_full_record_round_trips_byte_for_byte`: every field set, including lease, input, journal,
    outcome and nanosecond instants. Assert `encode(decode(encode(r))).equals(encode(r))`.
  - `numbers_keep_their_exact_value`: `1.10` stays `"1.10"`; `1180591620717411303424` stays
    exact.
  - `a_minimal_record_round_trips`: null lease, input, outcome and statusMessage.
  - `the_text_carries_version_1`: `readTree(text).get("v").asInt() == 1`.
  - `an_unknown_version_is_rejected`: `"v": 2`, giving IAE with the message containing
    `"version 2"`.
  - `malformed_text_is_rejected`: IAE.
- [ ] **Step 2: Run, confirm red; implement; run, confirm green.**
- [ ] **Step 3: Failing runner test** (Review Focus 1), in `TaskRunnerTest`:
  `a_settle_through_a_serializing_store_is_seen_as_settled`. The runner runs over
  `SerializingTaskStore`, and a work returns `{"x":1.5}`. The task is COMPLETED with outcome
  `{"x":1.5}`, and `LogCapture` holds no WARN. Add the same over-store variants for a FAILED
  settle and a lost lease (the three `settled` call sites).
- [ ] **Step 4: Fix `settled(...)`:** compare `executionId`, `phase().state()` and
  `phase().lastUpdatedAt()`; drop the tree comparison. Green.
- [ ] **Step 5: Commit** `feat(engine): TaskRecordCodec; settle checks survive serialization`.

### Task 2: `clew-task-tck`, the store contract

**Files:** Create `clew-task-tck/pom.xml`,
`clew-task-tck/src/main/java/org/jwcarman/clew/task/tck/TaskStoreContract.java`,
`package-info.java`. Add the module to the root pom and the BOM. In clew-engine, add
`test/.../InMemoryTaskStoreContractTest.java` (clew-engine gains a test dependency on
clew-task-tck).

**Interfaces:**
- Produces:

  ```java
  public abstract class TaskStoreContract {
    protected abstract TaskStore store();        // fresh, empty, per test
    protected Clock clock();                    // default Clock.systemUTC(); records built from it
  }
  ```

  The suite is `@Nested` groups of concrete `@Test` methods. JUnit 5 and AssertJ are compile
  dependencies of this module.

- [ ] **Step 1: Write the contract tests** (they run red until a store extends them):
  - `create`:
    - `a_created_task_is_readable_at_once`;
    - `creating_an_existing_id_fails` (ISE, message `"Task already exists: <id>"`);
    - `create_returns_the_record_given`.
  - `get`:
    - `an_unknown_id_is_empty`;
    - `a_read_returns_the_stored_record` (compared through `TaskRecordCodec.encode`).
  - `update`:
    - `an_unknown_id_is_empty_and_the_mutation_never_runs`;
    - `the_mutation_sees_the_current_record`;
    - `the_result_is_what_a_later_get_returns`;
    - `a_mutation_returning_its_input_unchanged_succeeds`;
    - `a_null_mutation_result_fails` (NPE);
    - `terminal_records_stay_terminal` (a mutation calling `settle` on a COMPLETED record, read
      back COMPLETED with the original outcome).
  - `concurrency`:
    - `concurrent_updates_apply_every_mutation_exactly_once` (Review Focus 3): 16 threads × 50
      updates, each appending one character to `statusMessage`; the final length is 800, and the
      mutation call count is ≥ 800;
    - `concurrent_creates_of_one_id_succeed_once`: 8 threads, exactly one success and 7 ISEs.
  - `trees`: `stored_trees_are_never_mutated_by_the_store`. A deep copy taken before create is
    equal to the instance passed in, after create and three updates.
- [ ] **Step 2:** `InMemoryTaskStoreContractTest extends TaskStoreContract`. Run it: green, or
  fix `InMemoryTaskStore` until it is green. Any fix is a behaviour change; list it in the report.
- [ ] **Step 3: Commit** `feat: clew-task-tck, the TaskStore contract suite`.

### Task 3: Store selection

**Files:** clew-spring-boot-autoconfigure: `ClewProperties.Tasks` (`store`, `maxRunning`,
`statusInterval`), `ConditionalOnClewTaskStore.java` and `OnClewTaskStoreCondition.java`
(public: the store modules use them), `ClewEngineAutoConfiguration.java` (memory guard),
`TaskSettings` wiring, configuration metadata, and tests.

**Interfaces:**
- Produces:
  - `@ConditionalOnClewTaskStore("redis")` matches when `clew.tasks.store=redis`, or when the
    property is unset and the `JdbcTaskStore` class is absent. It is symmetric for `"jdbc"`.
  - The memory bean's guard messages (exact):
    - `"Both clew-task-redis and clew-task-jdbc are on the classpath; set clew.tasks.store to redis or jdbc"`;
    - `"clew-task-redis is on the classpath but no RedisConnectionFactory bean exists; configure Redis or set clew.tasks.store=memory"`;
    - the JDBC twin, with `DataSource`.
  - `ClewProperties.Tasks` gains `String store` (no default), `@DefaultValue("256") int maxRunning`
    and `@DefaultValue("1s") Duration statusInterval`. `TaskSettings` gains `maxRunning` and
    `statusInterval`. Validation: `maxRunning ≥ 1`, and `statusInterval` is positive.
- [ ] **Step 1: Failing tests with `ApplicationContextRunner`**, using
  `FilteredClassLoader` to hide store classes. Use stand-in marker classes where the modules
  don't exist yet. Cases:
  - unset with no durable class gives memory;
  - `memory` explicit with a durable class present gives memory;
  - unset with both present fails with the exact message;
  - an unknown value `clew.tasks.store=mongo` fails, naming the valid values.
- [ ] **Step 2: Implement; green.** Then the property tests for the two new settings and their
  validation.
- [ ] **Step 3: Commit** `feat(autoconfigure): clew.tasks.store selection`.

### Task 4: `clew-task-redis`

**Files:** Create the module:
- `RedisTaskStore.java` (public);
- `RedisTaskStoreProperties.java` (`clew.tasks.redis.key-prefix`);
- `RedisTaskStoreAutoConfiguration.java`, registered in `AutoConfiguration.imports`;
- `package-info.java`s.

Tests: `RedisTaskStoreContractIT`, `RedisTaskStoreTest` and `RedisTaskStoreAutoConfigurationTest`.
Add the module to the root pom and the BOM.

**Interfaces:**
- Consumes: `TaskRecordCodec` (Task 1), `TaskStoreContract` (Task 2) and
  `@ConditionalOnClewTaskStore` (Task 3).
- Produces: `public RedisTaskStore(StringRedisTemplate redis, String keyPrefix)`. The
  auto-configuration runs `after` Boot's Redis auto-configuration and `before`
  `ClewEngineAutoConfiguration`. It is `@ConditionalOnBean(RedisConnectionFactory.class)` and
  `@ConditionalOnClewTaskStore("redis")`; the bean is `@ConditionalOnMissingBean(TaskStore.class)`.

- [ ] **Step 1: `RedisTaskStoreContractIT extends TaskStoreContract`** against
  `GenericContainer("redis:8-alpine")` on port 6379. `store()` flushes the database and returns a
  fresh store. Run it: red, because the class doesn't exist.
- [ ] **Step 2: Implement** the scripts of Decision 4. `update` loops: `HMGET v r`; empty means
  `Optional.empty()`; decode, mutate, encode; run the CAS script. A 1 returns the mutated record;
  a 0 retries. After 64 lost rounds it throws `IllegalStateException("Task <id> is updated too
  often to apply a change")`. Green.
- [ ] **Step 3: Store-specific tests:**
  - `the_key_expires_at_created_plus_ttl` (`PEXPIRETIME` within 1 s);
  - `the_key_prefix_is_configurable`;
  - `a_record_with_an_unknown_codec_version_fails_reads_loudly` (IAE, not empty).
- [ ] **Step 4: Auto-configuration tests:**
  - the Redis store wins over memory;
  - with no `RedisConnectionFactory`, the guard message from Task 3 appears;
  - `clew.tasks.store=memory` keeps memory.
- [ ] **Step 5: Commit** `feat: clew-task-redis`.

### Task 5: `clew-task-jdbc`

**Files:** Create the module:
- `JdbcTaskStore.java` (public);
- `JdbcTaskStoreProperties.java` (`table-name`, `initialize-schema`, `platform`,
  `cleanup-interval`);
- `JdbcTaskStoreAutoConfiguration.java`;
- `JdbcTaskStoreCleanup.java` (internal);
- `schema-{postgresql,mysql,h2}.sql`.

Tests: `JdbcTaskStoreH2ContractTest` (unit, H2 in-process); `PostgresTaskStoreContractIT` and
`MysqlTaskStoreContractIT` (Testcontainers `postgres:17-alpine` and `mysql:8.4`); the store and
auto-configuration tests.

**Interfaces:**
- Consumes: as in Task 4.
- Produces: `public JdbcTaskStore(DataSource dataSource, String tableName)`. It validates the
  name per Decision 5, and builds its own `DataSourceTransactionManager` and a `REQUIRES_NEW`
  `TransactionTemplate`. `public int deleteExpired(Instant now)` is used by the cleanup and by
  tests. The auto-configuration runs `after` Boot's DataSource auto-configuration and is
  `@ConditionalOnBean(DataSource.class)` plus `@ConditionalOnClewTaskStore("jdbc")`. It runs the
  schema script per Decision 7, through `ResourceDatabasePopulator`, before the store bean
  exists.

- [ ] **Step 1: The three contract classes**, red first.
- [ ] **Step 2: Implement** Decisions 5–7. `update` runs a loop. Each attempt is one
  `REQUIRES_NEW` transaction: select `version, record`, then mutate and encode, then the
  conditional `UPDATE`. The count says whether to return or retry, with the same 64-round limit
  and message as Redis. `ConcurrencyFailureException` takes a retry. Green on all three databases.
- [ ] **Step 3: Store-specific tests:**
  - `create_inside_a_rolled_back_transaction_still_persists` (Review Focus 2): an outer
    `TransactionTemplate` on the application's own `DataSourceTransactionManager` creates, then
    calls `setRollbackOnly`. `get` still finds the task.
  - `delete_expired_removes_only_expired_rows`.
  - `an_unsafe_table_name_fails_startup` (Review Focus 5): IAE before any SQL runs, with a
    `DataSource` that fails the test on any connection.
  - `a_custom_table_name_is_used`.
  - `an_unsupported_platform_with_initialization_fails` (`platform=oracle`, `always`), with a
    message naming `clew.tasks.jdbc.platform`.
- [ ] **Step 4: Auto-configuration tests**, as in Task 4 Step 4. Add:
  - `initialize-schema=never` leaves no table;
  - the cleanup thread exists and stops on context close (name `clew-task-jdbc-cleanup`).
- [ ] **Step 5: Commit** `feat: clew-task-jdbc`.

### Task 6: Engine carry-overs

**Files:** `TaskRunner.java`, `TaskRecord.java`, `ToolHandlers.java` (handoff),
`TaskHandlers.java` (resume and takeover), `ClewEngineAutoConfiguration.java`
(`TaskHeartbeat`), and tests.

- [ ] **Step 1: Running cap** (Decision 9). Failing tests in `TaskRunnerTest`:
  - `a_handoff_at_the_cap_creates_the_task_with_an_expired_lease_and_runs_nothing`;
  - `a_takeover_at_the_cap_leaves_the_task_alone`;
  - `a_resume_at_the_cap_stores_the_answer_and_runs_nothing`. The answer is kept, the state is
    WORKING with an expired lease, and a later takeover replays with the answer.

  Implement with an `AtomicInteger` count of running executions, incremented on start and
  decremented when the run ends. Green.
- [ ] **Step 2: Orphan.** `a_start_failure_after_create_settles_the_task_failed`: the runner is
  closed before `start`. The task is FAILED with -32603, and a WARN is captured.
- [ ] **Step 3: Heartbeat** (Decision 11):
  - `a_runtime_exception_in_a_tick_does_not_stop_the_heartbeat`;
  - `an_error_in_a_tick_does_not_stop_the_heartbeat`.

  Each uses a work whose lease renewal throws on the first tick only; the lease is still renewed
  on the next tick.
- [ ] **Step 4: Status throttle** (Decision 10), with a `MutableClock`:
  - `progress_writes_at_most_once_per_interval`: 10 reports within one interval give 1 store
    write;
  - `a_report_after_the_interval_is_written`.
- [ ] **Step 5: Failed status message.** `a_failed_task_carries_its_error_message_as_status`:
  latched -32602 gives `statusMessage` "Invalid input response 'name'". `tasks/get` shows it.
- [ ] **Step 6: Commit** `feat(engine): running cap, orphan settle, resilient heartbeat, status throttle`.

### Task 7: Multi-node tests

**Files:** Create `clew-task-multinode/`:
- a pom that is not published, depending on both store modules, the starter, and Testcontainers
  for Redis and PostgreSQL;
- `MultiNodeApp.java`, with task tools whose steps block on test-controlled latches and count
  their runs;
- `MultiNodeIT.java`.

Each node sets `clew.tasks.store` explicitly. Settings: `lease-duration=1s`,
`heartbeat-interval=200ms`, `max-running=1` only on the cap scenario's node A. Principal: set
from a test header by a servlet filter in `MultiNodeApp`, as `TasksIT` does.

- [ ] **Step 1: The scenarios**, `@ParameterizedTest` over `redis` and `jdbc`; each starts nodes
  A and B in-process on random ports:
  1. `takeover_resumes_at_the_first_unfinished_step`: steps 1 and 2 finish on A, and A is closed
     during step 3. B's `tasks/get` after the lease expires takes over. Steps 1 and 2 have a run
     count of 1, step 3 has 2, and the task is COMPLETED.
  2. `cancel_on_one_node_stops_the_execution_on_the_other`: `tasks/cancel` goes to B while A
     runs. A's step sees the interrupt within 2 heartbeats; the status is `cancelled`.
  3. `concurrent_resumes_on_two_nodes_run_once`: a task waits for input, and the same answer is
     sent to A and B at once. The following step runs once.
  4. `another_principals_task_is_not_found_on_either_node`: identical -32602 bodies.
  5. `a_full_node_leaves_the_task_to_another` (Review Focus 4): A has `max-running=1`, with one
     task blocked. A second handoff on A returns `CreateTaskResult`. B's `tasks/get` runs it to
     COMPLETED, and A's run count for it is 0.
- [ ] **Step 2: Run, fix what fails** (engine fixes go back into their owning files with a unit
  test), green.
- [ ] **Step 3: Commit** `test: multi-node scenarios over Redis and PostgreSQL`.

### Task 8: Documentation

**Files:** `README.md`, `llms.txt`, `CHANGELOG.md`.

- [ ] **Step 1: README "Durable tasks" section:**
  - dependency snippets for both modules;
  - the `clew.tasks.store` rule;
  - the JDBC properties and the schema scripts' location (for teams that manage DDL);
  - the running cap and its back-pressure;
  - the operator note that all nodes share one store and a node ID.
- [ ] **Step 2: `llms.txt`.** The same facts, terse.
- [ ] **Step 3: CHANGELOG `[Unreleased]` Added:**
  - the two store modules;
  - the TCK;
  - `clew.tasks.store`, `max-running` and `status-interval`;
  - failed tasks carry their error message as status.
- [ ] **Step 4: Commit** `docs: durable task stores`.

### Task 9: Milestone gate

- [ ] `./mvnw -Pci clean verify` in a detached worktree: exit 0 and 0 noise lines. Docker must be
  up.
- [ ] `javadoc:javadoc` over every published module: exit 0.
- [ ] `CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`: exit 0, baselines OK.
- [ ] Per-module JaCoCo from each module's own report: no published module under 95% of lines.
  Report the table.
- [ ] Whole-branch Opus review, then one fix wave and a scoped re-review.
- [ ] Merge to main and push (standing authorization).
- [ ] After CI: SonarCloud `jwcarman_clew` shows 0 open issues. Fix anything new before
  declaring M5 done.
- [ ] Write `2026-12-18-clew-m5-carryovers.md` if anything is deferred.

## Out of scope for M5

- Per-principal caps and issuer+subject task ownership (M6).
- Native images for the store modules (M7; Lua scripts are inline to keep that small).
- Other databases (Oracle, SQL Server) and other stores. The TCK is how they arrive later.
- Push notifications for tasks; cross-node cancel signalling beyond the heartbeat.
- Prompt templates and `${...}` annotation placeholders (proposed as their own milestone,
  awaiting James).
