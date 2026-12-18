# clew milestone 4: tasks, single node — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `@ClewTask` tool called by a client that declares the `io.modelcontextprotocol/tasks`
extension runs as a durable task. The task is polled with `tasks/get`, receives input with
`tasks/update` and is cancelled with `tasks/cancel`. It survives the loss of the node running it
through lease takeover. The ten `tasks-*` conformance scenarios run in CI.

**Architecture:**
- **A task begins at its first step (James, 2026-12-18).** A `@ClewTask` tool runs on the
  request like any other tool. Elicits before its first `ctx.step` are ordinary synchronous rounds
  (`InputRequiredResult`, M3). The first step that would run for real hands off:
  - clew stores the journal so far in a new task record;
  - it returns `CreateTaskResult`;
  - a background execution replays the handler from the top, with the recorded answers returned
    instantly.

  This is SEP-2663's composition rule, built from M3's replay engine: the handoff is one more way
  for a round to stop, like an unanswered elicit.
- **One journal, two carriers.** M3's `Round` and `Journal` run unchanged inside a task. The task
  carrier is the `TaskStore` record instead of the `requestState` token. A `Round.Recorder` hook
  persists the journal after every step and answer, before the handler continues (design §9.3).
- **The engine owns the lifecycle; the store owns the state.** `TaskRunner` claims a lease, runs
  the execution on a virtual thread, renews the lease on a heartbeat, and settles the outcome into
  the store. The store is the `TaskStore` SPI, with an in-memory implementation in M4 and Redis
  in M5. Every transition is one atomic `update`.
- **The wire stays in one package.** Everything SEP-2663-specific lives in
  `engine.task.wire`, so the move from extension to core touches only that package (design §9.6):
  - the method names, the capability check, and the result shapes;
  - the `Mcp-Name` rule, which lives in clew-http's header table.

**Tech Stack:** unchanged from M3: Java 25, Spring Boot 4.2.1 (BOM), Jackson 3 (`tools.jackson`),
oss-parent 1.2.0, methodical 0.14.0, Specular 0.6.0, victools 5.0.0. The conformance suite moves
to `@modelcontextprotocol/conformance` **0.2.0** (final). No new dependency.

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md).
Read §9 in full, plus §2, §5, §8, §10 and §15. Task 0 amends §5 and §9 to match SEP-2663 and the
decisions below; read the amended text.
**Roadmap:** [`2026-12-17-clew-roadmap.md`](2026-12-17-clew-roadmap.md), row 4.
**Binding inputs:** [`2026-12-18-clew-m3-carryovers.md`](2026-12-18-clew-m3-carryovers.md), the
"Carried to milestone 4" and "For milestone 4" sections. The carry-over map below places every
item.
**Protocol authority:**
- `seps/2663-tasks-extension.md` in `modelcontextprotocol/modelcontextprotocol`: the Specification,
  Error Handling and Composition sections. It is the spec text, an allowed input under design §15.
