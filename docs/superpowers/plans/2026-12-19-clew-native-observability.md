# Native and Observability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** clew runs as a GraalVM native image with every feature working, the MCP conformance
suite and a tasks smoke test proving it in CI, and each request, task round and step is visible
as a Micrometer observation with MDC keys in the logs.

**Architecture:**
- **Observability.** `clew-engine` gets a three-type observation SPI (`ClewObserver`,
  `ClewOperation`, `Observed`) and sets MDC itself through slf4j, which it already uses.
  `clew-spring-boot-autoconfigure` adapts the SPI to Spring Boot's `ObservationRegistry`, with
  a replaceable `ObservationConvention`. The engine gains no Micrometer dependency.
- **Native.** This is the one nativization pass (James, 2026-12-18).
  - Spring AOT contributions: a `BeanRegistrationAotProcessor` for handler beans, and
    `RuntimeHintsRegistrar`s.
  - Schemas are still generated at startup; the hints make that work in native (Decision 1).
  - Two `native` Maven profiles, outside `-Pci`, build the conformance app and a new unpublished
    `clew-native-smoke` app.
  - `.github/workflows/native.yml` runs them on pushes to main and on dispatch.
- **Operations.** Boot's own Actuator types: a `HealthIndicator` for the task store, an
  `InfoContributor`, and `AuditApplicationEvent`s published by a second `ClewObserver`. Denials
  reuse Spring Security's `AuthorizationDeniedEvent` (Decisions 12–16).
- The JMH part of roadmap row 9 is done (6b: `clew-benchmarks`, `benchmarks.yml`) and is not in
  this plan.

**Tech Stack:** Java 25, Spring Boot 4.2.1 (Spring Framework 7.1 AOT, `spring-boot-micrometer-observation`),
Micrometer Observation, slf4j MDC, GraalVM Liberica NIK 25.0.5.1, `native-maven-plugin` 1.1.21,
`graalvm/setup-graalvm` in CI.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §12 (observability), §13 (native), §7
  "Build-time schemas" (amended by Decision 1), §8.4 (execution ID), §9.3 (short task IDs).
- `docs/notes/native-spike.md`: the spike needed no library-internal hints.
- Roadmap row 9.
- Carry-overs, each a checklist line below:
  - `2026-12-18-clew-m3-carryovers.md` "For milestone 9";
  - `2026-12-18-clew-m5-carryovers.md` "Performance";
  - `2026-12-18-clew-m6-carryovers.md` "Native";
  - `2026-12-18-clew-m7-carryovers.md` "To M9";
  - `2026-12-18-clew-polish-carryovers.md` "To M9";
  - `2026-12-18-mocapi-sweep.md` §7 and §13;
  - the deferred multi-node items in `2026-12-18-clew-tasks-review.md` and
    `2026-12-18-clew-tasks-hardening.md`;
  - M8's `System.setOut` line in `2026-12-18-clew-m8-stdio.md`;
  - plus the 6c/7a/M8 native carry-overs (filled in at preflight).

## Decisions (made 2026-12-19 while James was away; each says why)

1. **Runtime hints, not build-time schemas.**
   - Native startup runs the same `ToolSchemaGenerator` as the JVM. The AOT processor registers
     the reflection it needs: binding hints for every parameter and return type, which cover
     victools' and Jackson's field, record-component, getter and constructor reads.
   - Why not compute schemas during AOT processing and embed them? That freezes three things
     that are only known at run time:
     - the `Environment` (`${...}` in descriptions is resolved at startup, design §7, and can
       differ by profile);
     - the application's `JsonMapper` configuration, which is a bean that AOT does not
       instantiate;
     - `@ClewTool(inputSchema)` files.

     Embedding would also add a second code path to keep in step with the generator.
   - The spike showed victools works in native with only these hints. Startup generation costs
     milliseconds.
   - Design §7 "Build-time schemas" and §13's "no runtime reflection for schemas" are amended to
     say this.
2. **The observation SPI lives in the engine; Micrometer lives in autoconfigure.**
   - The engine is Spring-free and Micrometer-free: `ClewObserver.NOOP` is the default, so the
     benchmarks and embedders pay nothing.
   - `MicrometerClewObserver` in autoconfigure turns each `ClewOperation` into an `Observation`
     with a `ClewObservationContext`. It is used only when an `ObservationRegistry` bean exists,
     which Spring Boot's own auto-configuration provides.
   - Users customise it the Micrometer way: a `ClewObservationConvention` bean replaces
     `DefaultClewObservationConvention`.
   - This amends §12's "observations live in the engine": the engine decides *what* is observed,
     and the adapter decides *how*.
3. **Observation names and keys.**
   - **Names.** OpenTelemetry MCP semantic-convention names for the standard thing, a `clew.`
     prefix for clew's own:
     - `mcp.server.operation`: one per request; contextual name `{method} {target}`;
     - `clew.task.round`: one per task execution round;
     - `clew.step`: one per *executed* step; replayed steps run nothing and are not observed.
   - **Low-cardinality keys** are always present, with `none` when they do not apply, so every
     meter of one name has the same tag keys, as Prometheus requires:
     - `mcp.method.name`: a *registered* method, else `_OTHER`;
     - `gen_ai.tool.name` and `gen_ai.prompt.name`: registered names only, else `none` (the set
       of registered handlers bounds them);
     - `error.type`: the JSON-RPC code as text, `tool_error` for an `isError` result, else
       `none`;
     - on `clew.task.round`, also `clew.task.outcome`: `completed`, `failed`, `cancelled`,
       `input_required`, `lease_lost` or `handed_off`.
   - **High-cardinality keys:**
     - `jsonrpc.request.id`, run through `LogSafe.clientString` and cut to 64 characters;
     - `mcp.protocol.version`;
     - `mcp.resource.uri`;
     - `clew.task.id`, the **short** ID only, because a full task ID is a bearer capability
       (§9.3);
     - `clew.step.name`.
