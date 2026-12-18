# Tasks Hardening Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix what the Fable review of tasks found, and settle the `TaskStore` SPI and schema
shape while it can still change cheaply.

**Architecture:** The work happens in four places:
- **Engine** (`TaskRunner`, `Round`, `TaskHandlers`): write resilience, the runner fixes and the
  lifecycle logs.
- **SPI** (`TaskStore`, `TaskRecord`, `TaskRequest`): rename `principal` to an opaque owner, add
  an extensible `attributes` part and an attempt counter, add evolution rules and a lease-release
  operation.
- **Stores** (in-memory, Redis Lua, JDBC): implement the SPI changes. JDBC gets a new
  `clew-task-2-<dbms>` changeset; the released `clew-task-1-*` changesets never change.
- **TCK:** the missing guards and races.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Redis Lua, JDBC (PostgreSQL, MySQL, MariaDB, H2),
Liquibase through migratory, Testcontainers.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`, §9 (tasks) and §8.4.
- The review that drives this plan: `docs/superpowers/plans/2026-12-18-clew-tasks-review.md`.
  IDs below (C1, I1…, A1…) refer to it.

**Relation to milestone 7.** M7 Task 2 ("tasks persist the identity") is dropped from M7.
Identity goes into the `attributes` part this plan adds (Task 4), so M7 needs no store or schema
change. M7's Tasks 1 and 3–6 are independent of this plan.

## Decisions (proposed; James decides)

1. **Clock model (I3, A2): node clocks stay, and the bound is documented and enforced.**
   - Stores keep receiving `Instant now` from the caller.
   - The docs require clock skew between nodes below `lease-duration − heartbeat-interval`
     (20 s by default).
   - Startup fails if `heartbeat-interval > lease-duration / 2`, so the tolerance is never under
     half a lease.
   - Store-side time (Redis `TIME`, `CURRENT_TIMESTAMP`) is rejected: it would make H2,
     PostgreSQL, MySQL, MariaDB and Redis each define "now" differently, and the TCK could no
     longer drive time.
2. **Fencing stays lease-based (A3); an attempt counter is added (I4).**
   - `TaskRecord.attempts` (int) is incremented by every `claim`, including the first.
   - `clew.tasks.max-attempts` defaults to 5. A claim that would exceed it settles the task
     `failed` with "Task exceeded its attempts" instead of running it.
   - Replacing lease fencing with epochs was considered. It rewrites the most delicate code in
     three stores for no correctness gain, since the review found the lease fencing sound.
3. **Owner and attributes (A1).**
   - `TaskRequest.principal` becomes `owner`: an opaque `String`, compared exactly, with null
     meaning anonymous.
   - `TaskRequest` gains `ObjectNode attributes`: free-form JSON the engine stores and returns
     untouched, never null (empty when unused).
   - The JDBC column keeps the name `principal`: renaming a released column costs a migration on
     every database and buys nothing.
   - `TaskStore.resume` and `cancel` take `String owner`.
4. **SPI evolution (A5).**
   - Operations added after 1.0 arrive as `default` methods. Each default either keeps today's
     behaviour or throws `UnsupportedOperationException`, and the README states this rule.
   - `releaseLease(taskId, Lease held)` is added now, as a required method: a graceful shutdown
     releases its leases so takeover is immediate.
5. **Journal writes stay whole-journal (A4).** An append operation can arrive later as a
   default method that delegates to `recordJournal` (Decision 4), so deferring it breaks no store.
6. **Active-task caps (I5).**
   - `clew.tasks.max-active` defaults to 10,000 across the cluster.
   - `clew.tasks.max-active-per-owner` defaults to 100, with anonymous tasks counted as one owner.
   - Both are checked before `create`. Over either cap, `tools/call` fails with JSON-RPC error
     -32000 "Too many active tasks", and no task is stored.
   - The new SPI operation `countActive(String owner, Instant now)` returns the owner's and the
     global counts of non-terminal, unexpired tasks.
   - Under concurrent creates the check is best-effort, documented as a soft cap.
7. **Expired tasks are invisible (I7).** `get`, `resume` and `cancel` treat a task past its
   `expiresAt` as absent in every store, which is JDBC's behaviour today. The TCK pins it.
8. **Persisted enum names are frozen (A6).** `TaskState` and `TakeoverPolicy` names are stored.
   Their Javadoc says so, and a test pins the set.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- Lean, fast, stable (design §2).
- Released changesets `clew-task-1-*` and their pinned checksums never change. New schema is a
  `clew-task-2-<dbms>` changeset for postgresql, mysql, mariadb and h2, with its checksum pinned.
- The `schema-*.sql` scripts are updated to the full current schema; they hold DDL only, with no
  comments.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names with `@Nested`,
  no mocks and no `Thread.sleep`; time is driven by the existing manual clock and heartbeat.
- Sonar: S6213, S7467, S5778, S1192, S1181, S3077, at most 7 parameters; zero issues at the gate.
- Each module covers itself at ≥95% of lines.
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- Never read mocapi or ripcurl source (design §15).

## Review Focus

1. **The store throws once on a journal write, then recovers.** The task finishes normally and
   the step's work is not repeated. Task 1 has
   `a_journal_write_that_throws_once_is_retried`.
2. **The store stays down past the lease.** The task is not settled by this node, and another
   node takes it over. Task 1 has `a_journal_write_that_keeps_failing_abandons_to_takeover`.
3. **A rolling deploy, with a task polled through a node lacking its tool.** The task is
   untouched and still runs on a node that has the tool. Task 2 has
   `a_node_without_the_tool_leaves_the_task`.
4. **`ALICE` cancels `alice`'s task on any store.** It is refused, the same as an unknown task.
   Task 6 has `owners_compare_exactly` in the TCK.
5. **101 tasks for one owner.** The 101st call fails with -32000 and no record is stored; another
   owner can still create tasks. Task 5 has `the_per_owner_cap_refuses_the_next_task`.

---

### Task 1: Store-write resilience (C1)

**Files:** `engine/task/TaskRunner.java`, `engine/replay/Round.java`, the task progress sink,
`engine/tool/ToolHandlers.java` (the outcome mapping); tests in the engine task tests, plus
`HookedStore`, which gains throwing hooks.

**Interfaces:** It produces package-private `StoreRetry`, which retries a fenced write while the
lease has time left. It makes 3 attempts, with backoff of 50 ms then 200 ms through the injectable
sleeper the heartbeat tests already use, and gives up early if the lease would lapse.

- [ ] **Step 1: Write the failing tests:**
  - `a_journal_write_that_throws_once_is_retried`: the task completes and the step ran once;
  - `a_journal_write_that_keeps_failing_abandons_to_takeover`: this node never settles, its local
    execution stops, and the lease is left to lapse;
  - `a_status_write_that_throws_is_logged_and_ignored`: the tool result is unchanged and one WARN
    is logged;
  - `a_settle_that_throws_once_is_retried`;
  - `a_settle_that_keeps_failing_leaves_the_task_for_takeover`: for a `FAIL`-policy tool, the
    result is not replaced by "Task execution was lost" while the settle is being retried.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement.**
  - A refused guard (`false` or empty) keeps today's meaning: the lease was lost, so stop.
  - Only an exception is "outcome unknown". After the retries it abandons without settling.
  - Status writes catch `RuntimeException`, log WARN with the task's short ID (Task 2), and
    continue.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and see it pass.
- [ ] **Step 5:** Commit as `fix(tasks): a store error abandons to takeover instead of failing the task`.

### Task 2: Runner correctness and lifecycle logs (I1, I2, I6, minors)

**Files:** `TaskRunner.java`, `TaskHandlers.java`, the sink; engine tests.

- [ ] **Step 1: Write the failing tests:**
  - `an_update_after_a_stale_local_execution_is_applied`: with A's execution mapped but stopped,
    `tasks/update` on A stores the answer and the task resumes (I1);
  - `a_node_without_the_tool_leaves_the_task`: `workFor` is consulted before any claim or
    resume. When it is absent, the store is untouched and the call answers as for a waiting task
    (I2);
  - `a_cancel_on_the_holding_node_stops_at_once`: the local execution is interrupted without
    waiting for a heartbeat;
  - `replayed_progress_does_not_rewrite_the_status`: during replay, before the journal end,
    progress writes are skipped;
  - `leases_are_unique_per_task_not_per_node`: 10,000 mints across distinct tasks keep their
    lease ends within `now + leaseDuration`;
  - `takeover_is_logged_at_info` and `a_policy_failure_is_logged_at_warn`: the message names the
    task's short ID, the tool and the previous owner;
  - `task_ids_are_validated`: an ID not matching `[A-Za-z0-9_-]{22}` gets the unknown-task -32602
    with no store call;
  - `logs_name_tasks_by_short_id`: logs carry the first 8 characters of a task ID, never the whole
    ID.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement.**
  - The local map holds executions; `resume` proceeds when the mapped execution is `stopped()`.
  - The tool lookup moves ahead of the store call.
  - Lease minting keeps a per-task last end, in a bounded map that drops entries when an
    execution ends.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and see it pass.
- [ ] **Step 5:** Commit as `fix(tasks): runner correctness and lifecycle logs`.

### Task 3: Clock bound and docs on time (I3)

**Files:** `ClewProperties.Tasks` validation, the README tasks section, llms.txt, and design §9.3.

- [ ] **Step 1: Write the failing test** `heartbeat_above_half_the_lease_fails_startup`:
  `lease-duration=30s` with `heartbeat-interval=16s` gives an `IllegalStateException` naming
  both properties.
- [ ] **Step 2: Run it and quote the failing output.**
- [ ] **Step 3:** Implement the check. Document the skew bound, with an example: at 30 s and
  10 s, clocks must agree within 20 s. Recommend NTP.
- [ ] **Step 4:** Run the autoconfigure module's verify and see it pass.
- [ ] **Step 5:** Commit as `fix(tasks): bound the heartbeat against the lease and document clock skew`.

### Task 4: SPI reshape: owner, attributes, attempts, releaseLease (A1, I4, A5, A6, Decisions 2–4, 8)

**Files:**
- `TaskRequest`: `owner` replaces `principal`, and `ObjectNode attributes` is added.
- `TaskRecord`: `int attempts`.
- `TaskStore`: `resume`/`cancel` take `owner`, `releaseLease` is added, and the Javadoc carries
  the evolution rule.
- `TaskJson`.
- The in-memory store; the Redis fields and Lua scripts (`attributes` and `attempts` fields;
  `claim` increments `attempts`; a new `release-lease.lua`).
- JDBC: the columns, the statements, the changesets `clew-task-2-{postgresql,mysql,mariadb,h2}`
  (ADD `attributes` as the same large-text type as `journal`, and ADD `attempts INT NOT NULL
  DEFAULT 0`), the `alter-2-<dbms>.sql` files, and `ClewTaskChangelogTest` pinning the 4 new
  checksums.
- `TaskRunner`: max-attempts, and `releaseLease` on `close()`.
- `ClewProperties.Tasks`: `maxAttempts`, with a default of 5 and a minimum of 1.
- The TCK.

**Interfaces:** It produces the new `TaskRequest(toolName, arguments, clientCapabilities, owner,
attributes, onTakeover, createdAt, ttl)` and `TaskRecord.attempts()`. Both have 8 components or
fewer, but `TaskRequest` has 8: check the S107 constructor limit, and add a builder if needed.

- [ ] **Step 1: Write the failing tests** (TCK):
  - `attributes_round_trip`, covering nested objects, arrays and Unicode;
  - `claim_increments_attempts`;
  - `release_lease_frees_the_task_for_an_immediate_claim`;
  - `release_with_a_stale_lease_is_refused`.

  Engine tests:
  - `a_claim_past_max_attempts_fails_the_task`;
  - `close_releases_held_leases`;
  - `persisted_enum_names_are_pinned`.

  Migration: on H2, a database that has only `clew-task-1` gains both columns, and existing rows
  get `attempts=0` and empty attributes. The PostgreSQL, MySQL and MariaDB migratory ITs pass the
  extended contract.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement across all three stores.** The engine sets `attributes` to `{}` for now;
  M7 fills it with the identity.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine,clew-task-tck,clew-task-redis,clew-task-jdbc,clew-task-multinode,clew-spring-boot-autoconfigure -am verify`
  and see it pass.
