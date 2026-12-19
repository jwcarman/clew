# Native and Observability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** clew runs as a GraalVM native image with every feature working, over Streamable HTTP and
over stdio, with the MCP conformance suite, an HTTP smoke test and the stdio subprocess tests
proving it in CI; and each request, task round and step is visible as a Micrometer observation
with MDC keys in the logs.

**Architecture:**
- **Observability.** `clew-engine` gets a three-type observation SPI (`ClewObserver`,
  `ClewOperation`, `Observed`) and sets MDC itself through slf4j, which it already uses.
  `clew-spring-boot-autoconfigure` adapts the SPI to Spring Boot's `ObservationRegistry`, with
  a replaceable `ObservationConvention`. The engine gains no Micrometer dependency.
- **Native.** This is the one nativization pass (James, 2026-12-18).
  - Spring AOT contributions: a `BeanRegistrationAotProcessor` for handler beans, and
    `RuntimeHintsRegistrar`s.
  - Schemas are still generated at startup; the hints make that work in native (Decision 1).
  - Three `native` Maven profiles, outside `-Pci`, build the conformance app, a new unpublished
    `clew-native-smoke` app (HTTP) and the `clew-stdio-it` app (stdio, Decisions 17–18).
  - `.github/workflows/native.yml` runs them on pushes to main and on dispatch.
- **Operations.** Boot's own Actuator types: a `HealthIndicator` for the task store, an
  `InfoContributor`, and `AuditApplicationEvent`s published by a second `ClewObserver`. Denials
  are already published by 7a through Spring Security's own events (Decisions 12–16).
- The JMH part of roadmap row 9 is done (6b: `clew-benchmarks`, `benchmarks.yml`) and is not in
  this plan.

**Tech Stack:** Java 25, Spring Boot 4.2.1 (Spring Framework 7.1 AOT, `spring-boot-micrometer-observation`),
Spring Security 7.2.1 (its `SecurityHintsRegistrar`s), Micrometer Observation, slf4j MDC, GraalVM
Liberica NIK 25.0.5.1, `native-maven-plugin` 1.1.21, `graalvm/setup-graalvm` in CI.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §12 (observability), §13 (native), §7
  "Build-time schemas" (amended by Decision 1), §8.4 (execution ID), §9.3 (short task IDs),
  §10a (stdio, decisions 1–2), §11 "Method security (M7a)" (decisions 3, 6, 8 and 9).
- `docs/notes/native-spike.md`: the spike needed no library-internal hints.
- Roadmap row 9.
- Carry-overs, each placed in a task below:
  - `2026-12-18-clew-m3-carryovers.md` "For milestone 9";
  - `2026-12-18-clew-m5-carryovers.md` "Performance";
  - `2026-12-18-clew-m6-carryovers.md` "Native";
  - `2026-12-18-clew-m7-carryovers.md` "To M9";
  - `2026-12-18-clew-polish-carryovers.md` "To M9";
  - `2026-12-18-mocapi-sweep.md` §7 and §13;
  - the deferred multi-node items in `2026-12-18-clew-tasks-review.md` and
    `2026-12-18-clew-tasks-hardening.md`;
  - M8's `System.setOut` line in `2026-12-18-clew-m8-stdio.md`;
  - `2026-12-19-clew-schemas-and-forms-carryovers.md` "To M9" (6c);
  - `2026-12-19-clew-method-security-carryovers.md` "To M9" (7a), plus rulings on its "Later" and
    "Deferred" items (see "Not in M9");
  - `2026-12-19-clew-m8-carryovers.md` "To M9" (M8);
  - `2026-12-19-clew-examples.md` Decision 9, the native note (ruled in Decision 18).

## Decisions (made 2026-12-19 while James was away unless credited; each says why)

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
   - (updated 2026-12-19) This answers 6c's open question too: the Jakarta and Swagger annotation
     modules are made to work with hints for their marker classes (Task 3), not by precomputing.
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
   - Over stdio the request thread is the transport's `clew-request-N` virtual thread; the same
     wrapper in `ClewEngine.handleRequest` covers it.
5. **Hint ownership.** (updated 2026-12-19)
   - Modules that already depend on Spring own their hints through `META-INF/spring/aot.factories`:
     `clew-http`, `clew-oauth2`, `clew-task-jdbc` and `clew-task-redis`.
   - The Spring-free modules (`clew-model`, `clew-api`, `clew-engine`, `clew-stdio`) get theirs
     from `ClewRuntimeHints` in autoconfigure. It scans `org.jwcarman.clew.model` with
     `ClassPathScanningCandidateComponentProvider`, default filters off (mocapi lesson 2), so a
     new model type needs no curation.
   - Method security reuses Spring Security's own `PrePostAuthorizeHintsRegistrar` (a
     `SecurityHintsRegistrar` bean that Spring's `SecurityHintsAotProcessor` runs). Spring
     declares it only under `@EnableMethodSecurity`, which clew does not require (7a Decision 3),
     so `ClewMethodSecurityAutoConfiguration` declares it when it is missing (Task 4).
   - No hints for library internals (§13). A gap found in methodical, Specular, victools,
     migratory, networknt or Spring Security becomes an upstream issue, not a clew hint.
6. **Types a handler names only in its body** (`ctx.elicit(..., Answer.class)`, `ctx.step(...,
   Result.class, ...)`) are covered by Spring's own `@RegisterReflectionForBinding`, as §13
   already documents. There is no clew annotation and no bytecode scan.
   - In a native image (`System.getProperty("org.graalvm.nativeimage.imagecode") != null`), a
     Jackson `InvalidDefinitionException` for such a type, or an elicitation shape with no
     properties, is rethrown. The new exception names the type and says to add
     `@RegisterReflectionForBinding(<Type>.class)`.
   - (updated 2026-12-19) 6c's `ElicitationShape` also reads `getRecordComponents`,
     `getDeclaredConstructors`, constructor-parameter annotations and `getEnumConstants`. The
     binding hints are expected to cover all four; Task 6's `Answer` record (an enum component,
     a `@ClewParam` component and a `@Size` component) proves it. If they do not, stop and ask
     James: it would change this decision.