4. **MDC keys:** `mcp.method`, `mcp.request.id`, `mcp.tool`, `mcp.execution.id` and
   `mcp.task.id` (the short ID).
   - The values are the same as the observation's (sanitised and capped).
   - The engine sets them with `MDC.putCloseable` around the work and restores each key's
     previous value afterwards. It never calls `MDC.clear()`, which would drop the user's keys
     and the tracer's `traceId` and `spanId`.
   - Task rounds set them on the runner's thread. The heartbeat thread sets none.
5. **Hint ownership.**
   - Modules that already depend on Spring own their hints through `META-INF/spring/aot.factories`:
     `clew-http`, `clew-oauth2`, `clew-task-jdbc` and `clew-task-redis`.
   - The Spring-free modules (`clew-model`, `clew-api`, `clew-engine`) get theirs from
     `ClewRuntimeHints` in autoconfigure. It scans `org.jwcarman.clew.model` with
     `ClassPathScanningCandidateComponentProvider`, default filters off (mocapi lesson 2), so a
     new model type needs no curation.
   - No hints for library internals (§13). A gap found in methodical, Specular, victools,
     migratory or networknt becomes an upstream issue, not a clew hint.
6. **Types a handler names only in its body** (`ctx.elicit(..., Answer.class)`, `ctx.step(...,
   Result.class, ...)`) are covered by Spring's own `@RegisterReflectionForBinding`, as §13
   already documents. There is no clew annotation and no bytecode scan.
   - In a native image (`System.getProperty("org.graalvm.nativeimage.imagecode") != null`), a
     Jackson `InvalidDefinitionException` for such a type, or an elicitation shape with no
     properties, is rethrown. The new exception names the type and says to add
     `@RegisterReflectionForBinding(<Type>.class)`.
7. **Prompt templates.** `ClewRuntimeHints` registers the conventional pattern `prompts/**`, as
   Spring Boot does for Thymeleaf's `templates/**`. Other paths need the application's own
   `RuntimeHintsRegistrar`, which the README shows. In native, `load`'s "missing" message adds
   that advice.
8. **`Nullability`.** The known `@Nullable` names become a public constant,
   `Nullability.KNOWN_ANNOTATIONS`, which `ClewRuntimeHints` registers with
   `registerTypeIfPresent`. Only annotations visible to clew's own class loader count, as on the
   JVM today; a native image has one loader anyway.
9. **Native CI** is `.github/workflows/native.yml`, on `push` to main and `workflow_dispatch`
   only.
   - It is not on pull requests (§13): each image takes about 5–8 minutes on a shared runner.
   - It uses `graalvm/setup-graalvm` (pinned by SHA) with `distribution: liberica` and
     `java-version: '25'`, the same NIK as the spike (25.0.5.1).
   - Jobs:
     - `native-conformance`: the conformance image and the full JVM suite list run against it;
     - `native-smoke`: a matrix over `memory`, `jdbc` and `redis`.
   - Each job has `timeout-minutes: 45`, and the workflow has
     `concurrency: native, cancel-in-progress: true`.
   - The gate runs it on the draft PR by dispatch.
10. **AOT freezes conditions**, so store choice and OAuth2 are fixed at build time.
    - `clew-native-smoke` is always secured with `clew-oauth2`.
    - It selects its store with a Spring profile passed to `process-aot` (`-Dnative.store=jdbc`
      sets `<profiles>`), and each store is a separate image.
    - The OAuth2 setup uses a static public key (M7 carry-over). The test generates the key pair
      at run time, so no private key is committed. KeycloakIT stays JVM-only.
11. **Local native.** Liberica NIK 25.0.5.1 is installed via mise on James's machine
    (`native-image --version` prints `native-image 25.0.5.1`), not via SDKMAN.
    - Check with `native-image --version` before any native step.
    - If it is missing, use `mise install java@liberica-nik-openjdk25-25.0.5.1+1`, or skip local
      native and rely on dispatching `native.yml` on the draft PR.