- [ ] **Step 5:** Commit as `feat(tasks): owner and attributes, attempt limit, lease release`.

### Task 5: Active-task caps (I5, Decision 6)

**Files:**
- `TaskStore.countActive`, returning a new record `ActiveCounts(long owner, long total)`.
- The stores:
  - in-memory: a scan;
  - JDBC: one `SELECT` with conditional sums over non-terminal rows whose `expires_at > now`;
  - Redis: a sorted set `clew:tasks:active` and one per owner, `clew:tasks:active:<owner hash>`,
    scored by expiry. `create` adds to both, and a terminal transition removes from both.
    `countActive` runs `ZREMRANGEBYSCORE` then `ZCARD`, in one script.
- `ToolHandlers`, which checks the caps before `create`.
- `ClewProperties.Tasks` gains `maxActive` (10,000) and `maxActivePerOwner` (100).

- [ ] **Step 1: Write the failing tests:**
  - `the_per_owner_cap_refuses_the_next_task`: the 101st call gives -32000 "Too many active
    tasks", no record is stored, and another owner succeeds;
  - `the_global_cap_refuses_the_next_task`;
  - `terminal_and_expired_tasks_do_not_count`;
  - TCK `count_active_counts_owner_and_total`.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3:** Implement. Redis keys derive the owner part from a SHA-256 hex of the owner,
  never the raw string.