7. **Prompt templates.** `ClewRuntimeHints` registers the conventional pattern `prompts/**`, as
   Spring Boot does for Thymeleaf's `templates/**`. Other paths need the application's own
   `RuntimeHintsRegistrar`, which the README shows. In native, `load`'s "missing" message adds
   that advice.
8. **`Nullability`.** The known `@Nullable` names become a public constant,
   `Nullability.KNOWN_ANNOTATIONS`, which `ClewRuntimeHints` registers with
   `registerTypeIfPresent`. Only annotations visible to clew's own class loader count, as on the
   JVM today; a native image has one loader anyway. (updated 2026-12-19) The same treatment
   applies to the other class names clew probes with `Class.forName`: `AnnotationModules`'
   Jakarta and Swagger markers (6c) and `MethodSecurityHandlerAccess.ROLES_ALLOWED` (7a).
9. **Native CI** is `.github/workflows/native.yml`, on `push` to main and `workflow_dispatch`
   only. (updated 2026-12-19)
   - It is not on pull requests (§13): each image takes about 5–8 minutes on a shared runner.
   - It uses `graalvm/setup-graalvm` (pinned by SHA) with `distribution: liberica` and
     `java-version: '25'`, the same NIK as the spike (25.0.5.1).
   - Jobs:
     - `native-conformance`: the conformance image and the full JVM suite list run against it;
     - `native-smoke`: a matrix over `memory`, `jdbc` and `redis`;
     - `native-stdio`: the `clew-stdio-it` image and `StdioProcessIT` run against it.
   - Each job has `timeout-minutes: 45`, and the workflow has
     `concurrency: native, cancel-in-progress: true`.
   - The gate runs it on the draft PR by dispatch: five legs in all.
