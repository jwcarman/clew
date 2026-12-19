# Tasks review (Fable, main @ 63b17e6)

**How verified.** Every finding was traced by reading the code; I ran no tests and changed nothing. SEP-2663 was fetched from the modelcontextprotocol repo through a summarising fetch tool, so spec quotes are second-hand. Nothing under mocapi or ripcurl was opened. Paths are relative to `/Users/jcarman/IdeaProjects/clew`; `engine/` means `clew-engine/src/main/java/org/jwcarman/clew/engine/`.

## Critical

**C1. One transient store error during a journal or status write permanently ends the task.**
- **Where:** `engine/task/TaskRunner.java:701-721` and `:742-747`, `engine/replay/Round.java:831-841`, `engine/handler/internal/HandlerContext.java:131`, `engine/tool/ToolHandlers.java:502-508`.
- **Journal write:**
  1. Step 3's work succeeds and its side effect is done.
  2. `store.recordJournal` throws (pooled connection reset, Redis command timeout). This is a throw, not a refused guard.
  3. `Round.recordJournal` latches the exception as `stop` and the handler unwinds.
  4. `outcome()` finds no round failure, so it takes the `unexpected(...)` branch and settles `FAILED -32603`.
  5. The store has recovered milliseconds later, so that settle lands. The task is terminal.
- **Status write:** `ctx.progress()` → `TaskSink` → `store.reportStatus` throws into the handler. The round is not stopped, so `execute` maps it to a completed `isError` "Tool execution failed". A cosmetic write kills the tool.
- **Why it matters:** "first call fails, next succeeds" is the usual shape of a connection blip. A longer outage is handled better, because the settle also throws and the lease lapses into a takeover.
- **Settle:** `TaskRunner.java:675-688` makes one attempt. For an `onTakeover = FAIL` tool, a finished result is then replaced by "Task execution was lost".
- **Tests:** none cover a throwing `recordJournal` or `reportStatus`; `HookedStore` only refuses.
- **Fix direction:**
  - Treat a store exception on a fenced write as "outcome unknown": retry within the lease, then abandon the execution without settling, so takeover replays.
  - Swallow and log status-write failures.
  - Retry the settle with backoff while the lease is live.

## Important

**I1. `tasks/update` is acknowledged but the answer is dropped while a stale local execution is still mapped.**
- **Where:** `TaskRunner.java:234-236`, `engine/task/wire/TaskHandlers.java:103-106`.
- **Sequence:**
  1. Node A's execution stalls past its lease, or its handler ignores interrupts.
  2. B takes over, reaches an elicit, and settles `input_required`.
  3. The client's `tasks/update` lands on A. `executions.containsKey` is true, so `resume` returns empty.
  4. `takeOverIfAbandoned` does nothing, because the task is not working. The handler returns the ack.
- **Consequence:** SEP-2663 says clients should track answered keys, so a conforming client never re-sends. The task sits in `input_required` until its ttl.
- **Window:** as long as A's zombie thread lives, which is unbounded for non-interruptible work.
- **Test:** `a_same_node_resume_is_refused_while_a_stale_execution_lives` pins the runner behaviour, but nothing covers the wire-level ack.
- **Fix direction:** key the local map by execution or lease rather than task ID, or let `store.resume` proceed once the local execution is `stopped()`.

**I2. A node that lacks the tool fails the task instead of leaving it.**
- **Where:** `TaskRunner.java:323-331` and `:343-358`.
- **Cause:** `launch` claims or resumes first, then calls `workFor`. A null result goes to `goneTool`, which settles FAILED "Task execution was lost".
- **Scenario:** during a rolling deploy, v2 adds tool X. A task parked at the cap (no lease, nothing lost) or waiting for input is polled or updated through a v1 node and dies permanently.
- **Fix direction:** look the tool up from the read record before the store call and leave the task alone if it is absent. Fail only after a bounded age, if at all.

**I3. Lease expiry is judged by each node's wall clock, with no stated bound.**
- **Where:** `TaskRunner.java:264-283`; all three stores compare against the caller's `now`.
- **Scenario:** B's clock is 30 s or more ahead of A's (the default lease), so every healthy lease of A looks expired to B. Between 20 s and 30 s (lease minus heartbeat) it happens intermittently.
  - A `tasks/get` through B then fails `FAIL`-policy tasks that are running fine.
  - `RESUME` tasks get double-run steps and ping-pong between nodes.