- The scenario texts of conformance suite 0.2.0 (`npx @modelcontextprotocol/conformance@0.2.0 list
  --server`, with the descriptions in the package's `dist/index.js`).
- `clew-model/src/test/resources/mcp/schema.json` for every core type: `InputRequests`,
  `ServerCapabilities.extensions`, error codes.

## Spec findings that shape this plan

1. **Design §9 describes the 2025-11-25 experimental tasks; SEP-2663 replaced them.**
   - The client no longer opts in per call. There is no `task` parameter and no tool-level
     `taskSupport`. A client that declares the extension in
     `_meta["io.modelcontextprotocol/clientCapabilities"].extensions` lets the server decide
     ("The server is the sole decider").
   - `tasks/result` and `tasks/list` are removed and MUST answer -32601. The result is inlined in
     `tasks/get`.
   - `tasks/update` (new) carries `inputResponses`. `tasks/update` and `tasks/cancel` return an
     empty `{resultType:"complete"}` ack.
   - `CreateTaskResult` is flat: `resultType:"task"`, `taskId`, `status`, `statusMessage?`,
     `createdAt`, `lastUpdatedAt`, `ttlMs` (integer or null) and `pollIntervalMs?`, with no
     `task` wrapper and no `requestState`.
   - `tasks/get` returns a `DetailedTask` with `resultType:"complete"`:
     - `input_required` adds `inputRequests`;
     - `completed` adds `result` (the `CallToolResult`, with `isError:true` for a tool error);
     - `failed` adds `error` (a JSON-RPC error, for protocol-level faults only).
2. **Composition (SEP-2663):** servers "SHOULD resolve all MRTR exchanges synchronously before
   responding with a `CreateTaskResult`". `tasks-mrtr-composition` checks this. Hence James's
   first-step rule.
3. **Gating:**
   - A client that did not declare the extension on *this request* never gets `CreateTaskResult`.
   - Its `tasks/get`, `tasks/update` and `tasks/cancel` get -32021 with data
     `{"requiredCapabilities":{"extensions":{"io.modelcontextprotocol/tasks":{}}}}`.
   - A tool that cannot run without a task gets the same -32021 on `tools/call`
     (`tasks-required-task-error`).
4. **Errors:**
   - An unknown `taskId` is -32602 ("MUST" for `tasks/get`, "SHOULD" for update and cancel; clew
     does it for all three).
   - `tasks/cancel` on a terminal task is the same ack as on a running one.
   - `tasks/update` ignores keys that are not outstanding.
5. **Routing header:** `tasks/get`, `tasks/update` and `tasks/cancel` carry `Mcp-Name: <taskId>`,
   validated like SEP-2243's other names (-32020, HTTP 400) (`tasks-request-headers`).
6. **Progress is not sent on tasks** ("not supported on tasks in general"). Design §9.5 already
   maps `ctx.progress` inside a task to `statusMessage`.
7. **Strong create:** `CreateTaskResult` is returned only after a `tasks/get` for it would
   resolve.
8. **`notifications/tasks` and `subscriptions/listen` are optional.** clew sends neither in M4.
9. **Partial fulfilment** (`tasks-mrtr-input`) needs two input requests pending at once (the
   `multi_input` fixture). clew has one pending input at a time (M3 Decision 1, James: several
   inputs in one round are out of scope). That one check is an expected failure.

## Decisions (controller, 2026-12-18; Decision 1 is James's)

1. **A task begins at its first step (James).** For a `@ClewTask` tool called by a declaring
   client:
   - elicits before the first step are synchronous MRTR rounds (`InputRequiredResult` with a
     `requestState`);
   - the first step that is not already journaled stops the round with a handoff;
   - a tool that returns before any step gives an ordinary `CallToolResult` (SEP-2663's
     immediate result);
   - a `@ClewTask` tool with no `ClewContext` parameter cannot step, so it hands off before it is
     invoked.

   The task keeps the MRTR phase's execution ID, so `StepKey`s are the same before and after the
   handoff.
2. **`@ClewTask` lives in clew-api:** `@ClewTask(boolean required() default false, TakeoverPolicy
   onTakeover() default TakeoverPolicy.RESUME)`, with `enum TakeoverPolicy { RESUME, FAIL }`.
   - It goes on a method that also has `@ClewTool`. On anything else it fails startup, naming the
     method.
   - `required = true` gives -32021 to a client that did not declare the extension, before the
     handler runs.
   - `required = false` runs such a client's call synchronously, with steps journaled in the
     `requestState` token as in M3.
3. **Model types (clew-model, package `org.jwcarman.clew.model`):**
   - `CreateTaskResult` and `GetTaskResult` are records;
   - `TaskStatus` and `ResultType.TASK = "task"` are `String` constants, like the existing
     `ResultType`.

   The types follow the SEP's TypeScript exactly. Timestamps are ISO-8601 UTC `String`s; `ttlMs`
   and `pollIntervalMs` are `Long`. The model has no request-params records: the engine reads
   `taskId` and `inputResponses` from the params tree, as M3 does for `inputResponses`.
4. **Store SPI (clew-engine, package `org.jwcarman.clew.engine.task`, public, for M5):**
   - `TaskStore` with `create`, `get` and `update`, exactly as design §9.2.
   - `TaskRecord`, an immutable record with withers.
   - `InMemoryTaskStore`, a `ConcurrentHashMap` using `compute` for `update`.
   - The store is the one new `@ConditionalOnMissingBean` seam (it amends M3 Decision 25).
5. **Task IDs:** 128 random bits from one `SecureRandom`, base64url without padding (22
   characters). On a server without authentication the ID is the capability (design §9.3).
6. **Ownership in M4 is the principal name** (`RequestContext.principal()`, null for anonymous),
   compared with `Objects.equals`. Issuer and subject replace it in M6. An unknown task, an
   expired task and another principal's task all give exactly `-32602 "Task not found"`.
7. **Expiry:** a record is absent once `now >= createdAt + ttl`. Reads check this, and
   `InMemoryTaskStore` evicts expired records lazily, at most once a minute, during `create`.
8. **Cancellation runs on the heartbeat (James, 2026-12-18):**
   - `tasks/cancel` sets `cancelled` atomically (a terminal state, so final) and acks.
   - The node holding the lease sees it on its next heartbeat and interrupts its execution.
   - There is no pub/sub and no cross-node signal.
   - Output produced after cancellation is discarded, because settling into a terminal record
     does nothing.
9. **Leases:**
   - 30 s, renewed every 10 s by one shared heartbeat thread per node.
   - A renewal that finds the lease owned by another node, or the task terminal, interrupts the
     local execution.
   - The node keeps a map from task ID to its running execution. It only points at its own
     threads (design §5 statelessness note, amended in Task 0).
10. **Takeover is lazy (design §9.3).**
    - It is triggered when `tasks/get` or `tasks/update` reads a `working` task whose lease has
      expired. That node claims the lease atomically.
    - `RESUME` replays from the journal.
    - `FAIL` settles `failed` with `{"code":-32603,"message":"Task execution was lost"}`.
    - The read still answers with the state it read.
11. **Input inside a task:**
    - An unanswered elicit settles `input_required` with `inputRequests` = `{key: ElicitRequest}`,
      the same key and shape as M3. The execution then ends and releases its lease.
    - `tasks/update` atomically moves `input_required` → `working` and stores the update's
      `inputResponses` in the record. It claims a lease only if the responses contain the
      pending key; otherwise it changes nothing and still acks.
    - The winner starts an execution, so concurrent updates resume exactly once.
    - Keys are the M3 elicit keys (a name, or `elicit-<position>`). They are unique over the
      execution, as SEP-2663 requires.
12. **Outcomes:**
    - A returned value or a tool error (`ClewToolException`, a translator, argument errors) →
      `completed` with the mapped `CallToolResult`.
    - A protocol error (`ClewProtocolException`, a `JsonRpcException`) → `failed` with that
      error.
    - Any other exception → `failed` with `{-32603, "Internal error"}`, and a WARN with the stack
      trace. This is M2's failure policy, and `protocol_error_job` relies on it.
    - Replay divergence (-32602) → `failed` with it.
    - Journal over cap → `failed` -32603, with the M3 WARN.
13. **Task journal cap:** `clew.tasks.max-journal-size`, default 1 MiB. Tasks exist for long
    work, so the token's 64 KiB is too small. `Journal` tracks its encoded size incrementally, so
    a round is O(n) and not O(n²) (M3 carry-over).
14. **Progress inside a task** updates `statusMessage` (design §9.5):
    - the `Progress` message if it has one;
    - otherwise `"<progress>/<total>"`, or `"<progress>"` without a total.

    The M2 monotonicity rule applies. No `notifications/progress` is sent.
15. **Discovery:** `server/discover` advertises `extensions: {"io.modelcontextprotocol/tasks":
    {}}` exactly when at least one `@ClewTask` tool is registered. `tasks/get`, `tasks/update`
    and `tasks/cancel` are registered under the same condition, so without task tools they are
    -32601.
16. **Defaults** (`clew.tasks.*`):
    - `ttl` 1h, reported as `ttlMs` 3600000;
    - `poll-interval` 1s;
    - `lease-duration` 30s;
    - `heartbeat-interval` 10s;
    - `max-journal-size` 1MB;
    - `node-id`, default 8 random hex characters per start.

    Startup fails unless `heartbeat-interval < lease-duration`.
17. **The legacy `task` parameter** on `tools/call` is ignored: no error, and no promotion.
18. **Shutdown:** closing the engine interrupts local executions without settling them. Their
    leases expire, and the next read on any node takes them over.

## Global Constraints

Carried from M3 (verbatim where possible):
- **Clean authorship (design §15).** Never open any file under `~/IdeaProjects/mocapi` or
  `~/IdeaProjects/ripcurl`, or their GitHub repos. Inputs: the MCP 2026-07-28 spec, SEP-2663,
  the conformance suite, the design doc and this plan.
- **Protocol:** `2026-07-28` only. Implement nothing deprecated (Roots, Sampling, Logging:
  SEP-2577; James, 2026-12-18: "I do not want to support anything deprecated"). No sessions.
- **Cancellation is tasks-only** (James, 2026-12-18): `notifications/cancelled` stays accepted
  and ignored.
- **Build:**
  - groupId `org.jwcarman.clew`;
  - license header owner `James Carman`, Apache 2.0;
  - parent `org.jwcarman:oss-parent:1.2.0`, `java.release` 25;
  - `spring-boot-dependencies` 4.2.1 imported.
- **Every task ends with `./mvnw -Pci clean verify` passing in a detached worktree**:
  `git worktree add --detach <scratch>/gateN HEAD`, run it there, then remove the worktree.
  The output must have 0 lines matching ` DEBUG `, `^\s+at `, ` WARN ` or ` ERROR `. Expect
  `-Xlint:all -Werror`, Spotless, license headers, and `dependency:analyze` with no warnings.
- **Never suppress a warning. No star imports. No fully-qualified class names in code.** Zero
  SonarCloud issues. No bean and no constructor takes more than 7 parameters.
- **Tests:**
  - snake_case names, `@DisplayNameGeneration(ReplaceUnderscores.class)`, `@Nested` groups;
  - JUnit 5 and AssertJ, no mocking frameworks;
  - a lambda passed to `assertThatThrownBy` makes exactly one throwing call;
  - integration tests run serially, bind `server.address=127.0.0.1` and target `127.0.0.1`
    (Task 11);
  - time comes from an injected `Clock`; no test sleeps longer than 2 s.
- **Pristine test output:** no WARN, ERROR or stack trace unless captured with `LogCapture` and
  asserted.
- **TDD:** a failing test first for every behaviour.
- **Commits** end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never push
  unless James or the milestone authorization says so.
- **Public API (design §2):**
  - `clew-api`, `clew-model` and `engine.task`'s SPI types (`TaskStore`, `TaskRecord`) are the
    semver contract. Every other package says "Internal" in its `package-info.java`.
  - Factories are `of(required fields)` plus copy-returning `withX(...)`.
  - Every public type has a one-line Javadoc.
  - `clew-model` records mirror the wire 1:1 and may exceed 7 components, as M1's `Tool` does.
    Every other constructor and method stays at 7 parameters or fewer.
- **Two mappers:** the wire mapper writes the envelopes and the `clew-model` records. Journal
  values stay as M3 defined them: exact-read wire JSON, bound by the application mapper.
  `TaskRecord` holds JSON trees, never bound user types.
- **Lean, fast:** no locks on the request path. The node's execution map is a
  `ConcurrentHashMap`, and the heartbeat is one scheduled thread per node.
- **Spec-defined values:** every wire name and code comes from SEP-2663, `schema.json` or the
  scenario text. Never invent one.
- **CHANGELOG `[Unreleased]`** states current behaviour, with only Added sections and no
  "now", "no longer" or "instead of". Shipped files carry no plan vocabulary (Task N,
  Decision N, M4, milestone, "design §").

## Review Focus

The inputs most likely to bite a user, which no feature test naturally covers. Each line's test
is added to the task that owns the code.

1. **Cancel during a blocking call that ignores interrupts.** `tasks/get` shows `cancelled` right
   after the ack. When the call finally returns, the result is discarded and the status stays
   `cancelled`, with no WARN. *Task 5:
   `a_result_after_cancel_is_discarded_and_the_status_stays_cancelled`.*
2. **Two `tasks/update` calls with the same answer at once** (two runners sharing one store).
   The task resumes exactly once, and the next step runs once. *Task 5:
   `concurrent_updates_resume_exactly_once`.*
3. **Takeover after steps have run.** Node A ran steps 1 and 2 and died during step 3. Node B's
   `tasks/get` takes over. Steps 1 and 2 are not rerun (each counter is 1), step 3 runs with the
   same `StepKey`, and the task completes. *Task 5:
   `takeover_replays_recorded_steps_and_reruns_the_unfinished_one`.*
4. **A handler that swallows everything around `ctx.step`** (`catch (Exception e)`). The handoff
   still returns `CreateTaskResult`. Inside the task, a swallowed interrupt after cancel leaves
   the status `cancelled`. *Tasks 4 and 6:
   `a_swallowed_handoff_still_creates_the_task`.*
5. **Probing task IDs.** An unknown ID, an expired task and another principal's task give
   byte-identical errors on `tasks/get`, `tasks/update` and `tasks/cancel`. *Task 7:
   `unknown_expired_and_foreign_tasks_are_indistinguishable`.*

## Carry-over map

| Carry-over (m3-carryovers.md) | Where |
|---|---|
| Task cancellation runs on the heartbeat; no pub/sub; amend design §9.4 | Decision 8; Task 0 (design), Task 5 |
| Plain calls have no in-flight tracking | Already done in M3; Task 0 removes the stale §5 statelessness exception |
| Cancellation is tasks-only | Global Constraints; Decision 8 |
| No deprecated features | Global Constraints; Task 10 (no sampling or roots fixtures) |
| Record tool arguments: the canonical-creator rule | Task 11 |
| ITs on 127.0.0.1 | Task 11; Global Constraints |
| `ClewStartupBanner` `getIfAvailable` with two transports | **Not in M4**: no second transport yet |
| `Journal` O(n²) | Decision 13; Task 4 |
| Cosmetic minors (shared trees, relabels, PIT survivors, helper dedupe, extra detection tests, nested `@JsonIgnoreProperties`) | **Not in M4**: unrelated to tasks. Each stays listed in m3-carryovers.md |
| Legacy `initialize` gets -32020 "MCP-Protocol-Version header is required" (found with the Inspector) | **Not in M4**: interop with pre-2026 clients, for the 1.0 hardening pass |

---

## File structure

New and changed files only. Paths are under `src/main/java/org/jwcarman/clew/` unless noted.

```
docs/superpowers/specs/2026-12-17-clew-design.md  §5, §9 amended                         (Task 0)
clew-conformance/run-conformance.sh, README.md, expected-failures*.yaml                  (Tasks 0, 10)
clew-model/   model/CreateTaskResult, GetTaskResult, TaskStatus                             (new)
                    ResultType (+TASK)                                                  (changed)
clew-api/     api/ClewTask, TakeoverPolicy                                                  (new)
clew-engine/  engine/replay/Round (+handoff, +Recorder, task factory), Journal (size),
                    Replay (+settle handoff), TaskHandoff                                (changed/new)
              engine/task/   TaskStore, TaskRecord, TaskRequest, TaskPhase, TaskInput, TaskState,
                             Lease, InMemoryTaskStore,
                             TaskIds, TaskSettings, TaskRunner, TaskExecution,
                             TaskSink, package-info                                        (new)
              engine/task/wire/ TasksExtension, TaskResults, TaskHandlers, package-info       (new)
              engine/tool/ToolHandlers, RegisteredTool (+task)                            (changed)
              engine/discover/DiscoverHandler (+extensions)                               (changed)
clew-http/    http/HeaderValidator (Mcp-Name for tasks/*)                                 (changed)
clew-spring-boot-autoconfigure/
              autoconfigure/ClewProperties (+Tasks), ClewEngineAutoConfiguration,
                   ClewHandlerScanner (@ClewTask), ClewStartupBanner (tasks row)          (changed)
              resources/META-INF/spring-configuration-metadata.json                      (changed)
              src/test/.../TasksIT                                                         (new)
clew-conformance/ ConformanceTasks                                                         (new)
README.md, llms.txt, CHANGELOG.md, docs/index.md                                          (changed)
```

---

### Task 0: Design amendments and the conformance suite bump

The controller commits this task (it is doc and script only). It runs no implementer.

**Files:**
- Modify: `docs/superpowers/specs/2026-12-17-clew-design.md`, `clew-conformance/run-conformance.sh`,
  `clew-conformance/README.md`, `clew-conformance/expected-failures*.yaml`.

- [ ] **Step 1:** Amend the design:
  - §5's statelessness rule: drop the in-flight request map exception (M3 removed it) and add
    the task node's execution map (Decision 9).
  - §9.1: replace the decision table with SEP-2663's server-directed rule and Decisions 1, 2
    and 17.
  - §9.2: add the record fields that Task 3 defines.
  - §9.3: add the first-step handoff (Decision 1) and the input flow (Decision 11).
  - §9.4: heartbeat-only cancellation (Decision 8), with no pub/sub. Note that M5 drops the
    Redis cancel channel.
  - §9.6: SEP-2663's methods, with `tasks/result` and `tasks/list` removed.

  Mark each change "(SEP-2663)" or "(James, 2026-12-18)".
- [ ] **Step 2:** Set `SUITE_VERSION="0.2.0"` in `run-conformance.sh` and run it.
  - Expected: exit 0, active 22/0, and the draft baseline unchanged.
  - If 0.2.0 changes a count, explain each difference in the commit message.
  - A new failure is fixed or listed with its reason, never left unexplained.
- [ ] **Step 3:** Commit `docs(plan): design amendments for SEP-2663 tasks; conformance 0.2.0`.

### Task 1: Model types

**Files:**
- Create: `clew-model/.../model/CreateTaskResult.java`, `GetTaskResult.java`, `TaskStatus.java`.
- Modify: `clew-model/.../model/ResultType.java`.
- Test: `clew-model/src/test/.../model/TaskModelTest.java`.

**Interfaces:**
- Produces:
  - `TaskStatus`: the constants `WORKING="working"`, `INPUT_REQUIRED="input_required"`,
    `COMPLETED="completed"`, `CANCELLED="cancelled"` and `FAILED="failed"`.
  - `ResultType.TASK="task"`.
  - `record CreateTaskResult(@JsonProperty("_meta") Map<String,Object> meta, String
    resultType, String taskId, String status, String statusMessage, String createdAt, String
    lastUpdatedAt, Long ttlMs, Long pollIntervalMs)`, with `of(taskId, status, createdAt,
    lastUpdatedAt, ttlMs)` (resultType `TASK`) and `withStatusMessage` / `withPollIntervalMs` /
    `withMeta`.
  - `record GetTaskResult(... the same task fields, resultType COMPLETE ..., Map<String,
    ElicitRequest> inputRequests, JsonNode result, JsonNode error)`, with the same `of(...)`
    plus `withInputRequests`, `withResult` and `withError`.
  - The constructors reject: a `resultType` other than the fixed one; a `status` outside
    `TaskStatus`; `inputRequests` unless the status is `input_required` (where it is required
    and non-empty); `result` unless `completed` (required there); `error` unless `failed`
    (required there).

- [ ] **Step 1:** Write `TaskModelTest`. Name the tests by the rule they check:
  - `create_task_result_serializes_flat_with_result_type_task`: the JSON has keys exactly
    `resultType, taskId, status, createdAt, lastUpdatedAt, ttlMs` for `of(...)`, and no `task`,
    `ttl`, `pollInterval` or `requestState` key;
  - `ttl_ms_null_is_written_as_null`: `ttlMs` is required but nullable;
  - `a_completed_detailed_task_inlines_its_result`;
  - `a_failed_detailed_task_inlines_its_error`;
  - `input_required_needs_input_requests`;
  - one test per constructor rule above.
- [ ] **Step 2:** Run `./mvnw -pl clew-model test`. Expected: FAIL (types missing).
- [ ] **Step 3:** Implement. Follow the inclusion and `_meta` conventions of `InputRequiredResult`.
  `ttlMs` needs a per-property inclusion of `ALWAYS`, so null is written.
- [ ] **Step 4:** Run the tests. Expected: PASS. Then run the gate.
- [ ] **Step 5:** Commit `feat(model): tasks extension result types`.

### Task 2: `@ClewTask` and `TakeoverPolicy`

**Files:**
- Create: `clew-api/.../api/ClewTask.java`, `TakeoverPolicy.java`.
- Test: `clew-api/src/test/.../api/ClewTaskTest.java`.

**Interfaces:**
- Produces: `@Target(METHOD) @Retention(RUNTIME) @Documented @interface ClewTask { boolean
  required() default false; TakeoverPolicy onTakeover() default TakeoverPolicy.RESUME; }` and
  `enum TakeoverPolicy { RESUME, FAIL }`.

- [ ] **Step 1:** Test `defaults_are_optional_and_resume` by reading the annotation from a
  fixture method.
- [ ] **Step 2:** Implement, with Javadoc stating:
  - Decision 1's first-step rule;
  - the requirement to pair it with `@ClewTool`;
  - what `required` does;
  - what each policy does;
  - that a tool needing a fresh downstream credential after takeover declares `FAIL`
    (design §9.3).
- [ ] **Step 3:** Run the gate and commit `feat(api): @ClewTask and TakeoverPolicy`.

### Task 3: `TaskStore` SPI, `TaskRecord` and the in-memory store

**Files:**
- Create: in `clew-engine/.../engine/task/`: `TaskStore.java`, `TaskRecord.java`,
  `TaskState.java`, `TaskRequest.java`, `TaskPhase.java`, `TaskInput.java`, `Lease.java`,
  `InMemoryTaskStore.java`, `TaskIds.java`, `package-info.java`.
- Test: `clew-engine/src/test/.../engine/task/TaskRecordTest.java`, `InMemoryTaskStoreTest.java`,
  `TaskIdsTest.java`.

**Interfaces:**
- Produces:
  - `public interface TaskStore { TaskRecord create(TaskRecord initial); Optional<TaskRecord>
    get(String taskId); Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord>
    mutation); }`. `update` is an atomic read-modify-write, and the mutation may be retried. An
    absent task gives an empty result.
  - `public enum TaskState { WORKING, INPUT_REQUIRED, COMPLETED, FAILED, CANCELLED; boolean
    terminal(); String wireName(); }`.
  - `public record Lease(String owner, Instant expiresAt) { boolean expired(Instant now); }`.
  - The record is grouped so that no constructor exceeds 7 parameters:
    - `public record TaskRequest(String toolName, JsonNode arguments, ObjectNode
      clientCapabilities, String principal, TakeoverPolicy onTakeover, Instant createdAt,
      Duration ttl)`: the facts fixed at creation.
    - `public record TaskPhase(TaskState state, String statusMessage, Instant lastUpdatedAt,
      JsonNode outcome)`. `outcome` is the `CallToolResult` tree when `COMPLETED`, the JSON-RPC
      error when `FAILED`, and null otherwise.
    - `public record TaskInput(String pendingKey, JsonNode pendingRequest, JsonNode
      inputResponses)`: null unless input is pending or was just answered.
    - `public record TaskRecord(String taskId, String executionId, TaskRequest request, TaskPhase
      phase, ArrayNode journal, TaskInput input, Lease lease)`.
  - `TaskRecord` factory and methods:
    - `of(taskId, executionId, request, journal)` gives `WORKING` at `request.createdAt()`, with
      no input and no lease.
    - Withers for each mutable field.
    - `boolean expired(Instant now)`.
    - Transition helpers, each returning `this` unchanged when the record is terminal:
      `settle(TaskState, JsonNode resultOrError, Instant now)`, `cancel(Instant now)`,
      `awaitInput(String key, JsonNode request, ArrayNode journal, Instant now)`,
      `resume(JsonNode inputResponses, Lease lease, Instant now)` (only from `INPUT_REQUIRED`
      when `inputResponses` has `pendingKey`), and `claim(Lease lease, Instant now)` (only when
      `WORKING` with no lease or an expired one).
  - `public final class InMemoryTaskStore implements TaskStore`, with a `Clock` constructor
    argument for the lazy eviction (Decision 7).
  - `public final class TaskIds { static String newId(); }`: 22 base64url characters
    (Decision 5).

- [ ] **Step 1:** Write the tests:
  - `TaskRecordTest`: `terminal_states_are_final` (each transition on each terminal state returns
    the same record), `resume_needs_the_pending_key`, `claim_only_takes_a_free_or_expired_lease`,
    and `expired_at_created_plus_ttl`.
  - `InMemoryTaskStoreTest`: `create_then_get_resolves_immediately` (strong create),
    `update_is_atomic_under_contention` (64 virtual threads each `claim` one record; exactly one
    wins), `update_of_an_absent_task_is_empty`, and
    `expired_records_are_evicted_no_more_than_once_a_minute`.
  - `TaskIdsTest`: `ids_are_22_url_safe_characters_and_distinct`.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement. `update` uses `ConcurrentHashMap.compute`. Expiry is not filtered in
  the store; reads in the engine filter it (Task 7).
- [ ] **Step 4:** Run the tests and the gate. Expected: PASS.
- [ ] **Step 5:** Commit `feat(engine): task store SPI and in-memory store`.

### Task 4: `Round` hands off, records, and runs inside a task

**Files:**
- Modify: `clew-engine/.../engine/replay/Round.java`, `Journal.java`, `Replay.java`.
- Create: `clew-engine/.../engine/replay/TaskHandoff.java`, `TaskHandoffSignal.java`.
- Test: `RoundTest.java`, `ReplayTest.java`, `JournalTest.java`.

**Interfaces:**
- Consumes: M3's `Round`, `Replay.begin`/`settle`, `InputResponses` and `Journal`.
- Produces:
  - `Replay.begin(ReplayRequest, RequestContext, boolean handOffAtFirstStep)`. The existing
    two-argument form delegates with `false`.
  - `Round.handedOff()` (boolean).
  - The handoff stops the round with a package-private `TaskHandoffSignal` (like
    `InputRequiredSignal`), remembered in `stop`.
  - `public interface TaskHandoff { JsonNode start(Round round, ReplayRequest request,
    RequestContext ctx); }`.
  - `Replay.settle(Round, ReplayRequest, RequestContext, String label, boolean returned,
    TaskHandoff handoff)`. The order is failure → overCap → suspended → **handedOff** (return
    `handoff.start(...)`) → `requireFullyReplayed`. The M3 form passes a handoff that throws
    `IllegalStateException`.
  - `Round.journalJson()` (an `ArrayNode`, public, for the task carrier).
  - `Round.pendingInput()` (exists).
  - `public interface Round.Recorder { void record(ArrayNode journal); }`.
  - `public record Round.TaskInputs(String executionId, ArrayNode journal, JsonNode
    inputResponses, ObjectNode clientCapabilities, JsonNode arguments)`.
  - `public static Round Round.forTask(Services services, TaskInputs inputs, int
    maxJournalBytes, Recorder recorder)`. In a task round:
    - every append or answer calls `recorder.record(journalJson())` before the handler
      continues;
    - the cap is `maxJournalBytes`;
    - handoff is off.
  - `Journal` keeps a running encoded size, so `checkCap` is O(1) per append (Decision 13).

- [ ] **Step 1:** Write the tests:
  - `the_first_fresh_step_hands_off_and_runs_nothing`: a work counter stays 0, `handedOff()` is
    true, and the journal holds only the earlier elicit answers.
  - `a_journaled_step_replays_without_handing_off`: in a task round, recorded steps replay and the
    next fresh step runs.
  - `elicits_before_the_first_step_suspend_as_in_m3`, renamed to
    `elicits_before_the_first_step_suspend_for_input` (no plan vocabulary).
  - `a_swallowed_handoff_still_creates_the_task` (Review Focus 4): settle calls the handoff.
  - `the_recorder_sees_every_append_before_the_handler_continues`.
  - `a_task_round_caps_at_its_own_limit`.
  - `encoded_size_is_tracked_incrementally`: it equals `toJson().toString()` bytes after each
    append and answer.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement. The handoff checks before the work runs, in `step` after the replay
  lookup finds no entry.
- [ ] **Step 4:** Run the engine tests, all of M3 included, and the gate. Expected: PASS.
- [ ] **Step 5:** Commit `feat(replay): hand off to a task at the first step; task rounds record
  as they go`.

### Task 5: `TaskRunner`: executions, leases, heartbeat, settle, takeover

**Files:**
- Create: in `clew-engine/.../engine/task/`: `TaskSettings.java`, `TaskRunner.java`,
  `TaskExecution.java`, `TaskSink.java`.
- Test: `TaskRunnerTest.java`, `TaskTakeoverTest.java`.

**Interfaces:**
- Consumes: `TaskStore`/`TaskRecord` (Task 3), `Round.forTask` and `Recorder` (Task 4).
- Consumes: `ToolRegistry`/`RegisteredTool`, `ToolResultMapper` and the M2 failure mapping, through
  a callback. The runner does not know tools.
- Produces:
  - `public record TaskSettings(Duration ttl, Duration pollInterval, Duration leaseDuration,
    Duration heartbeatInterval, int maxJournalBytes, String nodeId)`, with `DEFAULTS`
    (Decision 16) and validation (heartbeat < lease).
  - `public interface TaskWork { JsonNode run(TaskRecord record, ClewContext ctx); }`. It returns
    the `CallToolResult` tree. A protocol fault is thrown as a `JsonRpcException`, and a handler
    stop as the round's signals.
  - `public final class TaskRunner implements AutoCloseable`. Constructor:
    `TaskRunner(TaskStore store, TaskSettings settings, Round.Services services, Clock clock,
    ThreadFactory threads, ScheduledExecutorService heartbeat)`.
  - `void start(TaskRecord claimed, TaskWork work)`. The record already holds this node's lease.
    It runs on a new virtual thread:
    1. build a task `Round` and a `HandlerContext` over a `TaskSink`;
    2. run `work`;
    3. settle per Decisions 11 and 12, with one `store.update` that also clears the lease;
    4. remove the execution from the node map.
  - `Optional<TaskRecord> takeOverIfAbandoned(TaskRecord read, Function<String, TaskWork>
    workFor)` (Decision 10).
  - `TaskSink implements ResponseSink`. `notify` of `notifications/progress` becomes a
    `statusMessage` update (Decision 14). `cancelRequested()` is true once the heartbeat sees the
    task terminal or the lease lost.
  - `HandlerContext` gains a package-visible constructor variant, or a factory, that takes the
    `TaskSink`. `isCancelled()` stays `sink.cancelRequested() || interrupted`.
  - Heartbeat, every `heartbeatInterval`, for each local execution: `store.update(claim renew)`.
    If the result is terminal, absent, or owned by another node, interrupt that execution's
    thread.

- [ ] **Step 1:** Write `TaskRunnerTest`. Use a controllable `Clock`, a `ScheduledExecutorService`
  stepped by hand, and real `InMemoryTaskStore`s. Tests:
  - `a_returned_value_completes_with_the_tool_result`;
  - `a_tool_error_completes_with_is_error_true`;
  - `a_protocol_error_fails_with_that_error`;
  - `an_unexpected_exception_fails_with_internal_error_and_one_warn` (captured);
  - `an_unanswered_elicit_parks_as_input_required_with_its_request`;
  - `progress_updates_the_status_message_and_sends_nothing`;
  - `the_journal_is_persisted_after_each_step_before_the_next_runs`;
  - `cancel_is_seen_on_the_next_heartbeat_and_interrupts`;
  - `a_result_after_cancel_is_discarded_and_the_status_stays_cancelled` (Review Focus 1);
  - `concurrent_updates_resume_exactly_once` (Review Focus 2, two runners on one store);
  - `a_lost_lease_interrupts_the_local_execution`;
  - `close_interrupts_without_settling`.
- [ ] **Step 2:** Write `TaskTakeoverTest`, with two runners `node-a` and `node-b` on one store:
  - `takeover_replays_recorded_steps_and_reruns_the_unfinished_one` (Review Focus 3): step
    counters 1/1/1, and the same `StepKey` for step 3 on both nodes;
  - `fail_policy_marks_the_task_failed_with_execution_lost`;
  - `a_live_lease_is_not_taken_over`.
- [ ] **Step 3:** Run them. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the tests and the gate. Expected: PASS, with pristine output.
- [ ] **Step 6:** Commit `feat(engine): task runner with leases, heartbeat cancel and takeover`.

### Task 6: `tools/call` runs `@ClewTask` tools as tasks

**Files:**
- Create: `clew-engine/.../engine/task/wire/TasksExtension.java`, `TaskResults.java`,
  `package-info.java`.
- Modify: `clew-engine/.../engine/tool/ToolHandlers.java`, `RegisteredTool.java`.
- Test: `ToolHandlersTaskTest.java`.

**Interfaces:**
- Produces:
  - `TasksExtension.ID = "io.modelcontextprotocol/tasks"`.
  - `static boolean declared(ObjectNode clientCapabilities)`: `extensions[ID]` is an object.
  - `static JsonRpcException.ProtocolError missing()`: -32021 "Missing required client
    capability", with the data from Spec finding 3.
  - `TaskResults.created(TaskRecord, TaskSettings)` gives the `CreateTaskResult` tree, and
    `TaskResults.detailed(TaskRecord, TaskSettings)` gives the `GetTaskResult` tree. Both write
    ISO-8601 UTC timestamps and integer milliseconds.
  - `RegisteredTool` gains a nullable fifth component `ClewTask task`, with `withTask(ClewTask)`
    and `Optional<ClewTask> taskOptions()`. Its existing `of(...)` sets null, and the scanner
    calls `withTask` (Task 9).
  - `ToolHandlers` constructor gains `Tasks tasks`, a small record of `(TaskStore store,
    TaskRunner runner, TaskSettings settings)`, null when no task tools exist. It stays at 7
    parameters or fewer.
  - Flow in `call` for a task tool, after the header check:
    1. `required` and not declared: throw `missing()` before `Replay.begin`.
    2. Declared and the tool takes no `ClewContext`: hand off at once.
    3. Declared: `replay.begin(request, ctx, true)`, and settle with a `TaskHandoff` that:
       - creates a `TaskRecord` holding this node's lease and the round's execution ID, journal
         and capabilities;
       - calls `runner.start`;
       - returns `TaskResults.created`.
    4. Not declared and not required: the M3 path unchanged.

- [ ] **Step 1:** Write `ToolHandlersTaskTest`, engine-level with `TestEngines` and the
  in-memory store. Tests:
  - `a_declaring_client_gets_create_task_result_at_the_first_step`;
  - `elicits_before_the_first_step_are_input_required_without_task_id`;
  - `the_task_result_reflects_answers_gathered_before_the_handoff` (composition);
  - `create_task_result_has_no_request_state`;
  - `tasks_get_resolves_right_after_create` (strong create);
  - `a_tool_that_returns_before_any_step_gives_an_immediate_result`;
  - `a_task_tool_without_clew_context_hands_off_before_running`;
  - `a_non_declaring_client_runs_an_optional_task_tool_synchronously`;
  - `a_non_declaring_client_gets_32021_for_a_required_task_tool_and_the_handler_never_runs`;
  - `the_legacy_task_param_is_ignored`;
  - `a_sync_only_tool_never_becomes_a_task`;
  - `a_swallowed_handoff_still_creates_the_task` (Review Focus 4, end to end).
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement. `TaskWork` for a tool invokes `tool.invoker().invoke(round.arguments(),
  ctx)` and maps the result and errors exactly as `execute` does, through shared private
  helpers. Do not duplicate the mapping.
- [ ] **Step 4:** Run the engine tests and the gate. Expected: PASS.
- [ ] **Step 5:** Commit `feat(engine): @ClewTask tools become tasks at their first step`.

### Task 7: `tasks/get`, `tasks/update`, `tasks/cancel`, and discovery

**Files:**
- Create: `clew-engine/.../engine/task/wire/TaskHandlers.java`.
- Modify: `clew-engine/.../engine/discover/DiscoverHandler.java`.
- Test: `TaskHandlersTest.java`, `DiscoverHandlerTest.java`.

**Interfaces:**
- Produces:
  - `TaskHandlers(TaskStore, TaskRunner, TaskSettings, Function<String, TaskWork> workFor,
    ObjectMapper wire, Clock clock)`.
  - `registerWith(MethodRegistry)` registers `tasks/get`, `tasks/update` and `tasks/cancel`,
    and nothing else, so `tasks/result` and `tasks/list` stay -32601.
  - `DiscoverHandler.capabilitiesFor(tools, prompts, resources, completions, boolean tasks)`.

  Each method does these steps:
  1. Require `TasksExtension.declared`, else `missing()`.
  2. Read `params.taskId`, a non-empty string, else -32602.
  3. Find the record: absent, expired (Decision 7) or another principal → `-32602 "Task not
     found"`.
  4. Handle the method:
     - **`tasks/get`:** `runner.takeOverIfAbandoned`, then `TaskResults.detailed` of the record
       as read (Decision 10).
     - **`tasks/update`:** `params.inputResponses` must be an object, else -32602.
       - If the record is `input_required` and the responses hold `pendingKey`: atomically
         `resume` with this node's lease, then `runner.start`.
       - Otherwise, take over an abandoned `working` task, if there is one.
       - In every case ack `{"resultType":"complete"}`.
     - **`tasks/cancel`:** atomically `cancel`, then ack. A terminal task gets the same ack.

- [ ] **Step 1:** Write `TaskHandlersTest`:
  - `each_task_method_needs_the_extension_and_answers_32021`;
  - `tasks_result_and_tasks_list_are_method_not_found`;
  - `unknown_expired_and_foreign_tasks_are_indistinguishable` (Review Focus 5: byte-equal
    errors for all three methods);
  - `get_is_complete_typed_and_never_carries_request_state`;
  - `a_task_stays_readable_for_its_whole_ttl`;
  - `update_with_the_pending_key_acks_and_resumes`;
  - `update_with_other_keys_acks_and_changes_nothing`;
  - `cancel_acks_and_get_shows_cancelled`;
  - `cancel_of_a_terminal_task_is_the_same_ack`.
- [ ] **Step 2:** Write
  `DiscoverHandlerTest.advertises_the_tasks_extension_only_with_task_tools`.
- [ ] **Step 3:** Run them. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the tests and the gate. Expected: PASS.
- [ ] **Step 6:** Commit `feat(engine): tasks/get, tasks/update and tasks/cancel`.

### Task 8: `Mcp-Name` for task methods

**Files:**
- Modify: `clew-http/.../http/HeaderValidator.java`.
- Test: `HeaderValidatorTest.java`.

- [ ] **Step 1:** Write these tests:
  - `task_methods_need_mcp_name_matching_task_id` (missing → -32020; mismatch → -32020; match →
    passes), for each of `tasks/get`, `tasks/update` and `tasks/cancel`;
  - `a_task_id_header_is_compared_after_the_same_decoding_as_other_names`.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Add the three methods → `taskId` to `NAMED_METHODS`. Keep SEP-2663's names in
  one place, with a comment naming SEP-2663.
- [ ] **Step 4:** Run the tests and the gate. Expected: PASS.
- [ ] **Step 5:** Commit `feat(http): Mcp-Name routes task methods by task id`.

### Task 9: Configuration, scanning and wiring

**Files:**
- Modify: in `clew-spring-boot-autoconfigure/.../autoconfigure/`: `ClewProperties.java` (+`Tasks`),
  `ClewEngineAutoConfiguration.java`, `ClewHandlerScanner.java`, `ClewStartupBanner.java`, and
  `META-INF/spring-configuration-metadata.json`.
- Test: `TaskConfigurationTest.java`, `ClewHandlerScannerTaskTest.java`,
  `ClewStartupBannerTest.java`.

**Interfaces:**
- Produces:
  - `ClewProperties.Tasks(@DefaultValue("1h") Duration ttl, @DefaultValue("1s") Duration
    pollInterval, @DefaultValue("30s") Duration leaseDuration, @DefaultValue("10s") Duration
    heartbeatInterval, @DefaultValue("1MB") DataSize maxJournalSize, String nodeId)`.
  - Beans: `clewTaskStore` (`@ConditionalOnMissingBean`, `InMemoryTaskStore`),
    `clewTaskSettings`, and `clewTaskRunner` (`destroyMethod = "close"`, one heartbeat thread
    named `clew-task-heartbeat`, and virtual execution threads named `clew-task-`).
  - The scanner reads `@ClewTask`. It fails startup if `@ClewTask` is on a method without
    `@ClewTool`, naming the method. It sets `RegisteredTool.task`, and registers `TaskHandlers`
    and the discover flag only when a task tool exists.
  - The banner gets a `tasks` row: the count, plus names when there are 10 or fewer, as for
    other rows. The row appears only when the count is above zero.

- [ ] **Step 1:** Write these tests:
  - `defaults_match_the_documented_values`;
  - `heartbeat_not_below_lease_fails_startup`;
  - `a_custom_task_store_bean_replaces_the_in_memory_one`;
  - `clew_task_without_clew_tool_fails_startup_naming_the_method`;
  - `no_task_tools_means_no_task_methods_and_no_extension`;
  - `the_banner_lists_task_tools`;
  - metadata tests for the six properties.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the tests and the gate. Expected: PASS.
- [ ] **Step 5:** Commit `feat(autoconfigure): task configuration, store seam and wiring`.

### Task 10: End to end over HTTP and conformance

**Files:**
- Create: `clew-spring-boot-autoconfigure/src/test/.../TasksIT.java` and
  `clew-conformance/.../conformance/ConformanceTasks.java`.
- Modify: `ConformanceApp`, `run-conformance.sh`, `clew-conformance/README.md`.
- Create: `clew-conformance/expected-failures-tasks.yaml`.

**Fixtures** (`ConformanceTasks`, names and behaviour verbatim from the scenario texts):
- `greet`: sync-only. It returns `Hello, {name}!`.
- `slow_compute(int seconds)`: `@ClewTask`. It does `ctx.step("compute", …)`, sleeping `seconds`
  inside the step; `0` returns at once. It must settle to `cancelled` when cancelled while
  running; Decision 8 gives that.
- `failing_job`: `@ClewTask(required = true)`. A step sleeps about 1 s, then the tool throws
  `ClewToolException`.
- `protocol_error_job`: `@ClewTask`. A step throws `IllegalStateException`, giving `failed` -32603.
- `confirm_delete`: `@ClewTask`. It runs `ctx.step("lookup", …)` first, so the elicit happens
  inside the task, then `ctx.elicitOrThrow("confirm", …)`, then completes.
- `multi_input`: `@ClewTask`. A step, then two sequential elicits. The "two pending at once"
  check is an expected failure (Spec finding 9).
- `test_tool_with_task`: `@ClewTask(required = true)`. `ctx.elicitOrThrow("user_name", "What is
  your name?", Name.class)`, then a step, then text containing the name.

- [ ] **Step 1:** Write `TasksIT` (`RANDOM_PORT`, `server.address=127.0.0.1`), with real HTTP and
  real headers:
  - `create_poll_complete`;
  - `input_required_then_update_then_complete`;
  - `cancel_while_running_settles_cancelled`;
  - `composition_round_one_input_required_round_two_create_task`;
  - `mcp_name_mismatch_is_400_32020`;
  - `non_declaring_client_gets_400_32021_for_a_required_tool`.
- [ ] **Step 2:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`. Expected: PASS.
  These tests pin behaviour already built. If one fails, fix the owning task's code, not the
  test.
- [ ] **Step 3:** Add a third pass to `run-conformance.sh`. It runs each of the ten `tasks-*`
  scenarios with `--scenario` against the app. Use `expected-failures-tasks.yaml` if the suite
  accepts it there; otherwise compare in the script against the file's list. Either way, the
  script exits non-zero on any unexpected failure and reports all three statuses.
- [ ] **Step 4:** Run the script. Expected:
  - active 22/0, and the draft baseline unchanged;
  - the tasks pass shows only the partial-fulfilment check of `tasks-mrtr-input` failing,
    listed with "several input requests at once are not supported (one pending input per
    round)";
  - `tasks-status-notifications` passes, or is skipped as optional.

  Any other failure is fixed, or stopped and reported to the controller. Never list an
  unexplained failure.
- [ ] **Step 5:** README: describe the tasks pass, its baseline and the fixtures.
- [ ] **Step 6:** Run the gate and commit `test: tasks end to end over HTTP; conformance tasks
  pass`.

### Task 11: Carry-over hygiene

**Files:**
- Modify: the existing `*IT.java` files in `clew-spring-boot-autoconfigure` and `clew-http`.
- Modify: `clew-engine/.../engine/tool/` (tool-argument shape check) and the elicitation-shape
  helper it reuses.

- [ ] **Step 1:** Every IT binds `server.address=127.0.0.1` and targets `http://127.0.0.1:`.
  `grep -rn "localhost" --include='*IT.java'` must return nothing.
- [ ] **Step 2:** Record tool arguments. Write a failing test,
  `a_record_argument_built_through_a_non_canonical_creator_is_rejected_at_startup`. Then apply
  the canonical-constructor rule from the elicitation shape check to record-typed tool
  parameters. Startup names the tool and the parameter.
- [ ] **Step 3:** Run the gate and commit `fix: ITs on 127.0.0.1; record tool arguments need
  their canonical constructor`.

### Task 12: Milestone gate

**Files:**
- Modify: `CHANGELOG.md`, `llms.txt`, `README.md`, `docs/index.md`, `clew-conformance/README.md`,
  and any Javadoc that promises tasks later.

- [ ] **Step 1:** Grep shipped files for plan vocabulary and for "tasks are still to come" or
  "later":
  - `grep -rnE "Task [0-9]|Decision [0-9]|\bM[0-9]\b|milestone|design §" --include='*.java'
    --include='*.md' --include='*.txt' --include='*.yaml' . | grep -v docs/superpowers | grep -v
    target`;
  - plus the brief's "still to come" grep.

  Reword every hit.
- [ ] **Step 2:** CHANGELOG `[Unreleased] ### Added`, present tense:
  - `@ClewTask`, the first-step rule, required and takeover policies;
  - `tasks/get`, `tasks/update`, `tasks/cancel`;
  - the extension advertised in discovery;
  - `TaskStore`, the in-memory store and the store seam;
  - the six `clew.tasks.*` properties;
  - `Mcp-Name` for task methods.
- [ ] **Step 3:** `llms.txt` rule lines:
  - a task tool hands off at its first step, so do input gathering before it;
  - steps are what takeover skips, so put side effects in steps with their `StepKey`;
  - cancellation is seen within one heartbeat, so check `ctx.isCancelled()` in loops;
  - `onTakeover = FAIL` for tools that need a live credential;
  - in-memory tasks are single-node.

  README and `docs/index.md` status lines: tasks work on a single node; Redis and multi-node are
  still to come.
- [ ] **Step 4:** Run the gate, the conformance script (all three passes) and `mkdocs build
  --strict`.
- [ ] **Step 5:** Commit `docs: durable tasks`.

---

## Out of scope for M4

Add no extension points for these:
- **Redis `TaskStore`, multi-node Testcontainers tests:** M5. M5 also drops the Redis cancel
  channel from design §5.
- **`notifications/tasks` and `subscriptions/listen` task subscriptions:** optional in SEP-2663;
  revisit after M5.
- **Several input requests pending at once** (M3 Decision 1, James).
- **Tasks on methods other than `tools/call`:** SEP-2663 supports only `tools/call`.
- **Issuer and subject ownership, `ClewIdentity`:** M6. M4 compares principal names.
- **AOT hints for task types and the task runner:** the one nativization pass, M7.
- **The legacy `initialize` reply for pre-2026 clients:** 1.0 hardening.
- **A background sweeper for abandoned tasks** (design §9.3: lazy takeover only).