12. **Health is Boot's `HealthIndicator`, contributor `clewTaskStore`** (Task 8).
    - A `ClewTaskStoreHealthIndicator` bean, only when `spring-boot-health` is on the classpath,
      and switched off by Boot's own `management.health.clewtaskstore.enabled=false`
      (`@ConditionalOnEnabledHealthIndicator`). clew adds no property to turn it off.
    - The in-memory store is always UP and is never called.
    - Any other store is probed through the SPI: `TaskStore.get(TaskIds.newId())`, a real read of
      the backend that finds nothing. The SPI gains no `ping`, so a third-party store is covered.
      Boot's own `db` and `redis` indicators still check the connection; this one checks that the
      store can read its tasks (table, key prefix, codec).
    - The probe runs on a virtual thread and is bounded by `clew.tasks.health-timeout` (default
      `2s`). A timeout is DOWN with `error: timeout`. A failure is DOWN with `error` set to the
      exception's simple class name only, never its message, which can hold a JDBC URL or a host.
    - Details: `store` (`memory`, `redis`, `jdbc`, else the store's simple class name). Nothing
      else: no URL, key prefix, table name or count.
13. **Info is Boot's `InfoContributor`, under `info.clew`** (Task 8), when `spring-boot-actuator`
    is present and `management.info.clew.enabled` (Boot's `@ConditionalOnEnabledInfoContributor`)
    is not false.
    - Keys: `protocolVersion` (`ProtocolVersion.CURRENT`); `server` (name and version, as in the
      banner); `tools`, `prompts`, `resources`, `resourceTemplates`, `completions` and `taskTools`
      as counts, never names; `transport` (the `BannerTransport` description, else `none`);
      `auth` (`oauth2` when `ClewOAuth2Properties` is a bean, else `none`); `tasks.store` (as in
      Decision 12).
    - Counts, not names, because `/actuator/info` is often exposed without authentication.
14. **Audit hooks into the observation SPI and Spring Security, nothing else** (Task 8).
    - **Calls.** An `AuditingClewObserver` in autoconfigure publishes an `AuditApplicationEvent`
      through `ApplicationEventPublisher` when a `REQUEST` operation closes. The engine stays
      Spring-free; `ClewOperation` gains `identity()` so the observer knows the caller.
      - Only `tools/call`, `prompts/get` and `resources/read` with a registered target are
        audited. A call naming nothing registered is a protocol error, not an access, and its name
        is client-chosen.
      - The resource target is the registered URI or URI template, never the expanded URI:
        template variables are arguments.
    - **Task state changes.** `ClewObserver` gains `default void taskChanged(TaskTransition
      transition) {}`. The engine calls it only after the store's guard held, so each transition
      is reported once across the cluster, by the node that made it:
      - `working` when a task is created (handoff) and when `tasks/update` resumes it;
      - `input_required` (`awaitInput`), `completed` and `failed` (`settle`, `failAbandoned`);
      - `cancelled` (`tasks/cancel`).
      A claim or takeover is not a state change and is not reported.
    - **Denials.** No clew event type. 7a's `MethodSecurityGate` publishes Spring Security's own
      `AuthorizationDeniedEvent` through the application's `AuthorizationEventPublisher` bean, or
      `SpringAuthorizationEventPublisher` (denials only) when there is none. Boot's
      `AuthorizationAuditListener` already turns that into `AUTHORIZATION_FAILURE`.
      - A list hides handlers and publishes nothing: a list is not an access attempt. So the
        engine's call-time entry check calls a new `HandlerGate.admit(ClewIdentity)` (default:
        `permits`), and only `MethodSecurityGate.admit` and the argument-dependent check in
        `invoke` publish.
      - A handler proxied by `@EnableMethodSecurity` is audited by the proxy, as Spring configures
        it; clew does not publish for checks it leaves to the proxy (7a Decision 3).
    - **Several observers.** `ClewEngineAutoConfiguration` composes every `ClewObserver` bean in
      order with `ClewObserver.composite(List)`, NOOP when there are none. The composite catches a
      `RuntimeException` from any observer, logs it at WARN, and goes on: observation and audit
      never change a response.
15. **Audit event types and data.** Boot convention: uppercase type names.
    - `MCP_TOOL_CALL`, `MCP_PROMPT_GET`, `MCP_RESOURCE_READ` and `MCP_TASK_STATE`.
    - Principal: `ClewIdentity.subject()`, or `anonymousUser` (Spring Security's anonymous name,
      as 7a rebuilds it) when anonymous.
    - Call data: `name`; `outcome` (`success`, `tool_error` or `error`); `code` (the JSON-RPC code)
      when `error`; `issuer` when the identity has one. Never argument values, request IDs,
      tokens or claims.
    - Task data: `task` (the **short** ID, §9.3), `tool`, `state` (the wire name), and `issuer`.
    - Type names and keys are public constants in `ClewAuditEvents`.
16. **Audit is on by default, at no cost when nobody records.**
    - `AuditingClewObserver` is a bean only when `AuditApplicationEvent` is on the classpath, an
      `AuditEventRepository` bean exists, and Boot's `management.auditevents.enabled` is not
      false: the same conditions as Boot's `AuditListener`, so an event is published only when
      it will be stored. clew adds no property.
    - The auto-configuration runs after Boot's `AuditAutoConfiguration` and before
      `ClewEngineAutoConfiguration`.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines. The `native` profiles are not
  part of `-Pci`, and `-Pci` never needs GraalVM.
- Lean, fast and stable: no sleeps in tests, and no new runtime dependency in `clew-engine`.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names, `@Nested` and
  `@DisplayNameGeneration(ReplaceUnderscores.class)`, and no mocks. Hint tests use
  `RuntimeHintsPredicates`.
- Each module covers itself at ≥95% of lines. `clew-native-smoke` is a fixture app like
  `clew-conformance`: `sonar.coverage.exclusions` `**/*`, no deploy, no SBOM.
- `clew-api` changes are additive. Engine public records and constructors gain overloads, not
  breaking changes.
- Sonar: zero issues at the gate (S5778, S1192, S1181, at most 7 parameters).
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi (`~/IdeaProjects/mocapi`) is prior art only, never copied verbatim. Never open
  `~/IdeaProjects/ripcurl`.
- Conformance must still pass on the JVM, and every expected-failures file is unchanged.
- Workflows: least privilege (`contents: read`), actions pinned by SHA, license header.

## Review Focus

1. **A client sends a `tools/call` for an unregistered tool name, or an unknown method, with a
   long random name.** No new meter or tag value appears: `gen_ai.tool.name=none` and
   `mcp.method.name=_OTHER`. Task 2 has `client_chosen_names_never_become_tag_values`.
2. **A task runs and fails with logging at DEBUG.** No log line, MDC value or observation key
   holds the full task ID, only `TaskIds.shortId`. Task 1 has
   `the_full_task_id_never_reaches_mdc_or_the_operation`.
3. **The application puts its own MDC keys (or a tracer's `traceId`) in place before a request.**
   They are still there after the request, and clew's keys are gone. Task 1 has
   `previous_mdc_values_are_restored`.
4. **A native app with an elicitation type and a step result type used only in a handler body.**
   With `@RegisterReflectionForBinding` it works. Without it, the error names the type. Task 3
   has `a_missing_binding_hint_names_the_type` (JVM, simulating the image property). Task 6's
   smoke covers the working path natively.
5. **The Prometheus registry with tool calls that succeed, fail with `-32602` and return
   `isError`.** All three are recorded under one meter name with identical tag keys. Task 2 has
   `every_outcome_has_the_same_tag_keys`, using `SimpleMeterRegistry` plus
   `DefaultMeterObservationHandler`.
6. **A Redis or database that hangs while `/actuator/health` is polled.** The response comes back
   within the timeout, DOWN, and its details name no host, URL or password. Task 8 has
   `a_hung_store_is_down_within_the_timeout` and `a_failure_reports_the_class_not_the_message`.
7. **A tool called with a secret in its arguments, by a signed-in user, with an
   `InMemoryAuditEventRepository`.** One `MCP_TOOL_CALL` is stored with the user's subject, and no
   argument value appears anywhere in the event. Task 8 has
   `a_call_is_audited_without_its_arguments`.
8. **An audit repository that throws on `add`.** The tool's response is unchanged and a WARN is
   logged. Task 8 has `a_failing_observer_never_changes_the_response`.
9. **A caller lists tools and one is hidden by `@PreAuthorize`, then calls it by name.** The list
   records nothing; the call records one `AUTHORIZATION_FAILURE`. Task 8 has
   `a_list_is_not_audited_but_a_refused_call_is`.

---

### Task 1: Observation SPI and MDC in the engine (Decisions 2–4)

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/`: `ClewObserver.java`,
  `ClewOperation.java`, `Observed.java`, `ClewMdc.java`, `package-info.java`.
- Modify:
  - `ClewEngine.java`: a 3-argument constructor and a wrapper in `handleRequest`;
  - `dispatch/MethodHandler.java`: the `observedTarget` default;
  - `tool/ToolHandlers.java` and `prompt/PromptHandlers.java`: implement `observedTarget`;
  - `replay/Round.java`: `Services` gains `observer`, and `step` is wrapped;
  - `task/TaskRunner.java`: `runAndSettle` is wrapped.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java` and
  `ClewMdcTest.java`, with a recording `ClewObserver` (a test class, not a mock).

**Interfaces (produced):**
- `public interface ClewObserver { ClewObserver NOOP; Observed start(ClewOperation operation); }`
- `public final class ClewOperation`:
  - `enum Kind { REQUEST, TASK_ROUND, STEP }`;
  - factories `request(String method, String requestId, String protocolVersion)`,
    `taskRound(String toolName, String shortTaskId)` and `step(String toolName, String stepName)`;
  - setters `target(String registeredName)`, `resourceUri(String)`, `errorType(String)` and
    `outcome(String)`;
  - getters for all of these.
- `public interface Observed extends AutoCloseable { void error(Throwable cause); void close(); }`
  - `close` declares no checked exception.
- `public final class ClewMdc`:
  - constants `METHOD = "mcp.method"`, `REQUEST_ID = "mcp.request.id"`, `TOOL = "mcp.tool"`,
    `EXECUTION_ID = "mcp.execution.id"`, `TASK_ID = "mcp.task.id"`;
  - `static AutoCloseable with(Map<String, String> values)`, which restores each key's previous
    value on close.
- `MethodHandler.observedTarget(JsonNode params)` is a default returning `Optional.empty()`.
  Tools and prompts return the registered name only.
- `ClewEngine(MethodRegistry, JsonNode serverInfo, ClewObserver observer)`; the existing
  constructors pass `NOOP`.
- `Round.Services` gains a fifth component, `ClewObserver observer`, and keeps a 4-argument
  constructor that defaults to `NOOP`.

- [ ] **Step 1: Write the failing tests.** In `ObservationTest`, one `@Nested` class per kind:
  - `a_request_is_observed_once_with_method_and_target`: `tools/call` of the registered `echo`
    gives one operation, kind `REQUEST`, method `tools/call` and target `echo`;
  - `an_unknown_method_is_observed_as_other`;
  - `an_unregistered_tool_has_no_target`;
  - `a_json_rpc_error_sets_error_type_to_its_code`: `"-32602"`;
  - `an_is_error_result_sets_tool_error`;
  - `an_internal_failure_sets_error_type_and_cause`: `"-32603"`, and `error` receives the
    exception;
  - `only_executed_steps_are_observed`: a two-round replay runs step `a` once, and only one
    `STEP` operation is recorded across both rounds;
  - `a_task_round_records_tool_short_id_and_outcome`: outcome `completed`, and the task ID has
    8 characters;
  - `the_full_task_id_never_reaches_mdc_or_the_operation`;
  - `the_request_id_is_sanitised_and_capped`: a 500-character ID with control characters gives
    ≤64 characters with no control characters;
  - `noop_observer_changes_nothing`: the responses are byte-equal with and without an observer.

  In `ClewMdcTest`:
  - `mdc_is_set_while_the_handler_runs`: the handler reads `MDC.get("mcp.tool")` as `echo`;
  - `previous_mdc_values_are_restored`: with `traceId=t1` and `mcp.method=outer` set before, both
    are unchanged afterwards;
  - `mdc_is_restored_when_the_handler_throws`.
- [ ] **Step 2:** Run `./mvnw -pl clew-engine test -Dtest='ObservationTest,ClewMdcTest'`.
  Expected: compile failure, then FAIL.
- [ ] **Step 3: Implement.**
  - `ClewEngine.handleRequest` opens the operation and the MDC before `dispatch` and sets
    `errorType` from the final response.
  - The `tools/call` `isError` check reads `result.path("isError").asBoolean()`.
  - The request ID is passed through `LogSafe.clientString` and cut to 64 characters.
  - `mcp.execution.id` joins the MDC once `Replay.begin` knows the round's execution ID. It is
    not secret: §8.4 sends it downstream.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify`. Expected: PASS, with engine coverage
  ≥95%.
- [ ] **Step 5:** Commit as `feat(engine): observation SPI and MDC keys`.

### Task 2: Micrometer adapter (Decisions 2–3)

**Files:**
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation/`:
  `MicrometerClewObserver.java`, `ClewObservationContext.java`, `ClewObservationConvention.java`,
  `DefaultClewObservationConvention.java`, `ClewObservationAutoConfiguration.java`,
  `package-info.java`.
- Modify:
  - autoconfigure `pom.xml`: `micrometer-observation` as an optional dependency;
    `spring-boot-micrometer-observation` and `micrometer-core` at test scope;
  - `AutoConfiguration.imports`;
  - `ClewEngineAutoConfiguration`: inject `ObjectProvider<ClewObserver>` into the engine and
    `Round.Services`.
- Test: `.../observation/ClewObservationAutoConfigurationTest.java`, with
  `ApplicationContextRunner` and `TestObservationRegistry` from `micrometer-observation-test`.

**Interfaces:**
- Consumes: Task 1's `ClewObserver`, `ClewOperation` and `Observed`.
- Produces:
  - `MicrometerClewObserver(ObservationRegistry, ClewObservationConvention custom)`, where
    `custom` may be null;
  - `ClewObservationContext extends Observation.Context`, which holds the `ClewOperation`;
  - `interface ClewObservationConvention extends ObservationConvention<ClewObservationContext>`.
- `start` creates the observation, starts it, and opens a scope. `Observed.close` closes the
  scope, then stops the observation.

- [ ] **Step 1: Write the failing tests:**
  - `no_registry_means_noop`: without an `ObservationRegistry` bean, the `ClewObserver` is `NOOP`;
  - `a_registry_gives_the_micrometer_observer`;
  - `request_observation_has_otel_names`: `TestObservationRegistryAssert` sees
    `mcp.server.operation`, contextual name `tools/call echo` and low-cardinality
    `mcp.method.name=tools/call`, `gen_ai.tool.name=echo`, `gen_ai.prompt.name=none` and
    `error.type=none`;
  - `client_chosen_names_never_become_tag_values`;
  - `every_outcome_has_the_same_tag_keys`;
  - `task_round_and_step_observations_are_named` (`clew.task.round`, `clew.step`);
  - `a_user_convention_replaces_the_default`.
- [ ] **Step 2:** Run the test. Expected: FAIL.
- [ ] **Step 3: Implement.** The http module's `ContextSnapshot` already carries the observation
  scope onto the request thread; check that no change is needed there.
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`, then
  `CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`. Expected: PASS, with
  conformance unchanged.
- [ ] **Step 5:** Commit as `feat: Micrometer observations for requests, task rounds and steps`.

### Task 3: AOT hints for handlers and clew's own types (Decisions 1, 5–8)

**Files:**
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/aot/`:
  `ClewHandlerAotProcessor.java` (a `BeanRegistrationAotProcessor`), `ClewRuntimeHints.java` (a
  `RuntimeHintsRegistrar`) and `package-info.java`.
- Create `src/main/resources/META-INF/spring/aot.factories` in autoconfigure.
- Modify:
  - `ClewHandlerScanner.java`: extract the handler-method detection into package-private
    `static List<Method> handlerMethods(Class<?>)` so the processor reuses it;
  - `engine/handler/Nullability.java`: `public static final List<String> KNOWN_ANNOTATIONS`;
  - `engine/replay/ElicitationShapes.java`, `engine/replay/Round.java` (step decode) and
    `HandlerContext`: the native-only error of Decision 6, through a new
    `engine/handler/NativeImage.java` with `static boolean inImage()` and
    `static IllegalStateException missingBinding(Type type, Exception cause)`;
  - `PlaceholderPromptTemplates`: add the native advice to the missing-resource message.
- Test: `.../aot/ClewHandlerAotProcessorTest.java`, `.../aot/ClewRuntimeHintsTest.java` and
  `engine/handler/NativeImageTest.java`.

**Interfaces:**
- Produces: `ClewHandlerAotProcessor`, which contributes the following for each bean whose user
  class has handler methods:
  - `ExecutableMode.INVOKE` on each handler method;
  - `BindingReflectionHintsRegistrar` on each generic parameter type, except `ClewContext`,
    `StepKey` and header-bound `String`s;
  - the same on the return type, unwrapping `Optional` and `CompletionStage` as the result
    mapper does;
  - a resource hint for `@ClewTool(inputSchema)`.

- [ ] **Step 1: Write the failing tests:**
  - `handler_methods_get_invoke_hints`, covering a tool, a prompt, a resource, a resource
    template and a completion handler;
  - `parameter_and_return_types_get_binding_hints`: a nested record, a `List<Record>` and an
    `Optional<Record>`;
  - `input_schema_files_get_resource_hints`;
  - `a_bean_with_no_handlers_contributes_nothing`, so the processor returns null;
  - `every_model_type_has_binding_hints`: the test lists `org.jwcarman.clew.model` itself and
    asserts each type;
  - `present_nullable_annotations_are_registered`;
  - `prompts_pattern_is_registered`;
  - `a_missing_binding_hint_names_the_type`, which sets and clears
    `org.graalvm.nativeimage.imagecode` in a `try/finally`;
  - `off_image_errors_are_unchanged`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.** Also grep the engine's `valueToTree`, `treeToValue`, `convertValue`
  and `readValue` sites (HandlerFailures, DiscoverHandler, TaskResults, Round, Replay, TaskRunner,
  ToolResultMapper and others). Add a binding hint for each clew-owned target type that is not
  in the model package, and one assertion per type. This covers the mocapi lesson 3 category:
  `TokenPayload`, `JournalEntry` and `TaskJson` if any of them is bound rather than tree-built.
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`. Expected: PASS.
- [ ] **Step 5:** Amend design §7 "Build-time schemas" and §13 per Decision 1. Commit as
  `feat(aot): runtime hints for handlers, model types and templates`.

### Task 4: Module-owned hints and the carried-over native checks

**Files:**
- Create the following, each with `META-INF/spring/aot.factories`:
  - `clew-task-jdbc/src/main/java/org/jwcarman/clew/task/jdbc/JdbcTaskStoreRuntimeHints.java`:
    resources `org/jwcarman/clew/task/jdbc/*` and `META-INF/migratory.properties`;
  - `clew-oauth2/src/main/java/org/jwcarman/clew/oauth2/ClewOAuth2RuntimeHints.java`;
  - a registrar in `clew-http` or `clew-task-redis` only if Task 6's native run shows a gap.
- Tests: `JdbcTaskStoreRuntimeHintsTest`, `ClewOAuth2RuntimeHintsTest`, and one test per
  registrar added later.

- [ ] Write the failing hint tests, then implement:
  - `changelog_and_schema_scripts_are_resources`, which asserts `clew-task.changelog.yaml` and
    every `schema-*.sql`;
  - `migratory_descriptor_is_a_resource`;
  - the M7 items: hints for the `ClewOAuth2Settings` binding, `AudienceCheckingJwtDecoder`, the
    resource-metadata customizer and `ClewIdentity` claim normalization, each asserted, or
    recorded in the task report as "needs no hint" with the reason.
- [ ] Each carried-over check is a line in the task report, verified in Task 6's native run:
  - [ ] the elicitation and step types of Decision 6 (M3);
  - [ ] the prompt-template `load` in native (M6);
  - [ ] the `Nullability` `Class.forName` (6b);
  - [ ] the OAuth2 runtime hints, with KeycloakIT staying JVM-only (M7);
  - [ ] each of the mocapi §7 categories:
    - `@ClewTool(inputSchema)` files;
    - template files;
    - the Liquibase changelog and SQL;
    - `requestState` and the journal;
    - task JSON;
    - elicit and step types;
  - [ ] the `System.setOut` guard and the `FileDescriptor.out` capture under native-image (M8);
  - [ ] the 6c, 7a and M8 native carry-overs (filled in at preflight), which are expected to
    include:
    - the networknt validator's meta-schema resources;
    - victools' Jakarta and Swagger modules under AOT;
    - method-security proxies on handler beans.
- [ ] Run `./mvnw -Pci -pl clew-task-jdbc,clew-oauth2 -am verify` and commit as
  `feat(aot): store and OAuth2 runtime hints`.

### Task 5: Native conformance (Decision 9)

**Files:**
- Modify:
  - root `pom.xml` `pluginManagement`: `native-maven-plugin` 1.1.21;
  - `clew-conformance/pom.xml`: a `native` profile with `spring-boot-maven-plugin` `process-aot`
    and `native-maven-plugin` `compile-no-fork`, `imageName` `clew-conformance`;
  - `clew-conformance/run-conformance.sh`: when `CLEW_CONFORMANCE_BINARY` is set, it skips the
    jar build and starts that binary with the same arguments.
- Create `.github/workflows/native.yml` with the `native-conformance` job.

- [ ] Build locally:
  - run `native-image --version` (Decision 11);
  - run `./mvnw -Pnative -pl clew-conformance -am package -DskipTests`; expected:
    `clew-conformance/target/clew-conformance` exists;
  - record the build time and binary size in the task report.
- [ ] Run `CLEW_CONFORMANCE_BINARY=clew-conformance/target/clew-conformance CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`.
  Expected: the same pass and fail counts as the JVM run, with no new expected failures.
  - Every native failure is fixed with a hint in Task 3 or 4's registrars. It is never written
    to expected-failures, and never fixed with a library-internal hint (Decision 5).
- [ ] Write the workflow: `on: push: main` and `workflow_dispatch`, `permissions: contents: read`,
  setup-graalvm and setup-node, then the script with `CLEW_CONFORMANCE_BINARY`. On failure,
  upload the app log as an artifact.
- [ ] Confirm `./mvnw -Pci clean verify` neither runs AOT nor needs GraalVM. Commit as
  `build: native conformance image and workflow`.

### Task 6: `clew-native-smoke`: tasks, elicitation, templates, OAuth2 and stores (Decisions 6, 7, 10)

**Files:**
- Create `clew-native-smoke/` (an unpublished app module, listed after `clew-conformance` in the
  root `<modules>`).
  - `pom.xml`: starter, `clew-oauth2`, `clew-task-jdbc` plus H2, `clew-task-redis`; a `native`
    profile whose `process-aot` `<profiles>` is `${native.store}` (default `memory`).
  - `src/main/java/org/jwcarman/clew/smoke/`:
    - `SmokeApp.java`;
    - `SmokeTools.java`: a `@ClewTask` tool with two steps, the second returning a `Receipt`
      record named only in the body; and a tool that elicits an `Answer` record named only in
      the body;
    - `SmokePrompts.java`: a prompt that `load`s `prompts/greeting.txt`;
    - `SmokeBindings.java`: `@RegisterReflectionForBinding({Receipt.class, Answer.class})`.
  - `src/main/resources/`: `application.properties` (OAuth2 with
    `public-key-location: ${CLEW_SMOKE_PUBLIC_KEY}`), `application-jdbc.properties`,
    `application-redis.properties` and `prompts/greeting.txt`.
  - `src/test/java/org/jwcarman/clew/smoke/`:
    - `SmokeScenarios.java`: plain JDK `HttpClient` checks against a base URL and a token
      signer;
    - `JvmSmokeIT.java`: `@SpringBootTest(RANDOM_PORT)`, which generates the key pair with Nimbus
      and uses `@DynamicPropertySource`;
    - `NativeSmokeIT.java`: `@EnabledIfSystemProperty(named = "clew.smoke.url", matches = ".+")`,
      which reads the private key path from `clew.smoke.private-key`.
  - `native-smoke.sh`: generates the key pair with openssl, starts the binary on port 8092 with
    `server.address=127.0.0.1`, waits until it is ready, then runs failsafe `-Dit.test=NativeSmokeIT`.
- Modify `native.yml`: the `native-smoke` matrix `store: [memory, jdbc, redis]`, with a `redis`
  service container for the redis leg.

**Interfaces:** `SmokeScenarios(URI mcp, Function<String, String> bearerFor)`. Each scenario
method below is called by both ITs.

- [ ] **Step 1: Write the scenarios:**
  - `unauthenticated_calls_get_401_with_resource_metadata`;
  - `a_task_with_steps_completes`: `tools/call` returns a task; poll `tasks/get` until
    `completed`, within 10 s at most and polled every 100 ms; the result holds the `Receipt`
    fields;
  - `an_elicitation_round_trips`: input-required, then a retry with `requestState` and the
    answer, then a result echoing `Answer`;
  - `a_template_prompt_renders`: `prompts/get` text equals the rendered `greeting.txt`;
  - `tools_list_has_generated_schemas`: the task tool's `inputSchema.properties` are non-empty.
- [ ] **Step 2:** Run `./mvnw -Pci -pl clew-native-smoke -am verify`. Expected: `JvmSmokeIT`
  passes on the in-memory store, and `NativeSmokeIT` is skipped.
- [ ] **Step 3:** Build and run natively, for each of `memory` and `jdbc` (and `redis` if Docker
  is running): run `./mvnw -Pnative -Dnative.store=<s> -pl clew-native-smoke -am package -DskipTests`,
  then `clew-native-smoke/native-smoke.sh`. Expected: PASS.
  - Fix each gap with a hint in the owning module's registrar and a hint test (Task 4's file
    list grows).
  - Record every gap in the task report.
- [ ] **Step 4:** Commit as `test: native smoke app for tasks, elicitation, OAuth2 and stores`.

### Task 7: Profiling-pass carry-overs (M5, tasks review, mocapi §13)

**Files:**
- `clew-engine/.../task/TaskJson.java`;
- `clew-task-jdbc/.../JdbcTaskStore.java`;
- `clew-task-multinode/src/test/java/org/jwcarman/clew/task/multinode/MultiNodeIT.java`;
- create `clew-benchmarks/soak.sh` and `docs/notes/performance-history.md`.

- [ ] `TaskJson` skips the deep copy when the tree holds no float nodes. Test:
  `a_float_free_tree_is_written_without_copying` (returns the same instance), and
  `nan_and_infinity_round_trip_as_strings` (the M5 hygiene item).
- [ ] `JdbcTaskStore.get` reads without `REQUIRES_NEW`, using a read-only `TransactionTemplate`
  or plain autocommit. The TCK stays green on H2, PostgreSQL, MySQL and MariaDB.
- [ ] `MultiNodeIT`:
  - replace the wall-clock assertion with an awaited state check;
  - add `a_zombie_writer_cannot_overwrite_the_new_holder`;
  - add `fail_policy_fails_the_task_on_takeover_across_nodes`.
- [ ] `soak.sh`: a fixed-duration `tools/call` load against the conformance app (JVM or native
  binary) using `curl` in parallel. It appends to the history file the date, JDK build, GC,
  heap, requests per second and p50/p99.
  - Run it once on the JVM and once on native, and record both runs.
- [ ] Run `./mvnw -Pci -pl clew-engine,clew-task-jdbc,clew-task-multinode -am verify`, and
  commit as `perf: profiling-pass carry-overs`.

### Task 8: Health, info and audit (Decisions 12–16)

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/`: `TaskTransition.java`,
  `CompositeClewObserver.java` (package-private).
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/actuate/`:
  `ClewTaskStoreHealthIndicator.java`, `ClewInfoContributor.java`, `ClewAuditEvents.java`,
  `AuditingClewObserver.java`, `ClewActuatorAutoConfiguration.java`, `package-info.java`.
- Modify:
  - `ClewObserver.java`: the `taskChanged` default and
    `static ClewObserver composite(List<ClewObserver>)`;
  - `ClewOperation.java`: `identity(ClewIdentity)` setter and getter, set from the
    `RequestContext` in `ClewEngine.handleRequest`;
  - `resource/ResourceHandlers.java`: `observedTarget` returns the registered URI or template;
  - `tool/ToolHandlers.java` (handoff), `task/TaskRunner.java` (resume, awaitInput, settle,
    failAbandoned) and `task/wire/TaskHandlers.java` (cancel): call `taskChanged` after the
    store's guard held;
  - `access/HandlerGate.java` (7a): `default boolean admit(ClewIdentity caller)`; the four entry
    checks in `ToolHandlers`, `PromptHandlers`, `ResourceHandlers` and `CompletionHandlers` call
    `admit`, and lists keep calling `permits`;
  - `autoconfigure/security/MethodSecurityGate.java` and `MethodSecurityHandlerAccess.java`:
    publish denials (Decision 14);
  - `ClewEngineAutoConfiguration`: compose `ObjectProvider<ClewObserver>.orderedStream()`;
  - `ClewProperties.Tasks`: `@DefaultValue("2s") Duration healthTimeout`, positive;
  - autoconfigure `pom.xml`: `spring-boot-health` and `spring-boot-actuator` optional,
    `spring-boot-actuator-autoconfigure` at test scope; `AutoConfiguration.imports`.
- Test: `engine/observe/CompositeClewObserverTest.java`, `engine/observe/TaskTransitionTest.java`,
  and in `.../autoconfigure/actuate/`: `ClewTaskStoreHealthIndicatorTest.java`,
  `ClewInfoContributorTest.java`, `AuditingClewObserverTest.java`,
  `ClewActuatorAutoConfigurationTest.java`; `.../security/MethodSecurityAuditTest.java`.

**Interfaces:**
- Consumes: Task 1's `ClewObserver`, `ClewOperation` and `Observed`; 7a's `HandlerGate`,
  `MethodSecurityGate` and `MethodSecurityHandlerAccess`; `BannerTransport`; the registries.
- Produces:
  - `public record TaskTransition(String toolName, String shortTaskId, ClewIdentity owner,
    TaskState state)`; the compact constructor rejects a task ID longer than 8 characters;
  - `default void ClewObserver.taskChanged(TaskTransition transition)`, a no-op;
  - `static ClewObserver ClewObserver.composite(List<ClewObserver> observers)`: NOOP for an empty
    list, the observer itself for one;
  - `ClewOperation.identity()`, never null (anonymous by default);
  - `default boolean HandlerGate.admit(ClewIdentity caller)`;
  - `ClewTaskStoreHealthIndicator(TaskStore store, Duration timeout)`;
  - `ClewInfoContributor(...)` over the registries, `BannerTransport`, `ClewHandlerScanner.Identity`
    and the store;
  - `ClewAuditEvents`: `TOOL_CALL = "MCP_TOOL_CALL"`, `PROMPT_GET = "MCP_PROMPT_GET"`,
    `RESOURCE_READ = "MCP_RESOURCE_READ"`, `TASK_STATE = "MCP_TASK_STATE"`, and the data keys
    `NAME`, `OUTCOME`, `CODE`, `ISSUER`, `TASK`, `TOOL`, `STATE`;
  - `AuditingClewObserver(ApplicationEventPublisher publisher)`.

- [ ] **Step 1: Write the failing engine tests**, with Task 1's recording observer:
  - `CompositeClewObserverTest`: `empty_is_noop`; `one_is_itself`;
    `starts_in_order_and_closes_in_reverse`; `a_failing_observer_never_changes_the_response`
    (one observer throws from `start`, `close` and `taskChanged`; the other still sees all three,
    and the engine's response is byte-equal to the NOOP run).
  - `TaskTransitionTest`: `a_task_reports_each_state_once`: a two-step task that elicits once
    reports `working`, `input_required`, `working` (resume), `completed`, in that order;
    `cancel_reports_cancelled`; `an_abandoned_task_reports_failed`;
    `a_takeover_claim_reports_nothing`; `a_refused_guard_reports_nothing` (a second `tasks/cancel`
    of the same task); `the_transition_holds_the_short_id`.
  - `request_operation_carries_the_identity` and `resource_target_is_the_template_not_the_uri`
    in `ObservationTest`.
- [ ] **Step 2:** Run `./mvnw -pl clew-engine test -Dtest='CompositeClewObserverTest,TaskTransitionTest,ObservationTest'`.
  Expected: compile failure, then FAIL.
- [ ] **Step 3: Implement the engine part.** The composite catches `RuntimeException` per
  observer and logs at WARN with the observer's class name. `TaskRunner` and `ToolHandlers` reach
  the observer through `Round.Services.observer()`; `TaskHandlers` gains a constructor overload
  that takes it, the existing one passing `NOOP`.
- [ ] **Step 4: Write the failing autoconfigure tests**, with `ApplicationContextRunner` and an
  `InMemoryAuditEventRepository`:
  - `ClewTaskStoreHealthIndicatorTest`: `memory_is_up_without_a_call` (a counting fake store);
    `a_reachable_store_is_up_with_its_name`; `a_hung_store_is_down_within_the_timeout` (a fake
    whose `get` blocks on a latch; timeout `50ms`; the test releases the latch in `finally`);
    `a_failure_reports_the_class_not_the_message` (the fake throws with
    `"jdbc:postgresql://secret"`; the details hold `IllegalStateException` and no `secret`).
  - `ClewInfoContributorTest`: `info_has_counts_not_names`; `transport_and_auth_are_reported`;
    `no_transport_is_none`.
  - `AuditingClewObserverTest`: `a_call_is_audited_without_its_arguments` (a tool called with
    `{"password":"hunter2"}`: one `MCP_TOOL_CALL`, principal the subject, data `name`, `outcome
    success`, `issuer`, and `hunter2` absent from `event.toString()`);
    `a_tool_error_is_outcome_tool_error`;
    `a_json_rpc_error_records_its_code`; `prompts_and_resources_have_their_own_types`;
    `an_unregistered_name_is_not_audited`; `anonymous_is_anonymous_user`;
    `task_transitions_are_audited_with_the_short_id`.
  - `ClewActuatorAutoConfigurationTest`: `no_repository_means_no_audit_observer`;
    `boots_auditevents_property_turns_it_off`; `without_actuator_nothing_is_registered`
    (`FilteredClassLoader` over `AuditApplicationEvent`, `HealthIndicator` and `InfoContributor`);
    `boots_health_and_info_switches_are_honoured`; `the_micrometer_and_audit_observers_compose`.
  - `MethodSecurityAuditTest` (7a's context plus `AuditAutoConfiguration`):
    `a_list_is_not_audited_but_a_refused_call_is` (one `AUTHORIZATION_FAILURE`);
    `an_argument_dependent_denial_is_audited_once`; `an_application_publisher_is_used`.
- [ ] **Step 5:** Run `./mvnw -pl clew-spring-boot-autoconfigure test -Dtest='Clew*Test,AuditingClewObserverTest,MethodSecurityAuditTest'`.
  Expected: FAIL.
- [ ] **Step 6: Implement the autoconfigure part.** The health probe uses
  `Executors.newVirtualThreadPerTaskExecutor()` per check and `Future.get(timeout)`, cancelling
  the future on timeout. `MethodSecurityGate` replaces `verify` with `authorize` plus
  `AuthorizationEventPublisher.publishAuthorizationEvent`, then throws
  `AuthorizationDeniedException`, as Spring's `AuthorizationManagerBeforeMethodInterceptor` does.
- [ ] **Step 7:** Run `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure -am verify` and the
  JVM conformance on port 8091. Expected: PASS, coverage ≥95%, conformance unchanged.
- [ ] **Step 8:** Commit as `feat(actuate): task store health, info contributor and audit events`.

### Task 9: Docs and gate

- [ ] Docs:
  - README: "Observability" (names, keys, MDC, how to customise the convention), "Health, info
    and audit" (the contributor names, Boot's switches, the event types and data, that denials
    are Boot's `AUTHORIZATION_FAILURE`, adding `clewTaskStore` to a readiness group on purpose
    only) and "Native image" (the profile, `@RegisterReflectionForBinding` for body-only types,
    template hints beyond `prompts/**`);
  - `llms.txt`;
  - CHANGELOG (Added only, present tense);
  - design §7, §12 and §13 per Decisions 1–3, and §12 per Decisions 12–16;
  - roadmap row 9: say JMH was delivered in 6b, and mark the row done once merged;
  - `docs/notes/native-spike.md`: a "Superseded by M9" line.

  Commit as `docs: native and observability`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree, with 0 noise lines;
  - javadoc with 0 warnings;
  - JVM conformance on port 8091;
  - native:
    - if `native-image --version` works locally: the native conformance and the
      `memory`/`jdbc` native smoke;
    - always: dispatch `native.yml` on the draft PR's branch, with all four jobs green;
  - coverage ≥95% in every module;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - Sonar showing 0 issues on the draft PR;
  - merge to main and push.