- **Related:**
  - JDBC `deleteExpired` (`clew-task-jdbc/.../JdbcTaskStore.java:269-271`) uses the node clock.
  - Redis `PEXPIREAT` (`clew-task-redis/.../RedisTaskStore.java:103`) uses Redis's clock, so a fast Redis clock drops live tasks.
- **Docs:** neither `README.md` nor `llms.txt` mentions clock sync (I grepped for clock, ntp and skew).
- **Fix direction:** at minimum, document the bound (skew well below lease minus heartbeat). Better, let stores judge lease expiry by store time (Redis `TIME`, the database clock). The SPI's `Instant now` parameter currently rules that out; see A2.

**I4. Nothing bounds how many times a task is replayed.**
- **Where:** `engine/task/TaskRecord.java` has no attempt count; `claim` is unconditional for `RESUME`.
- **Scenario:** a step that kills the JVM (OOM) or always overruns the lease is taken over by whichever node the client polls next, for the whole ttl (1 h default). Behind a load balancer that walks the cluster.
- **Fix direction:** add an attempt or epoch counter incremented by `claim`, plus `clew.tasks.max-attempts` that fails the task. The same counter is a cleaner fencing token than lease content (see A3).

**I5. The deferred `max-active` cap should not ship deferred.**
- The M4 carry-over assigned it to M5; the README now just documents "nothing caps".
- With the default in-memory store on an unauthenticated server, each `tools/call` to a task tool pins a record until its ttl: up to a 4 MiB body of arguments for 1 h.
- A task parked at `max-running` is still created.
- A replayed `requestState` token creates a new task on every resend, with the same StepKeys.
- **Fix direction:** a per-principal and a global active cap, checked before `store.create`.

**I6. Takeovers and policy failures are invisible in logs.**
- `TaskRunner.java:271-273` fails a `FAIL`-policy task with no log line.
- A `RESUME` claim logs nothing.
- Lease loss is logged at DEBUG only (`:569-572`).
- These are the events an operator most needs.
- **Fix direction:** INFO on takeover (task, tool, previous owner, lease age); WARN when a task is failed by policy.

**I7. `TaskStoreContract` misses guards a third-party store could get wrong.** Missing tests:
- **Exact comparison of principal, lease owner and pending key:** case, trailing space, accents. This exists only as store-specific tests in `MysqlTaskStoreContractIT` and `MariadbTaskStoreContractIT`. A store on a case-insensitive collation passes the TCK and lets `ALICE` cancel `alice`'s task.
- **More races:** only four exist. Missing are cancel vs settle (one terminal state, never overwritten), cancel vs resume, claim vs `failAbandoned`, and claim vs the old holder's `renewLease` (exactly one applies).
- **`get` after ttl:** unspecified, and the stores differ. JDBC hides expired rows using its own clock (`JdbcTaskStore.java:118-121`); memory and Redis return them. Pin one behaviour.
- **Payload extremes:** a journal at the 1 MiB cap, and non-BMP or control characters in the status message. PostgreSQL text rejects NUL, which would surface as a C1-style throw (unverified against a live database).
- **GC safety:** create an expired and a live task, trigger the store's sweep, and assert the live one survives.

## Minor

- **Invalid elicit answer:** it permanently fails the task with -32602 after `tasks/update` already acked (`Round.java:726-732`). A plain call lets the client retry. Consider validating in `tasks/update` against the stored pending request.
- **Lease inflation:** `newLease` (`TaskRunner.java:441-447`) keeps one node-wide monotonic end. Above about 1000 mints per second (short tasks), lease ends run ahead of `now + leaseDuration` by 1 ms per mint, without bound. Uniqueness is only needed per task.
- **Slow cancel on the holder:** `tasks/cancel` landing on the node that runs the task still waits up to a heartbeat (`TaskHandlers.java:109-114`). A local `stop` would be free.
- **Slow takeover after graceful shutdown:** `close()` (`TaskRunner.java:291-295`) leaves leases to expire, so takeover waits up to a full lease. There is no release operation in the SPI.
- **Task ID not validated:** `TaskHandlers.java:134-140` accepts any non-empty string, which becomes a Redis key suffix and a SQL bind. This is not injectable; validate `[A-Za-z0-9_-]{22}` as hardening.
- **Task IDs in logs:** they are logged at WARN and DEBUG, yet on an unauthenticated server the ID is the bearer capability.
- **Status regression:** after a takeover the handler replays its `progress` calls, so the status message goes backwards.
- **Serial heartbeat:** one thread renews every lease in turn, so one hung store call delays all of them. The README's timeout advice covers this; with 256 executions and timeouts, a tick can still outlast a lease.
- **Flaky assertion:** `clew-task-multinode/.../MultiNodeIT.java:399` asserts wall-clock `took <= LEASE` (1 s) across HTTP and Testcontainers.
- **Multi-node coverage:** "node death" is a graceful `a.close()`. No multi-node test covers a zombie writer, or `FAIL` policy across nodes.
- **Checksum test:** `ClewTaskChangelogTest` pins against `ChecksumVersion.latest()`, so a Liquibase checksum-version bump fails it with no schema change. Pin the version.
- **Doc drift:**
  - Design §8.4 says a task's execution ID is the task ID. The code keeps them separate, which is better: the StepKey sent downstream does not leak the capability.
  - Design §9.2 and the `JdbcTaskStore` Javadoc (`:52`) omit MariaDB and migratory.