- [ ] **Step 4:** Run the same module set as Task 4 with verify, and see it pass.
- [ ] **Step 5:** Commit as `feat(tasks): cap active tasks per owner and in total`.

### Task 6: TCK expansion (I7, Decision 7)

**Files:** `TaskStoreContract`, the stores (expired tasks become invisible in memory and Redis),
and `ClewTaskChangelogTest`, which pins the checksum version.

- [ ] **Step 1: Write the TCK tests:**
  - `owners_compare_exactly`: case, trailing space, accents;
  - `lease_owners_and_pending_keys_compare_exactly`;
  - races, each run 200 times through the contract's existing concurrent harness:
    - `cancel_versus_settle_yields_one_terminal_state`;
    - `cancel_versus_resume`;
    - `claim_versus_fail_abandoned`;
    - `claim_versus_stale_renew` (exactly one applies);
  - `an_expired_task_is_absent` for `get`, `resume` and `cancel`;
  - `a_journal_at_the_cap_round_trips` (1 MiB);
  - `status_with_supplementary_and_control_characters_round_trips`. A store that rejects NUL fails
    loudly, never silently; PostgreSQL: strip or reject NUL in the engine before the store, and
    say which;
  - `the_sweep_keeps_live_tasks`;
  - `ClewTaskChangelogTest` pins `ChecksumVersion` explicitly.