10. **AOT freezes conditions**, so store choice, OAuth2 and the transport are fixed at build
    time. (updated 2026-12-19)
    - `clew-native-smoke` is always secured with `clew-oauth2` and Spring method security.
    - It selects its store with a Spring profile passed to `process-aot` (`-Dnative.store=jdbc`
      sets `<profiles>`), and each store is a separate image.
    - The OAuth2 setup uses a static public key (M7 carry-over). The test generates the key pair
      at run time, so no private key is committed. KeycloakIT stays JVM-only.
    - It also has the stdio starter, so it is the "both modules" binary of M8: it serves HTTP
      only and logs the guard's one INFO line, as on the JVM.
    - `clew.stdio.enabled` and `spring.main.web-application-type` are build-time in a native
      image, like every property a condition reads under Spring AOT. `StdioOutputGuard` still
      reads `clew.stdio.enabled` at run time, so setting it to `false` on a stdio binary turns
      the guard off and leaves the transport on. The README says so; clew adds no code for it
      (a misconfiguration the first client message exposes, and Spring's own rule).
11. **Local native.** Liberica NIK 25.0.5.1 is installed via mise on James's machine
    (`native-image --version` prints `native-image 25.0.5.1`), not via SDKMAN.
    - Check with `native-image --version` before any native step.
    - If it is missing, use `mise install java@liberica-nik-openjdk25-25.0.5.1+1`, or skip local
      native and rely on dispatching `native.yml` on the draft PR.
12. **Health is Boot's `HealthIndicator`, contributor `clewTaskStore`** (Task 9).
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
    - (updated 2026-12-19) **stdio.** The indicator and the info contributor (Decision 13) are
      registered whatever the transport: they need Actuator, not a web server. A stdio app has no
      HTTP endpoint, so it reads them over JMX if it enables Boot's JMX exposure; that choice is
      Boot's and the application's. There is no indicator for the stdio transport itself: a
      process that answers is up, and a process whose standard input ended has exited.
13. **Info is Boot's `InfoContributor`, under `info.clew`** (Task 9), when `spring-boot-actuator`
    is present and `management.info.clew.enabled` (Boot's `@ConditionalOnEnabledInfoContributor`)
    is not false.
    - Keys: `protocolVersion` (`ProtocolVersion.CURRENT`); `server` (name and version, as in the
      banner); `tools`, `prompts`, `resources`, `resourceTemplates`, `completions` and `taskTools`
      as counts, never names; `transport` (the `BannerTransport` description: `Streamable HTTP at
      /mcp`, `stdio`, or `engine only`, as `ClewEngineAutoConfiguration` defaults it); `auth`
      (`oauth2` when `ClewOAuth2Properties` is a bean, else `none`); `tasks.store` (as in
      Decision 12). (updated 2026-12-19: the transport values are now the three real ones.)
    - Counts, not names, because `/actuator/info` is often exposed without authentication.
14. **Audit hooks into the observation SPI; denials are already Spring Security's** (Task 9).
    (updated 2026-12-19)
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
    - **Denials: nothing to build.** 7a already does what this decision once planned:
      - `HandlerGate.admits(ClewIdentity)` is the call-time check and `permits` the list check;
        only a refused call is reported, never a hidden list entry;
      - `Callers.refused` publishes Spring Security's `AuthorizationDeniedEvent` through the
        application's `AuthorizationEventPublisher` bean, and publishes nothing when there is
        none, exactly as Spring's own method-security interceptors do;
      - `MethodSecurityHandlerAccessTest` proves it
        (`a_refused_call_is_published_and_a_hidden_list_entry_is_not`,
        `without_a_publisher_bean_nothing_is_published`).

      Boot's `AuthorizationAuditListener` turns the event into `AUTHORIZATION_FAILURE`. The README
      tells users to declare a `SpringAuthorizationEventPublisher` bean to get it, as Spring
      Security's docs do. M9 changes no 7a class.
    - **Several observers.** `ClewEngineAutoConfiguration` composes every `ClewObserver` bean in
      order with `ClewObserver.composite(List)`, NOOP when there are none. The composite catches a
      `RuntimeException` from any observer, logs it at WARN, and goes on: observation and audit
      never change a response.
15. **Audit event types and data.** Boot convention: uppercase type names.
    - `MCP_TOOL_CALL`, `MCP_PROMPT_GET`, `MCP_RESOURCE_READ` and `MCP_TASK_STATE`.
    - Principal: `ClewIdentity.subject()`, or `anonymousUser` (Spring Security's anonymous name,
      as 7a's `IdentityAuthentications` rebuilds it) when anonymous; every stdio call is
      anonymous (§10a decision 4).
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
17. **stdio is native-capable** (James, 2026-12-19). (new 2026-12-19)
    - MCP clients launch servers as commands, so a native stdio binary is a main use case:
      startup time matters most there.
    - M9 builds one in CI and runs the stdio subprocess tests against it: `StdioOutputGuard`
      running from `spring.factories`, `spring.main.web-application-type=none` from the guard's
      default, logs on standard error only, and exit 0 when standard input ends (Task 7).
18. **The native stdio binary is `clew-stdio-it`'s app; the examples stay JVM-only.**
    (new 2026-12-19)
    - `clew-stdio-it` holds the tests M8 named (`StdioProcessIT`) and the tools they need
      (`block`, `chatty`, `countdown`). `examples/stdio` has none of them, so building it as
      well would add an image (5–8 minutes) and prove nothing new.
    - `StdioTestApp` moves from `src/test` to `src/main` so `process-aot` can see it; the module
      stays unpublished.
    - `clew-stdio-it` gains `spring-boot-starter-webmvc` at runtime scope, so the app is a stdio
      app only because of the guard's `web-application-type=none` default. Without it, no web
      stack would be present and the default would go untested.
    - 8a Decision 9 suggested the examples could replace `clew-native-smoke`. They cannot cheaply:
      their tests start their backing services as Testcontainers beans inside the Spring context
      (`SecuredExampleIT`'s `KeycloakContainer`, `RedisTasksIT`'s `RedisContainer`). Testcontainers
      does not run inside a native image, so each example would need a second, URL-driven test
      set, and the secured one a Keycloak service in `native.yml`. `clew-native-smoke` covers the
      same paths with a static key in one module. Native examples can follow after 1.0.
19. **No encoded-bytes cache for guarded lists** (7a Decision 9's deferral). (new 2026-12-19)
    - 7a measured about 0.4 µs per gated entry. A list is asked for once per client session, not
      per call, so a 200-tool guarded list costs about 80 µs. The cache needs a transport seam
      for pre-encoded results in both transports.
    - Task 8 measures 200 guarded tools to confirm it. If one list costs more than 1 ms, stop
      and ask James; otherwise record the numbers and close the item.

## Not in M9 (updated 2026-12-19)

Rulings on the 7a carry-overs outside "To M9". None is native or observability work.
- **To 9b (the simplification review), as code-shape questions:**
  - M2, one home for the task-tool rule (moves code out of the engine and deletes
    `HandlerGate.argumentDependent()`);
  - M5, one bad expression fails a whole list: it fails closed, and a missing `@bean` already
    fails loudly on the first list, so per the agent rule it guards only a misconfiguration;
  - M7, inheritable thread-locals on stdio: documented as unsupported; 9b decides whether
    `.inheritInheritableThreadLocals(false)` is worth a line;
  - refusing `MODE_GLOBAL` at startup instead of documenting it;
  - ledger minors T1, T2, T4 M4 and T4 M6.
- **After 1.0:** `@AuthorizeReturnObject` through `AuthorizationProxyFactory` (a feature;
  startup fails with the fix named today).
- **Closed, no action:** the AOP Alliance bridge (dropped, methodical#35) and M8 (the double gate
  evaluation on `resources/read`, accepted).
- **Into M9 after all:** T5 (benchmark like-with-like), in Task 8, because Task 8 edits the same
  benchmark.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines. The `native` profiles are not
  part of `-Pci`, and `-Pci` never needs GraalVM.
- Lean, fast and stable: no sleeps in tests, and no new runtime dependency in `clew-engine`.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names, `@Nested` and
  `@DisplayNameGeneration(ReplaceUnderscores.class)`, and no mocks. Hint tests use
  `RuntimeHintsPredicates`.
- Each module covers itself at ≥95% of lines. `clew-native-smoke` is a fixture app like
  `clew-conformance`: `sonar.coverage.exclusions` `**/*`, no deploy, no SBOM. `clew-stdio-it`
  keeps its fixture settings when it gains main classes.
- `clew-api` changes are additive. Engine public records and constructors gain overloads, not
  breaking changes.
- Two mappers: user-typed values (elicited answers, step results) bind through the app's
  `JsonMapper`; hints never change which mapper reads what.
- While iterating, run targeted tests (`-o -pl <module> test -Dtest=<Class>
  -Dsurefire.failIfNoSpecifiedTests=false`); module `-Pci verify` once per task; the full reactor
  only at the gate, one build at a time.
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
   has `a_missing_binding_hint_names_the_type` (JVM, simulating the image property). Tasks 6
   and 7 cover the working path natively over HTTP and stdio.
5. **The Prometheus registry with tool calls that succeed, fail with `-32602` and return
   `isError`.** All three are recorded under one meter name with identical tag keys. Task 2 has
   `every_outcome_has_the_same_tag_keys`, using `SimpleMeterRegistry` plus
   `DefaultMeterObservationHandler`.
6. **A Redis or database that hangs while `/actuator/health` is polled.** The response comes back
   within the timeout, DOWN, and its details name no host, URL or password. Task 9 has
   `a_hung_store_is_down_within_the_timeout` and `a_failure_reports_the_class_not_the_message`.
7. **A tool called with a secret in its arguments, by a signed-in user, with an
   `InMemoryAuditEventRepository`.** One `MCP_TOOL_CALL` is stored with the user's subject, and no
   argument value appears anywhere in the event. Task 9 has
   `a_call_is_audited_without_its_arguments`.
8. **An audit repository that throws on `add`.** The tool's response is unchanged and a WARN is
   logged. Task 9 has `a_failing_observer_never_changes_the_response`.
9. **A native stdio binary whose handler, or a library, prints to `System.out`.** Standard output
   still carries only JSON-RPC lines, and the print lands on standard error. Task 7 runs
   `stdout_carries_only_protocol_messages` against the binary.

---

### Task 1: Observation SPI and MDC in the engine (Decisions 2–4)

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/`: `ClewObserver.java`,
  `ClewOperation.java`, `Observed.java`, `ClewMdc.java`, `package-info.java`.
- Modify (paths under `clew-engine/src/main/java/org/jwcarman/clew/engine/`):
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
  constructors `ClewEngine(MethodRegistry)` and `ClewEngine(MethodRegistry, JsonNode)` pass `NOOP`.
- `Round.Services(ElicitationShapes shapes, ObjectMapper binding, ObjectMapper wire,
  ReplaySettings settings)` gains a fifth component, `ClewObserver observer`, and keeps the
  4-argument constructor, which defaults to `NOOP`.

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
- [ ] **Step 2:** Run `./mvnw -o -pl clew-engine test -Dtest='ObservationTest,ClewMdcTest'`.
  Expected: compile failure, then FAIL.
- [ ] **Step 3: Implement.**
  - `ClewEngine.handleRequest` opens the operation and the MDC before `dispatch` and sets
    `errorType` from the final response.
  - The `tools/call` `isError` check reads `result.path("isError").asBoolean()`.
  - The request ID is passed through `LogSafe.clientString` and cut to 64 characters.
  - `mcp.execution.id` joins the MDC once `Replay.begin` knows the round's execution ID. It is
    not secret: §8.4 sends it downstream.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-engine verify`. Expected: PASS, with engine coverage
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
- [ ] **Step 3: Implement.** `ClewHttpController`'s `ContextSnapshotFactory` already carries the
  observation scope onto the request thread; check that no change is needed there. The stdio
  request threads start with no scope, so a stdio request is a root observation.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-spring-boot-autoconfigure verify`, then
  `CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`. Expected: PASS, with
  conformance unchanged.
- [ ] **Step 5:** Commit as `feat: Micrometer observations for requests, task rounds and steps`.

### Task 3: AOT hints for handlers and clew's own types (Decisions 1, 5–8)

**Files:**
- Create `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/ClewHandlerAotProcessor.java`
  (a `BeanRegistrationAotProcessor`), beside the package-private `ClewHandlerScanner` it reuses.
- Create in `.../autoconfigure/aot/`: `ClewRuntimeHints.java` (a `RuntimeHintsRegistrar`) and
  `package-info.java`.
- Create `src/main/resources/META-INF/spring/aot.factories` in autoconfigure.
- Modify:
  - `ClewHandlerScanner.java`: make the private static `handlerMethods(Class<?>)`
    package-private so the processor, in the same package, reuses it;
  - `engine/handler/Nullability.java`: `public static final List<String> KNOWN_ANNOTATIONS`;
  - `engine/internal/AnnotationModules.java`: `public static final List<String> MARKERS`, the
    class names its `present` probe checks;
  - `engine/replay/ElicitationShapes.java`, `engine/replay/Round.java` (step decode) and
    `engine/handler/internal/HandlerContext.java`: the native-only error of Decision 6, through a
    new `engine/handler/NativeImage.java` with `static boolean inImage()` and
    `static IllegalStateException missingBinding(Type type, Exception cause)`;
  - `autoconfigure/prompt/PlaceholderPromptTemplates.java`: add the native advice to `load`'s
    missing-resource message.
- Test: `.../autoconfigure/ClewHandlerAotProcessorTest.java`, `.../aot/ClewRuntimeHintsTest.java` and
  `clew-engine/src/test/java/org/jwcarman/clew/engine/handler/NativeImageTest.java`.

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
  - `present_annotation_module_markers_are_registered` (6c): each `AnnotationModules.MARKERS`
    name on the test class path has a type hint;
  - `roles_allowed_is_registered_when_present` (7a's `ROLES_ALLOWED` probe);
  - `prompts_pattern_is_registered`;
  - `a_missing_binding_hint_names_the_type`, which sets and clears
    `org.graalvm.nativeimage.imagecode` in a `try/finally`;
  - `off_image_errors_are_unchanged`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.** Also grep the engine's `valueToTree`, `treeToValue`, `convertValue`
  and `readValue` sites (`HandlerFailures`, `DiscoverHandler`, `TaskResults`, `Round`, `Replay`,
  `TaskRunner`, `ToolResultMapper` and others). Add a binding hint for each clew-owned target
  type that is not in the model package, and one assertion per type. This covers the mocapi
  lesson 3 category: `TokenPayload`, `JournalEntry` and `TaskJson` if any of them is bound rather
  than tree-built.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-engine,clew-spring-boot-autoconfigure verify`.
  Expected: PASS, and `WithoutAnnotationJarsTest` is still green.
- [ ] **Step 5:** Amend design §7 "Build-time schemas" and §13 per Decision 1. Commit as
  `feat(aot): runtime hints for handlers, model types and templates`.

### Task 4: Store, OAuth2 and method-security hints

**Files:**
- Create the following, each with `META-INF/spring/aot.factories`:
  - `clew-task-jdbc/src/main/java/org/jwcarman/clew/task/jdbc/JdbcTaskStoreRuntimeHints.java`:
    resources `org/jwcarman/clew/task/jdbc/*` and `META-INF/migratory.properties`;
  - `clew-oauth2/src/main/java/org/jwcarman/clew/oauth2/ClewOAuth2RuntimeHints.java`;
  - a registrar in `clew-http` or `clew-task-redis` only if Task 6's native run shows a gap.
- Modify `clew-spring-boot-autoconfigure/.../security/ClewMethodSecurityAutoConfiguration.java`:
  a `static` `@Bean @ConditionalOnMissingBean(PrePostAuthorizeHintsRegistrar.class)
  SecurityHintsRegistrar clewPrePostAuthorizeHints()` returning Spring Security's
  `new PrePostAuthorizeHintsRegistrar()` (Decision 5).
- Tests: `JdbcTaskStoreRuntimeHintsTest`, `ClewOAuth2RuntimeHintsTest`,
  `ClewMethodSecurityAutoConfigurationTest`, and one test per registrar added later.

- [ ] **Step 1: Write the failing tests:**
  - `changelog_and_schema_scripts_are_resources`, which asserts `clew-task.changelog.yaml` and
    every `schema-*.sql`;
  - `migratory_descriptor_is_a_resource`;
  - the M7 items: hints for the `ClewOAuth2Settings` binding, `AudienceCheckingJwtDecoder`, the
    resource-metadata customizer and `ClewIdentity` claim normalization, each asserted, or
    recorded in the task report as "needs no hint" with the reason;
  - `pre_post_authorize_hints_are_contributed` (7a SpEL `@bean` references) and
    `an_application_registrar_is_kept` in `ClewMethodSecurityAutoConfigurationTest`.
- [ ] **Step 2:** Run them. Expected: FAIL. Implement, then run
  `./mvnw -Pci -pl clew-task-jdbc,clew-oauth2,clew-spring-boot-autoconfigure verify`. Expected: PASS.
- [ ] **Step 3:** Commit as `feat(aot): store, OAuth2 and method-security hints`.

Each carried-over native check is proven by a named test in a later task's native run:

| Carry-over | Proven by |
|---|---|
| Elicitation and step types (M3, Decision 6) | Task 6 `an_elicitation_round_trips`, `a_task_with_steps_completes`; Task 7 `an_elicitation_round_trip_with_request_state` |
| Prompt-template `load` (M6) | Task 6 `a_template_prompt_renders` |
| `Nullability` `Class.forName` (6b) | Task 6 `tools_list_has_generated_schemas` (a `@Nullable` component) |
| OAuth2 hints, KeycloakIT JVM-only (M7) | Task 6 `unauthenticated_calls_get_401_with_resource_metadata` and every token scenario |
| mocapi §7: `inputSchema` files, templates, Liquibase, `requestState` and journal, task JSON, elicit and step types | Task 5 conformance; Task 6 on `memory`, `jdbc`, `redis` |
| networknt validator, custom dialect, `BudgetedPatterns` (6c) | Task 6 `annotation_keywords_validate_and_appear_in_the_schema`, `an_invalid_elicitation_answer_is_refused` |
| victools Jakarta and Swagger modules, `AnchoredJakartaModule`, `JakartaPatterns` flags (6c) | Task 6 (jars present); Task 5 conformance (jars absent) |
| `ElicitationShape` reflection on elicited records (6c) | Task 6 `an_elicitation_round_trips` (the `Answer` record) |
| SpEL and the managers: `@PreAuthorize`, `@PostAuthorize`, `@Secured`, JSR-250, `@bean` (7a) | Task 6 security scenarios |
| Synthetic `Jwt` and the app's `JwtAuthenticationConverter` (7a) | Task 6 `a_task_run_rebuilds_the_jwt_caller` |
| Guarded-list cache (7a) | Task 8 (Decision 19) |
| `StdioOutputGuard` from `spring.factories`, its `DeferredLogFactory` constructor, no build-time stream (M8) | Task 7 `stdout_carries_only_protocol_messages` |
| `ClewStdioProperties`, `StdioSettings` and exit 0 at end of input (M8) | Task 7 `a_blocked_call_is_cut_off_at_the_grace`, `a_piped_request_is_answered_then_the_process_exits` |
| `StdioProcessIT` against the binary (M8) | Task 7 |
| `clew.stdio.enabled` read at run time (M8) | Decision 10; README in Task 10 |
| Both modules: HTTP only, one INFO line (M8) | Task 6 `both_starters_serve_http_and_log_stdio_off_once` |
| `System.setOut` and `FileDescriptor.out` (M8 plan) | Task 7 `stdout_carries_only_protocol_messages` |

A gap any of these shows is fixed with a hint in the owning module's registrar and a hint test.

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
  - The conformance app has neither `jakarta.validation-api` nor `swagger-annotations`, so this
    run is also the native "annotation jars absent" check of 6c.
  - Every native failure is fixed with a hint in Task 3 or 4's registrars. It is never written
    to expected-failures, and never fixed with a library-internal hint (Decision 5).
- [ ] Write the workflow: `on: push: main` and `workflow_dispatch`, `permissions: contents: read`,
  setup-graalvm and setup-node, then the script with `CLEW_CONFORMANCE_BINARY`. On failure,
  upload the app log as an artifact.
- [ ] Confirm `./mvnw -Pci clean verify` neither runs AOT nor needs GraalVM. Commit as
  `build: native conformance image and workflow`.

### Task 6: `clew-native-smoke`: tasks, elicitation, validation, security and stores (Decisions 6, 7, 10)

**Files:**
- Create `clew-native-smoke/` (an unpublished app module, listed after `clew-conformance` in the
  root `<modules>`).
  - `pom.xml`: `clew-streamable-http-spring-boot-starter` (it brings webmvc),
    `clew-stdio-spring-boot-starter`, `clew-oauth2`, `clew-task-jdbc` plus H2,
    `clew-task-redis`, `jakarta.validation-api`, `swagger-annotations` and
    `jakarta.annotation-api`; a `native` profile whose `process-aot` `<profiles>` is
    `${native.store}` (default `memory`).
  - `src/main/java/org/jwcarman/clew/smoke/`:
    - `SmokeApp.java`, with a `JwtAuthenticationConverter` bean whose authorities come from
      `scope` with the prefix `PERM_`, and a `smokePolicy` bean with `boolean open()`;
    - `SmokeTools.java`:
      - a `@ClewTask` tool with two steps, the second returning a `Receipt` record named only in
        the body;
      - a tool that elicits an `Answer` record named only in the body: an enum component, a
        `@ClewParam(title = ...)` component and a `@Size(max = 8)` component;
      - `check_in(@Pattern(regexp = "[a-z]+", flags = CASE_INSENSITIVE) String code,
        @Schema(maxLength = 8) String label, @Nullable String note)`;
    - `SmokeGuardedTools.java`: `read_note` (`@Secured("PERM_smoke:read")`), `write_note`
      (`@PreAuthorize("hasAuthority('PERM_smoke:write') and @smokePolicy.open()")`), `sign`
      (`@PreAuthorize("#signer == authentication.name")`), `whoami`
      (`@PostAuthorize("returnObject == authentication.name")`), `audit_log`
      (`@RolesAllowed("AUDITOR")`, which no token has), and `seal`, a `@ClewTask` with
      `@PreAuthorize("hasAuthority('PERM_smoke:write')")`;
    - `SmokePrompts.java`: a prompt that `load`s `prompts/greeting.txt`;
    - `SmokeBindings.java`: `@RegisterReflectionForBinding({Receipt.class, Answer.class})`.
  - `src/main/resources/`: `application.properties` (OAuth2 with
    `public-key-location: ${CLEW_SMOKE_PUBLIC_KEY}`, `clew.oauth2.identity-claims=scope`),
    `application-jdbc.properties`, `application-redis.properties` and `prompts/greeting.txt`.
  - `src/test/java/org/jwcarman/clew/smoke/`:
    - `SmokeScenarios.java`: plain JDK `HttpClient` checks against a base URL and a token
      signer;
    - `JvmSmokeIT.java`: `@SpringBootTest(RANDOM_PORT)`, which generates the key pair with Nimbus
      and uses `@DynamicPropertySource`;
    - `NativeSmokeIT.java`: `@EnabledIfSystemProperty(named = "clew.smoke.url", matches = ".+")`,
      which reads the private key path from `clew.smoke.private-key` and the binary's log from
      `clew.smoke.log`.
  - `native-smoke.sh`: generates the key pair with openssl, starts the binary on port 8092 with
    `server.address=127.0.0.1` and its output in `target/native-smoke.log`, waits until it is
    ready, then runs failsafe `-Dit.test=NativeSmokeIT`.
- Modify `native.yml`: the `native-smoke` matrix `store: [memory, jdbc, redis]`, with a `redis`
  service container for the redis leg.

**Interfaces:** `SmokeScenarios(URI mcp, Function<String, String> bearerFor)`, where the argument
is the token's space-separated `scope`. Each scenario method below is called by both ITs.

- [ ] **Step 1: Write the scenarios:**
  - `unauthenticated_calls_get_401_with_resource_metadata`;
  - `a_task_with_steps_completes`: `tools/call` returns a task; poll `tasks/get` until
    `completed`, within 10 s at most and polled every 100 ms; the result holds the `Receipt`
    fields;
  - `an_elicitation_round_trips`: input-required, whose form has the enum's values, the title
    and `maxLength: 8`; then a retry with `requestState` and the answer; then a result echoing
    `Answer`;
  - `an_invalid_elicitation_answer_is_refused`: a 9-character answer is refused with the code and
    message `JvmSmokeIT` shows (copy them from the JVM run when writing the assertion);
  - `annotation_keywords_validate_and_appear_in_the_schema`: `check_in`'s schema has `pattern`,
    `maxLength: 8` and a nullable `note`; `code: "ABC"` passes (the flag), `code: "ab1"` is
    `-32602`;
  - `a_template_prompt_renders`: `prompts/get` text equals the rendered `greeting.txt`;
  - `tools_list_has_generated_schemas`: the task tool's `inputSchema.properties` are non-empty;
  - `a_list_shows_only_what_the_token_permits`: scope `smoke:read` lists `read_note`, `sign` and
    `whoami`, and not `write_note`, `audit_log` or `seal`;
  - `a_bean_reference_is_evaluated`: scope `smoke:read smoke:write` calls `write_note`;
  - `an_argument_dependent_check_refuses_another_signer`: `sign` as someone else is `-32001`;
  - `post_authorize_reads_the_returned_value`: `whoami` returns the subject;
  - `a_task_run_rebuilds_the_jwt_caller`: `seal` completes, so the rebuilt `Jwt` went through
    `SmokeApp`'s converter.

  In `NativeSmokeIT` only (the guard is off in a `@SpringBootTest` context):
  `both_starters_serve_http_and_log_stdio_off_once`: the log holds the guard's "transport is
  off" INFO line exactly once.
- [ ] **Step 2:** Run `./mvnw -Pci -pl clew-native-smoke -am verify`. Expected: `JvmSmokeIT`
  passes on the in-memory store, and `NativeSmokeIT` is skipped.
- [ ] **Step 3:** Build and run natively, for each of `memory` and `jdbc` (and `redis` if Docker
  is running): run `./mvnw -Pnative -Dnative.store=<s> -pl clew-native-smoke -am package -DskipTests`,
  then `clew-native-smoke/native-smoke.sh`. Expected: PASS.
  - Fix each gap with a hint in the owning module's registrar and a hint test (Task 4's file
    list grows).
  - Record every gap in the task report.
- [ ] **Step 4:** Commit as `test: native smoke app for tasks, validation, security and stores`.

### Task 7: Native stdio binary (Decisions 17–18)

**Files:**
- Move `clew-stdio-it/src/test/java/org/jwcarman/clew/stdio/it/StdioTestApp.java` to
  `clew-stdio-it/src/main/java/org/jwcarman/clew/stdio/it/StdioTestApp.java`, and add
  `@RegisterReflectionForBinding(StdioTestApp.Name.class)` (elicited only in a body).
- Modify `clew-stdio-it/pom.xml`:
  - `spring-boot-starter-webmvc` at runtime scope, with a comment saying why (Decision 18);
  - a `native` profile: `process-aot`, then `native-maven-plugin` `compile-no-fork` with
    `imageName` `clew-stdio-it`;
  - drop the "no main classes" compiler and jar settings, and update the dependency-analysis
    ignores to what is now used.
- Modify `clew-stdio-it/src/test/java/org/jwcarman/clew/stdio/it/StdioProcessIT.java`: `Server`
  launches the file named by the system property `clew.stdio.binary` when it is set, with the
  same arguments; otherwise `java -cp` as today.
- Modify `native.yml`: the `native-stdio` job builds the image and runs
  `./mvnw -pl clew-stdio-it verify -Dit.test=StdioProcessIT -Dclew.stdio.binary=$PWD/clew-stdio-it/target/clew-stdio-it`.

- [ ] **Step 1: Write the failing test.** In `StdioProcessIT`, a `@Nested class Activation` with
  `a_servlet_stack_on_the_classpath_still_serves_stdio`: after `server/discover` and closing
  input, the exit code is 0, standard error contains `· stdio`, and it does not contain
  `Tomcat started`.
- [ ] **Step 2:** Run `./mvnw -o -pl clew-stdio-it verify -Dit.test=StdioProcessIT`. Expected:
  FAIL until the move and the webmvc dependency are in, then PASS on the JVM. If
  `StdioSpringBootTestTest` now starts a mock web context, give it `webEnvironment = NONE`.
- [ ] **Step 3:** Build and run natively: `./mvnw -Pnative -pl clew-stdio-it -am package -DskipTests`,
  then the `verify` command above with `clew.stdio.binary`. Expected: every `StdioProcessIT`
  test passes against the binary, in particular:
  - `stdout_carries_only_protocol_messages`: the guard ran from `spring.factories` (the
    `chatty` print is on standard error) and logs reach standard error only;
  - `a_piped_request_is_answered_then_the_process_exits`: exit 0 when standard input ends;
  - `a_blocked_call_is_cut_off_at_the_grace`: `--clew.stdio.shutdown-grace=1s` binds;
  - `an_elicitation_round_trip_with_request_state` and `a_task_is_created_polled_and_completed`;
  - `a_servlet_stack_on_the_classpath_still_serves_stdio`: AOT saw the guard's
    `web-application-type=none` default.

  Fix each gap with a hint in `ClewRuntimeHints` and a hint test; record it in the task report.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-stdio-it verify`. Commit as
  `test: native stdio binary and its subprocess tests`.

### Task 8: Profiling-pass carry-overs (M5, tasks review, mocapi §13, 7a)

**Files:**
- `clew-engine/src/main/java/org/jwcarman/clew/engine/task/TaskJson.java`;
- `clew-task-jdbc/src/main/java/org/jwcarman/clew/task/jdbc/JdbcTaskStore.java`;
- `clew-task-multinode/src/test/java/org/jwcarman/clew/multinode/MultiNodeIT.java`;
- `clew-benchmarks/src/main/java/org/jwcarman/clew/benchmarks/ToolListBenchmark.java`;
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
- [ ] `ToolListBenchmark` (Decision 19 and 7a T5):
  - add `toolsListTwoHundredGuardedTools`;
  - make the guarded and open fixtures use the same tool descriptors, so the difference between
    `toolsListFiftyGuardedTools` and its open twin is the gate cost alone.

  Run it and record the numbers in `performance-history.md`. Expected: the 200-tool list is well
  under 1 ms, which closes the cache item. If not, stop and ask James.
- [ ] `soak.sh`: a fixed-duration `tools/call` load against the conformance app (JVM or native
  binary) using `curl` in parallel. It appends to the history file the date, JDK build, GC,
  heap, requests per second and p50/p99.
  - Run it once on the JVM and once on native, and record both runs.
- [ ] Run `./mvnw -Pci -pl clew-engine,clew-task-jdbc,clew-task-multinode,clew-benchmarks verify`,
  and commit as `perf: profiling-pass carry-overs`.

### Task 9: Health, info and audit (Decisions 12–16)

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/`: `TaskTransition.java`,
  `CompositeClewObserver.java` (package-private).
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/actuate/`:
  `ClewTaskStoreHealthIndicator.java`, `ClewInfoContributor.java`, `ClewAuditEvents.java`,
  `AuditingClewObserver.java`, `package-info.java`.
- Create `.../autoconfigure/ClewActuatorAutoConfiguration.java`, beside
  `ClewEngineAutoConfiguration`, because it reads the package-private `ClewHandlerScanner.Identity`
  bean.
- Modify:
  - `ClewObserver.java`: the `taskChanged` default and
    `static ClewObserver composite(List<ClewObserver>)`;
  - `ClewOperation.java`: `identity(ClewIdentity)` setter and getter, set from
    `RequestContext.identity()` in `ClewEngine.handleRequest`;
  - `resource/ResourceHandlers.java`: `observedTarget` returns the registered URI or template;
  - `tool/ToolHandlers.java` (handoff), `task/TaskRunner.java` (resume, `awaitInput`, settle,
    `failAbandoned`) and `task/wire/TaskHandlers.java` (cancel): call `taskChanged` after the
    store's guard held;
  - `ClewEngineAutoConfiguration`: compose `ObjectProvider<ClewObserver>.orderedStream()`;
  - `ClewProperties.Tasks`: `@DefaultValue("2s") Duration healthTimeout`, positive;
  - autoconfigure `pom.xml`: `spring-boot-health` and `spring-boot-actuator` optional,
    `spring-boot-actuator-autoconfigure` at test scope; `AutoConfiguration.imports`.
  - No 7a class changes (Decision 14).
- Test: `engine/observe/CompositeClewObserverTest.java`, `engine/observe/TaskTransitionTest.java`,
  and in `.../autoconfigure/actuate/`: `ClewTaskStoreHealthIndicatorTest.java`,
  `ClewInfoContributorTest.java`, `AuditingClewObserverTest.java`; and
  `.../autoconfigure/ClewActuatorAutoConfigurationTest.java`.

**Interfaces:**
- Consumes: Task 1's `ClewObserver`, `ClewOperation` and `Observed`; `BannerTransport`; the
  registries.
- Produces:
  - `public record TaskTransition(String toolName, String shortTaskId, ClewIdentity owner,
    TaskState state)`; the compact constructor rejects a task ID longer than 8 characters;
  - `default void ClewObserver.taskChanged(TaskTransition transition)`, a no-op;
  - `static ClewObserver ClewObserver.composite(List<ClewObserver> observers)`: NOOP for an empty
    list, the observer itself for one;
  - `ClewOperation.identity()`, never null (`ClewIdentity.ANONYMOUS` by default);
  - `ClewTaskStoreHealthIndicator(TaskStore store, Duration timeout)`;
  - `ClewInfoContributor(...)` over the registries, `BannerTransport`, the server's
    `Implementation` (from `ClewHandlerScanner.Identity.serverInfo()`, read by the
    auto-configuration) and the store;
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
- [ ] **Step 2:** Run `./mvnw -o -pl clew-engine test -Dtest='CompositeClewObserverTest,TaskTransitionTest,ObservationTest'`.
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
  - `ClewInfoContributorTest`: `info_has_counts_not_names`; `transport_and_auth_are_reported`
    (`Streamable HTTP at /mcp`, `oauth2`); `stdio_transport_is_reported` (`stdio`, `none`);
    `no_transport_is_engine_only`.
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
    `boots_health_and_info_switches_are_honoured`; `the_micrometer_and_audit_observers_compose`;
    `health_and_info_register_without_a_web_server` (a non-web `ApplicationContextRunner`, as
    for stdio).
- [ ] **Step 5:** Run `./mvnw -o -pl clew-spring-boot-autoconfigure test -Dtest='Clew*Test,AuditingClewObserverTest'`.
  Expected: FAIL.
- [ ] **Step 6: Implement the autoconfigure part.** The health probe uses
  `Executors.newVirtualThreadPerTaskExecutor()` per check and `Future.get(timeout)`, cancelling
  the future on timeout.
- [ ] **Step 7:** Run `./mvnw -Pci -pl clew-engine,clew-spring-boot-autoconfigure verify` and the
  JVM conformance on port 8091. Expected: PASS, coverage ≥95%, conformance unchanged.
- [ ] **Step 8:** Commit as `feat(actuate): task store health, info contributor and audit events`.

### Task 10: Docs and gate

- [ ] Docs:
  - README: "Observability" (names, keys, MDC, how to customise the convention); "Health, info
    and audit" (the contributor names, Boot's switches, JMX for a stdio app, the event types and
    data, that denials are Boot's `AUTHORIZATION_FAILURE` once the app declares a
    `SpringAuthorizationEventPublisher` bean, adding `clewTaskStore` to a readiness group on
    purpose only); "Native image" (the profile, `@RegisterReflectionForBinding` for body-only
    types, template hints beyond `prompts/**`, a native stdio binary, that `clew.stdio.enabled`
    and `spring.main.web-application-type` are build-time in a native image, and that the
    README's `-Xlog` flags are for the JVM only);
  - `llms.txt`;
  - CHANGELOG (Added only, present tense);
  - design §7, §12 and §13 per Decisions 1–3, §12 per Decisions 12–16, §13 per Decision 17, and
    §11's method-security row 9 per Decision 19;
  - roadmap row 9: say JMH was delivered in 6b, and mark the row done once merged;
  - `docs/notes/native-spike.md`: a "Superseded by M9" line;
  - the 7a carry-over file: mark its "To M9" items done and its other items with the rulings in
    "Not in M9".

  Commit as `docs: native and observability`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree, with 0 noise lines;
  - javadoc with 0 warnings;
  - JVM conformance on port 8091;
  - native:
    - if `native-image --version` works locally: the native conformance, the `memory`/`jdbc`
      native smoke and the native stdio run;
    - always: dispatch `native.yml` on the draft PR's branch, with all five legs green;
  - coverage ≥95% in every module;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - Sonar showing 0 issues on the draft PR;
  - merge to main and push.