- **Table-name mismatch:** if `clew.tasks.jdbc.table-name` and the Liquibase parameter `clew_task_table` differ, the failure surfaces at the first task, not at startup. A cheap startup probe would catch it.

## Spec and wire conformance

No violation found against the fetched SEP-2663 text:
- method set, and -32601 for `tasks/result` and `tasks/list`;
- per-request capability check with -32021 and `requiredCapabilities`;
- flat `CreateTaskResult` with `resultType: "task"`;
- `GetTaskResult` with `resultType: "complete"` and inline `inputRequests`, `result` or `error`;
- empty acks;
- -32602 for unknown tasks;
- unknown keys ignored;
- `statusMessage` on failed tasks;
- the `Mcp-Name` table (`clew-http/.../HeaderValidator.java:63-76`);
- no `CreateTaskResult` to a non-declaring client.

The only known gap is partial fulfilment, already listed in `clew-conformance/expected-failures-tasks.yaml`. `notifications/tasks` is optional (MAY) and not implemented.

## API and SPI shape before 1.0

- **A1. `String principal`:** it sits in `TaskStore.resume`/`cancel`, `TaskRequest` and the `principal` column, yet M7 replaces it with issuer plus subject and a claims snapshot. Rename it now to an opaque `owner` key. Add an extensible JSON `attributes` part to `TaskRequest` and the schema, so M7 neither changes the record's canonical constructor (third-party stores build it) nor needs a migration.
- **A2. `Instant now` on every guarded operation:** this freezes node-clock semantics (I3). Decide before 1.0 whether stores may use their own time.
- **A3. Fencing by lease content:** fencing on owner plus deadline in milliseconds forces the `lastLeaseEnd` trick and leans on node-ID uniqueness. A numeric epoch on the record fences more simply and gives I4 its counter.
- **A4. Whole-journal `recordJournal`:** a task rewrites up to 1 MiB per step, which is O(n²) bytes. An append-shaped operation cannot be added later without breaking stores.
- **A5. No evolution path for `TaskStore`:** release-lease, a sweeper's `findAbandoned` (§20) and delete will each break implementers. Decide on default methods or a capability interface now.
- **A6. Persisted enum names:** `TaskState.name()` and `TakeoverPolicy.name()` are stored, which should be documented as frozen. `@ClewTask` itself is fine, since annotation attributes add compatibly.

## What's solid

- **Fencing design:** every execution write is guarded by `WORKING` plus the exact lease. I found no interleaving where a zombie overwrites a taken-over, cancelled or settled task. A zombie runs at most its in-flight step.
- **Store guards:** I compared memory, Lua and SQL operation by operation and found them equivalent, including null vs empty principal, keeping only the pending key, `failAbandoned` sparing no-lease tasks, and status kept on completed.
- **Injection:** none. SQL uses binds throughout and the table name is regex-checked twice. Lua takes data only through `ARGV` and `KEYS`.
- **Ownership:** unknown, expired and foreign tasks give one identical -32602, checked before anything else and re-checked atomically inside `resume` and `cancel`.
- **Task IDs:** 128-bit `SecureRandom`. No tokens are persisted.
- **Heartbeat resilience:** self-re-arming ticks, handling of ambiguous renewals, and a bounded pending-lease list, all deterministically tested with a manual clock and heartbeat.
- **Running-cap bookkeeping:** every reserve and release path balances.
- **TCK breadth:** the per-operation guards are well covered, and most tests assert the whole stored record.