- [ ] **Step 2: Run them against all stores** and quote which fail.
- [ ] **Step 3: Fix the stores** until the contract passes everywhere.
- [ ] **Step 4:** Run the full `-Pci` gate.
- [ ] **Step 5:** Commit as `test(tasks): contract covers exact comparison, races, expiry and payload extremes`.

### Task 7: Docs

**Files:**
- README (tasks section): caps, max attempts, clock bound, lease release, the owner and
  attributes SPI, and the SPI evolution rule.
- llms.txt.
- CHANGELOG (Added only).
- Design §9: a §9.2 SPI update, §9.3 time and attempts, and §8.4 corrected to say the execution
  ID differs from the task ID. Also list MariaDB and migratory in §9.2 and the `JdbcTaskStore`
  Javadoc.
- The review file: mark each finding fixed, decided, or deferred with a pointer.

- [ ] Write the docs and commit as `docs(tasks): hardening`.

### Task 8: Gate

- [ ] `./mvnw -Pci clean verify` in a detached worktree: exit 0, 0 noise lines.
- [ ] javadoc: exit 0.
- [ ] Conformance on port 8091: exit 0.
- [ ] Per-module coverage ≥95%.
- [ ] A whole-branch Opus review, one fix wave and a scoped re-review.
- [ ] Merge to main, push, and confirm Sonar shows 0 issues.

## Deferred (recorded, not done here)

- An append-shaped journal write (A4, Decision 5).
- Validating an elicit answer at `tasks/update` against the stored pending request. Today an
  invalid answer fails the task; the minor stands as a known limitation.
- A startup probe for the JDBC table-name mismatch: it needs a query at startup, which
  conflicts with migratory's ordering.
- Multi-node tests for a zombie writer and for `FAIL` policy across nodes. Task 1's unit tests
  cover the logic; the multi-node versions go to the M9 profiling pass.
- Deduplicating the tasks created when a `requestState` token is replayed. The caps bound it.