## Top 5 before 1.0

1. **C1:** a store exception on a journal, status or settle write must not terminally fail the task. Retry, then abandon to takeover, and add the missing tests.
2. **I1:** stop acknowledging `tasks/update` while dropping the answer.
3. **I3 with A2, A3, I4:** settle the clock model and add an epoch or attempt counter while the SPI and schema can still change.
4. **I2:** look the tool up before claiming or resuming; never fail a task because this node lacks the tool.
5. **I5 with A1:** ship the active-task cap, and rename `principal` to an opaque owner with an attributes part, before the SPI and schema freeze.

## Disposition (branch tasks-hardening, 2026-12-18)

Each finding is fixed, decided, or deferred. Plan: `2026-12-18-clew-tasks-hardening.md`
(Decisions 1–8, Tasks 1–7).

| Finding | Disposition | Where |
|---|---|---|
| C1 store errors end the task | Fixed | Task 1 (`1aa202b`, `b9ffd56`): a throwing fenced write retries within the lease, then abandons to takeover; status-write failures are logged; the settle retries |
| I1 `tasks/update` dropped beside a stale execution | Fixed | Task 2 (`c63c879`, `cdc36a3`): resume proceeds once the mapped execution is stopped |
| I2 node without the tool fails the task | Fixed | Task 2: the tool is looked up before any claim or resume; the task is left alone |
| I3 node clocks, no stated bound | Decided (Decision 1) and fixed | Task 3 (`b41c560`, `0a45ca6`, `7e19dd0`): bound documented, startup enforces heartbeat ≤ lease/2, pluggable `Clock` |
| I4 unbounded replays | Fixed (Decision 2) | Task 4 (`6b1b5cd`, `e569439`, `5f5ffb8`): `attempts` and `clew.tasks.max-attempts` |
| I5 no active cap | Fixed (Decision 6) | Task 5 (`193dfbb`, `83272f5`): `countActive`, `max-active`, `max-active-per-owner`, -32000 |
| I6 takeovers invisible in logs | Fixed | Task 2: INFO on takeover, WARN on a policy failure |
| I7 TCK gaps | Fixed (Decision 7) | Task 6: exact comparison, four races ×200, expiry absent on every store, sweep keeps live tasks, 1 MiB journal, status characters, NUL refused loudly (engine strips it) |
| Minor: invalid elicit answer | Deferred | Plan, Deferred |
| Minor: lease inflation | Fixed | Task 2: per-task lease ends |
| Minor: slow cancel on the holder | Fixed | Task 2: local stop at once |
| Minor: slow takeover after shutdown | Fixed | Task 4: `releaseLease` on close |
| Minor: task ID not validated | Fixed | Task 2: `[A-Za-z0-9_-]{22}` checked before any store call |
| Minor: task IDs in logs | Fixed | Task 2: short IDs only |
| Minor: status regression after takeover | Fixed | Task 2: replayed progress is not written |
| Minor: serial heartbeat | Deferred | README keeps the store-timeout advice; parallel renewal is a later optimisation |
| Minor: flaky `MultiNodeIT` wall-clock assertion | Deferred | M9 profiling pass, with the multi-node tests |
| Minor: multi-node coverage (zombie, `FAIL`) | Deferred | Plan, Deferred (M9) |
| Minor: checksum test uses `latest()` | Fixed | Task 6: `ClewTaskChangelogTest` pins `ChecksumVersion.V9` |
| Minor: doc drift (§8.4, §9.2, `JdbcTaskStore` Javadoc) | Fixed | Task 7 |
| Minor: table-name mismatch surfaces late | Deferred | Plan, Deferred |
| A1 `String principal` | Decided (Decision 3) and fixed | Task 4: opaque `owner`, `attributes` |
| A2 `Instant now` on every operation | Decided (Decision 1) | Node time stays; design §9.3 "Time and attempts" |
| A3 fencing by lease content | Decided (Decision 2) | Lease fencing stays; `attempts` counts replays |
| A4 whole-journal writes | Decided (Decision 5), deferred | An append operation may arrive later as a default method |
| A5 no SPI evolution path | Decided (Decision 4) and fixed | Task 4: rule in `TaskStore` Javadoc and README; `releaseLease` added now |
| A6 persisted enum names | Fixed (Decision 8) | Task 4: Javadoc says frozen; `PersistedNamesTest` pins them |
