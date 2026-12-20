# Native and Observability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** clew runs as a GraalVM native image with every feature working, over Streamable HTTP and
over stdio. The MCP conformance suite, an HTTP smoke test and the stdio subprocess tests prove it
in CI. Each request, task round and step is a Micrometer observation, with MDC keys in the logs.

**Architecture:**
- **Native first** (Decision 20). This is the one nativization pass (James, 2026-12-18).
  - A minimal AOT contribution comes first: a `BeanRegistrationAotProcessor` for handler beans
    and a `RuntimeHintsRegistrar` for clew's own types.
  - Three images are built next: the conformance app, a new unpublished `clew-native-smoke` app
    (HTTP) and the `clew-stdio-it` app (stdio, Decisions 17–18). Every failure they show is
    recorded, then fixed in one task, with hints driven only by those failures.
  - Schemas are still generated at startup; the hints make that work in native (Decision 1).
  - `.github/workflows/native.yml` runs the images weekly and on dispatch, through `native-acceptance.sh`.
- **Observability** (Decision 2, per `docs/notes/observability-semconv.md`). `clew-engine` uses
  the Micrometer Observation API directly, with no clew SPI: its own contexts and
  `ObservationConvention`s, `ObservationRegistry.NOOP` by default. Autoconfigure passes in Boot's
  `ObservationRegistry`. The engine sets MDC itself through slf4j.
- **Operations.** Boot's own Actuator types: a `HealthIndicator` for the task store, an
  `InfoContributor`, and `AuditApplicationEvent`s from an `ObservationHandler`. Denials are already
  published by 7a through Spring Security's own events (Decisions 12–16).
- The JMH part of roadmap row 9 is done (6b: `clew-benchmarks`, `benchmarks.yml`) and is not in
  this plan.

**Tech Stack:** Java 25, Spring Boot 4.2.1 (Spring Framework 7.1 AOT, `spring-boot-micrometer-observation`),
Spring Security 7.2.1 (its `SecurityHintsRegistrar`s), Micrometer Observation (and
`micrometer-tracing-test` in tests), slf4j MDC, GraalVM Liberica NIK 25.0.5.1,
`native-maven-plugin` 1.1.21 with the GraalVM reachability-metadata repository, and
`graalvm/setup-graalvm` in CI.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §12 (observability), §13 (native), §7
  "Build-time schemas" (amended by Decision 1), §8.4 (execution ID), §9.3 (short task IDs),
  §10a (stdio, decisions 1–2), §11 "Method security (M7a)" (decisions 3, 6, 8 and 9).
- `docs/notes/observability-semconv.md`: the recorded observability design (names, attributes,
  trace context, "no clew-owned abstraction").
- `docs/notes/native-spike.md`: the spike needed no library-internal hints.
- Roadmap row 9.
- Carry-overs, each placed in a task below:
  - `2026-12-18-clew-m3-carryovers.md` "For milestone 9";
  - `2026-12-18-clew-m5-carryovers.md` "Performance";
  - `2026-12-18-clew-m6-carryovers.md` "Native";
  - `2026-12-18-clew-m7-carryovers.md` "To M9";
  - `2026-12-18-clew-polish-carryovers.md` "To M9";
  - `2026-12-18-mocapi-sweep.md` §7 and §13 (§13's soak is deferred, see "Not in M9");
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
     modules are made to work with hints for their marker classes (Task 1), not by precomputing.
   - Design §7 "Build-time schemas" and §13's "no runtime reflection for schemas" are amended to
     say this.
2. **The engine uses the Micrometer Observation API directly.** (updated 2026-12-19)
   - This is what `docs/notes/observability-semconv.md` ("Lessons to carry over → Lean") already
     decided, and what spec §12 says ("observations live in the engine"). The earlier draft of
     this plan built a clew observation SPI over it; that is withdrawn.
   - Micrometer already has every part such an SPI would add:
     - `Observation.Context` and `ReceiverContext` carry the operation;
     - `Observation.Scope` brackets it;
     - `ObservationHandler`s receive it, and the registry's handler list composes them;
     - `ObservationConvention` and `ObservationFilter` customise it.
   - `clew-engine` gains one dependency, `io.micrometer:micrometer-observation`. It costs a Spring
     app nothing: `spring-context` 7.1 already depends on it. It is not Spring, so the engine
     stays Spring-free. With no registry, the engine uses `ObservationRegistry.NOOP`, so the
     benchmarks and embedders pay next to nothing.
   - The engine owns its contexts and conventions. Users replace a convention the Micrometer way,
     with a bean of `ClewRequestObservationConvention` or `ClewTaskObservationConvention`.
   - Audit is an `ObservationHandler` bean (Decision 14). Boot registers it on the registry.
3. **Observation names and keys.** (updated 2026-12-19)
   - **Names.** OpenTelemetry MCP semantic-convention names for the standard thing, a `clew.`
     prefix for clew's own:
     - `mcp.server.operation.duration`: one per request, so the default timer exports as the
       semconv metric `mcp.server.operation.duration` (seconds). The span name is the contextual
       name `{method} {target}`, or the method alone with no target. The context is a
       `ReceiverContext`, so the span kind is SERVER.
     - `clew.task.round`: one per task execution round, and one around `failAbandoned`;
     - `clew.step`: one per *executed* step; replayed steps run nothing and are not observed.
   - **Duration buckets.** The semconv advisory boundaries, `[0.01, 0.025, 0.05, 0.1, 0.25, 0.5,
     1, 2.5, 5, 10, 30, 60, 120, 300]` seconds (`semantic-conventions-genai` `model/mcp`, read
     2026-12-19), applied by a `MeterFilter` bean named `clewOperationDurationBuckets`, which an
     application replaces by declaring a bean of that name.
   - **Remote parent.** The request's `_meta` is the receiver context's carrier, and its getter
     reads the unprefixed `traceparent`, `tracestate` and `baggage` keys. When a tracer is present,
     Micrometer Tracing's receiver handler makes the client's parent win, over HTTP and stdio.
   - **Low-cardinality keys** are always present, with `none` when they do not apply, so every
     meter of one name has the same tag keys, as Prometheus requires:
     - `mcp.method.name`: a *registered* method, else `_OTHER`;
     - `gen_ai.tool.name` and `gen_ai.prompt.name`: registered names only, else `none` (the set
       of registered handlers bounds them);
     - `gen_ai.operation.name`: `execute_tool` on `tools/call`, else `none`;
     - `error.type`: the JSON-RPC code as text, `tool_error` for an `isError` result, else
       `none`; `rpc.response.status_code`: the JSON-RPC code on an error, else `none`;
     - `network.transport`: `tcp` when `RequestContext.carriesHeaders()` (HTTP), else `pipe`
       (stdio);
     - `rpc.system.name=jsonrpc` and `jsonrpc.protocol.version=2.0`;
     - on `clew.task.round`, also `clew.task.outcome`: `completed`, `failed`, `cancelled`,
       `input_required`, `lease_lost` or `handed_off`.
   - **High-cardinality keys:**
     - `jsonrpc.request.id`, run through `LogSafe.clientString` and cut to 64 characters;
     - `mcp.protocol.version` (client-sent, so not a tag);
     - `mcp.resource.uri`, run through `LogSafe.clientString`, on spans only;
     - `clew.task.id`, the **short** ID only, because a full task ID is a bearer capability
       (§9.3);
     - `clew.step.name`.
   - Left out on purpose, as the semconv note lists: session attributes (clew is stateless),
     `mcp.client.name`, client address and port, and argument, result and prompt-variable values.
4. **MDC keys:** `mcp.method`, `mcp.request.id`, `mcp.tool`, `mcp.execution.id` and
   `mcp.task.id` (the short ID).
   - The values are the same as the observation's (sanitised and capped).
   - The engine sets them with `MDC.putCloseable` around the work and restores each key's
     previous value afterwards. It never calls `MDC.clear()`, which would drop the user's keys
     and the tracer's `traceId` and `spanId`.
   - Task rounds set them on the runner's thread. The heartbeat thread sets none.
   - Over stdio the request thread is the transport's `clew-request-N` virtual thread; the same
     wrapper in `ClewEngine.handleRequest` covers it.
5. **Hint ownership.** (updated 2026-12-19, after Task 5)
   - Only `clew-task-jdbc` has its own `META-INF/spring/aot.factories`, for its SQL scripts
     (`JdbcScriptRuntimeHints`).
   - The OAuth2, task-store, stdio and method-security probes are registered by one registrar per
     autoconfigure package, beside the code that probes them (`ClewOAuth2RuntimeHints`,
     `TaskStoreRuntimeHints`, `StdioRuntimeHints`, `MethodSecurityRuntimeHints`), listed in
     autoconfigure's `aot.factories`. `clew-http` and `clew-task-redis` need none.
   - The Spring-free modules (`clew-model`, `clew-api`, `clew-engine`, `clew-stdio`) get theirs
     from `ClewRuntimeHints` in autoconfigure. It scans `org.jwcarman.clew.model` with
     `ClassPathScanningCandidateComponentProvider`, default filters off (mocapi lesson 2), so a
     new model type needs no curation.
   - Method security reuses Spring Security's own `PrePostAuthorizeHintsRegistrar`, if the native
     run shows `@bean` references failing: Spring declares it only under `@EnableMethodSecurity`,
     which clew does not require (7a Decision 3).
   - No hints for library internals (§13). When a gap is inside a library:
     - **James's libraries** (methodical, Specular, migratory): open an upstream issue and stop
       that leg until the release.
     - **Third-party libraries** (networknt, victools, Liquibase, Lettuce, Spring Security):
       first check that the GraalVM reachability-metadata repository covers it
       (`native-maven-plugin`'s `metadataRepository` is enabled, Task 2). If it does not, stop and
       ask James whether to carry a named, temporary hint with its upstream issue link, or to drop
       that store or feature from the native claim for 0.1.0.
6. **Types a handler names only in its body** are covered by Spring's own
   `@RegisterReflectionForBinding`, as §13 already documents. There is no clew annotation and no
   bytecode scan. (updated 2026-12-19) The README lists them:
   - elicited types (`ctx.elicit(..., Answer.class)`);
   - step result types, including the element types of a `TypeRef` (`new TypeRef<List<Receipt>>()
     {}`);
   - error data types put in `ClewToolException`, `ClewProtocolException` or a `TranslatedError`.

   (updated 2026-12-19, James, after Tasks 2–3) clew adds no error of its own for a missing
   hint. Task 1 built one, and Task 5 deleted it: it fired for 1 of the 8 cases the Task 2
   baseline probed, because a record without hints fails inside GraalVM with an `Error`
   (`UnsupportedFeatureError: Record components not available for record class <Type>`), not
   with the Jackson exception clew could catch. GraalVM's own message already names the type, and
   the server logs it at ERROR with the request's method; the client gets `-32603`. So clew relies
   on that message, the README's `@RegisterReflectionForBinding` section, and the native smoke
   tests, which prove the annotation covers elicited types, steps and error data. One case stays
   silent: a POJO (not a record) used as error data, which Jackson 3 writes as `{}` without its
   hints; the README (Task 10) says so.

   6c's `ElicitationShape` also reads `getRecordComponents`, `getDeclaredConstructors`,
   constructor-parameter annotations and `getEnumConstants`. The binding hints are expected to
   cover all four; Task 3's `Answer` record proves it. If they do not, stop and ask James: it
   would change this decision.
7. **Prompt templates.** `ClewRuntimeHints` registers the conventional pattern `prompts/**`, as
   Spring Boot does for Thymeleaf's `templates/**`. Other paths need the application's own
   `RuntimeHintsRegistrar`, which the README shows. In native, `load`'s "missing" message adds
   that advice.
8. **Names clew probes with `Class.forName`** are registered with `registerTypeIfPresent`.
   (updated 2026-12-19)
   - They are `Nullability.KNOWN_ANNOTATIONS`, `AnnotationModules.MARKERS` (6c) and
     `MethodSecurityHandlerAccess.ROLES_ALLOWED` (7a), each made a public constant.
   - These go in Task 1, before any native run, because a missing one fails silently: the schema
     loses a nullability or an annotation keyword, or a `@RolesAllowed` gate is skipped.
   - Only names visible to clew's own class loader count, as on the JVM today; a native image has
     one loader anyway.
9. **Native CI** is `.github/workflows/native.yml`, on a weekly `schedule` and `workflow_dispatch`
   only, each leg running `./native-acceptance.sh --leg <leg>`. (updated 2026-12-19)
   - It is not on pull requests (§13). Each leg rebuilds the reactor with `-am` and an image, about
     10–12 minutes of wall clock.
   - It uses `graalvm/setup-graalvm` (pinned by SHA) with `distribution: liberica` and
     `java-version: '25'`, the same NIK as the spike (25.0.5.1).
   - Four legs:
     - `native-conformance`: the conformance image and the full JVM suite list run against it.
       It also covers the in-memory task store;
     - `native-smoke`: a matrix over `jdbc` and `redis`;
     - `native-stdio`: the `clew-stdio-it` image and `StdioProcessIT` run against it. It stays
       separate because parallel legs finish sooner than a merged one.
   - Each job has `timeout-minutes: 45`, and the workflow has
     `concurrency: { group: native-${{ github.ref }}, cancel-in-progress: true }`, so a push to
     main never cancels the gate's dispatch on the PR branch.
   - The gate dispatches it on the draft PR after the observability work has landed, so every
     image is rebuilt with all of M9 in it.
10. **AOT freezes conditions**, so store choice, OAuth2 and the transport are fixed at build
    time. (updated 2026-12-19)
    - `clew-native-smoke` is always secured with `clew-oauth2` and Spring method security.
    - It selects its store with a Spring profile passed to `process-aot` (`-Dnative.store=jdbc`
      sets `<profiles>`), and each store is a separate image. Profile config data is read at run
      time, so `native-smoke.sh` also starts the binary with `--spring.profiles.active=<store>`.
      The base `application.properties` sets `clew.tasks.store=memory`, which the JVM test uses.
    - The OAuth2 setup uses a static public key (M7 carry-over). The test generates the key pair
      at run time, so no private key is committed. KeycloakIT stays JVM-only.
    - It also has the stdio starter, so it is the "both modules" binary of M8: it serves HTTP
      only and logs the guard's one INFO line, as on the JVM.
    - `clew.stdio.enabled` and `spring.main.web-application-type` are build-time in a native
      image, like every property a condition reads under Spring AOT, and so are an application's
      own `@Profile` and `@ConditionalOnProperty` handler beans. `StdioOutputGuard` still reads
      `clew.stdio.enabled` at run time, so setting it to `false` on a stdio binary turns the guard
      off and leaves the transport on. The README says so; clew adds no code for it (a
      misconfiguration the first client message exposes, and Spring's own rule).
11. **Local native.** Liberica NIK 25.0.5.1 is installed via mise on James's machine
    (`native-image --version` prints `native-image 25.0.5.1`), not via SDKMAN.
    - Check with `native-image --version` before any native step.
    - If it is missing, use `mise install java@liberica-nik-openjdk25-25.0.5.1+1`, or skip local
      native and run `./native-acceptance.sh --host <ssh-host>` on a machine that has it.
12. **Health is Boot's `HealthIndicator`, contributor `clewTaskStore`** (Task 8).
    (updated 2026-12-19)
    - A `ClewTaskStoreHealthIndicator` bean, only when `spring-boot-health` is on the classpath,
      and switched off by Boot's own `management.health.clewtaskstore.enabled=false`
      (`@ConditionalOnEnabledHealthIndicator`). clew adds no property to turn it off.
    - The in-memory store is always UP and is never called.
    - Any other store is probed through the SPI, directly: `TaskStore.get(TaskIds.newId())`, a real
      read of the backend that finds nothing. The SPI gains no `ping`, so a third-party store is
      covered. Boot's own `db` and `redis` indicators still check the connection; this one checks
      that the store can read its tasks (table, key prefix, codec).
    - No timeout of its own: when the backend hangs, Boot's `db` or `redis` indicator in the same
      response hangs too, and Boot bounds no contributor.
    - A failure is DOWN with `error` set to the exception's simple class name only, never its
      message, which can hold a JDBC URL or a host: the response is often unauthenticated.
    - Details: `store` (`memory`, `redis`, `jdbc`, else the store's simple class name). Nothing
      else: no URL, key prefix, table name or count.
    - **stdio.** The indicator and the info contributor (Decision 13) are registered whatever the
      transport: they need Actuator, not a web server. A stdio app has no HTTP endpoint, so it
      reads them over JMX if it enables Boot's JMX exposure; that choice is Boot's and the
      application's. There is no indicator for the stdio transport itself: a process that
      answers is up, and a process whose standard input ended has exited.
13. **Info is Boot's `InfoContributor`, under `info.clew`** (Task 8), when `spring-boot-actuator`
    is present and `management.info.clew.enabled` (Boot's `@ConditionalOnEnabledInfoContributor`)
    is not false.
    - Keys: `protocolVersion` (`ProtocolVersion.CURRENT`); `server` (name and version, as in the
      banner); `tools`, `prompts`, `resources`, `resourceTemplates`, `completions` and `taskTools`
      as counts, never names; `transport` (the `BannerTransport` description: `Streamable HTTP at
      /mcp`, `stdio`, or `engine only`, as `ClewEngineAutoConfiguration` defaults it); `auth`
      (`oauth2` when `ClewOAuth2Properties` is a bean, else `none`); `tasks.store` (as in
      Decision 12). (updated 2026-12-19: the transport values are now the three real ones.)
    - Counts, not names, because `/actuator/info` is often exposed without authentication.
14. **Audit is an `ObservationHandler`; denials are already Spring Security's** (Task 8).
    (updated 2026-12-19)
    - **Calls.** `AuditingObservationHandler`, an `ObservationHandler<Observation.Context>` bean in
      autoconfigure, publishes an `AuditApplicationEvent` through `ApplicationEventPublisher` in
      `onStop` of a request context. The request context carries the caller's `ClewIdentity`.
      - Only `tools/call`, `prompts/get` and `resources/read` with a registered target are
        audited. A call naming nothing registered is a protocol error, not an access, and its name
        is client-chosen.
      - The resource target is the registered URI or URI template, never the expanded URI:
        template variables are arguments.
    - **Task state changes** come from the observations the engine already makes; there is no
      extra hook. Each is recorded only where the store's guard held, so it is reported once
      across the cluster, by the node that made it:
      - `working`: the `tools/call` request that created the task (`TaskRunner`'s `store.create`)
        and the `tasks/update` request that resumed it, which set the short task ID and the state
        on their request context;
      - `input_required`, `completed`, `failed` and `cancelled`: the `clew.task.round` outcome.
        Every `FAILED` settle in `TaskRunner` (the round, and the two failure paths at creation
        and claim) ends inside a round observation, and `failAbandoned` gets one of its own;
      - `cancelled` by `tasks/cancel`: the request context, set only when the cancel took effect.
      A claim or takeover is not a state change and is not reported.
    - A failing audit repository is not caught: Boot's own `AuditListener` does not guard it
      either, and it is the application's own code, not an attacker.
    - **Denials: nothing to build.** 7a already does it:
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
      Security's docs do. M9 changes no 7a class except making `ROLES_ALLOWED` public (Decision 8).
15. **Audit event types and data.** Boot convention: uppercase type names.
    - `MCP_TOOL_CALL`, `MCP_PROMPT_GET`, `MCP_RESOURCE_READ` and `MCP_TASK_STATE`.
    - Principal: `ClewIdentity.subject()`, or `anonymousUser` (Spring Security's anonymous name,
      as 7a's `IdentityAuthentications` rebuilds it) when anonymous; every stdio call is
      anonymous (§10a decision 4).
    - Call data: `name`; `outcome` (`success`, `tool_error` or `error`); `code` (the JSON-RPC code)
      when `error`; `issuer` when the identity has one. Never argument values, request IDs,
      tokens or claims. A `tool_error` is not an infrastructure failure, so the README notes that
      audit and the span's `error.type` describe it differently, as the semconv note asks.
    - Task data: `task` (the **short** ID, §9.3), `tool`, `state` (the wire name), and `issuer`.
    - Type names and keys are public constants in `ClewAuditEvents`.
16. **Audit is on by default, at no cost when nobody records.** (updated 2026-12-19)
    - `AuditingObservationHandler` is a bean only when `AuditApplicationEvent` is on the classpath,
      an `AuditEventRepository` bean exists, and Boot's `management.auditevents.enabled` is not
      false: the same conditions as Boot's `AuditListener`, so an event is published only when
      it will be stored. clew adds no property.
    - Boot adds `ObservationHandler` beans to its `ObservationRegistry`; nothing clew-specific
      composes them.
    - The auto-configuration runs after Boot's `AuditAutoConfiguration`, so
      `spring-boot-actuator-autoconfigure` is an optional compile-scope dependency.
17. **stdio is native-capable** (James, 2026-12-19). (new 2026-12-19)
    - MCP clients launch servers as commands, so a native stdio binary is a main use case:
      startup time matters most there.
    - M9 builds one in CI and runs the stdio subprocess tests against it: `StdioOutputGuard`
      running from `spring.factories`, `spring.main.web-application-type=none` from the guard's
      default, logs on standard error only, and exit 0 when standard input ends (Task 4).
18. **The native stdio binary is `clew-stdio-it`'s app; the examples stay JVM-only.**
    (new 2026-12-19)
    - `clew-stdio-it` holds the tests M8 named (`StdioProcessIT`) and the tools they need
      (`block`, `chatty`, `countdown`). `examples/stdio` has none of them, so building it as
      well would add an image and prove nothing new.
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
19. **No encoded-bytes cache for guarded lists** (7a Decision 9's deferral). (updated 2026-12-19)
    - clew is sessionless, so every `tools/list` pays the gates. 7a measured about 0.4 µs per
      gated entry with simple expressions: about 80 µs for a 200-tool list, far below one network
      round trip. The cache would need a transport seam for pre-encoded results in both
      transports.
    - Task 9 measures 200 guarded tools with the costliest gates the smoke app has (an `@bean`
      reference plus `hasAuthority`, and JSR-250 on some entries). If one list costs more than
      1 ms, stop and ask James; otherwise record the numbers and close the item.
20. **Native builds come before observability, and hints follow failures.** (new 2026-12-19)
    - The spike cleared methodical, Specular and core victools. The open risks are networknt
      with clew's dialect and `BudgetedPatterns`, the victools Jakarta and Swagger modules,
      method security without `@EnableMethodSecurity`, migratory over Liquibase, Lettuce and the
      stdio guard. Upstream fixes have the longest lead time, so the images are built first.
    - Tasks 2–4 build the images and record every failure; Task 5 fixes them, each with one hint
      test. No hint is written for a failure nobody saw, except Decision 8's silent ones.
    - Observability (Tasks 6–8) lands afterwards; Task 8 adds its native scenarios, and the gate
      rebuilds every image.

## Not in M9 (updated 2026-12-19)

None of these is native or observability work.
- **To 9b (the simplification review), as code-shape questions:**
  - 7a M2, one home for the task-tool rule (moves code out of the engine and deletes
    `HandlerGate.argumentDependent()`);
  - 7a M5, one bad expression fails a whole list: it fails closed, and a missing `@bean` already
    fails loudly on the first list, so per the agent rule it guards only a misconfiguration;
  - 7a M7, inheritable thread-locals on stdio: documented as unsupported; 9b decides whether
    `.inheritInheritableThreadLocals(false)` is worth a line;
  - refusing `MODE_GLOBAL` at startup instead of documenting it;
  - 7a ledger minors T1, T2, T4 M4 and T4 M6.
- **To M10 (before 1.0):** mocapi §13's end-to-end soak script. Its own rating is "before 1.0",
  and parallel `curl` gives weak percentiles; M10 does it with a pinned load tool.
- **After 1.0:** `@AuthorizeReturnObject` through `AuthorizationProxyFactory` (a feature;
  startup fails with the fix named today).
- **Closed, no action:** the AOP Alliance bridge (dropped, methodical#35) and 7a M8 (the double
  gate evaluation on `resources/read`, accepted).
- **Into M9 after all:** 7a T5 (benchmark like-with-like), in Task 9, because Task 9 edits the
  same benchmark.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines. The `native` profiles are not
  part of `-Pci`, and `-Pci` never needs GraalVM.
- Lean, fast and stable: no sleeps in tests. `clew-engine`'s only new dependency is
  `micrometer-observation`.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names, `@Nested` and
  `@DisplayNameGeneration(ReplaceUnderscores.class)`, and no mocks. Hint tests use
  `RuntimeHintsPredicates`.
- Each module covers itself at ≥95% of lines. `clew-native-smoke` is a fixture app like
  `clew-conformance`: `sonar.coverage.exclusions` `**/*`, no deploy, no SBOM. `clew-stdio-it`
  keeps its fixture settings when it gains main classes.
- `clew-api` changes are additive. Engine public records and constructors gain overloads, not
  breaking changes.
- Two mappers: user-typed values (elicited answers, step results, error data) bind through the
  app's `JsonMapper`; hints never change which mapper reads what.
- While iterating, run targeted tests (`-o -pl <module> test -Dtest=<Class>
  -Dsurefire.failIfNoSpecifiedTests=false`); module `-Pci verify` once per task; the full reactor
  only at the gate, one build at a time.
- Native commands never run `-pl X verify` against snapshots left by an earlier `package`: build
  with `-am install`, or run one `-am verify`, as each task spells out.
- Sonar: zero issues at the gate (S5778, S1192, S1181, at most 7 parameters).
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi (`~/IdeaProjects/mocapi`) is prior art only, never copied verbatim. Never open
  `~/IdeaProjects/ripcurl`.
- Conformance must still pass on the JVM, and every expected-failures file is unchanged.
- Workflows: least privilege (`contents: read`), actions pinned by SHA, license header.

## Review Focus

1. **A client sends a `tools/call` for an unregistered tool name, or an unknown method, with a
   long random name.** No new meter or tag value appears: `gen_ai.tool.name=none` and
   `mcp.method.name=_OTHER`. Task 6 has `client_chosen_names_never_become_tag_values`.
2. **A task runs and fails with logging at DEBUG.** No log line, MDC value or observation key
   holds the full task ID, only `TaskIds.shortId`. Task 6 has
   `the_full_task_id_never_reaches_mdc_or_the_observation`.
3. **The application puts its own MDC keys (or a tracer's `traceId`) in place before a request.**
   They are still there after the request, and clew's keys are gone. Task 6 has
   `previous_mdc_values_are_restored`.
4. **A native app with an elicitation type, a `TypeRef` step and error data used only in a
   handler body.** With `@RegisterReflectionForBinding` they work. Without it, GraalVM's error
   names the type (Decision 6; clew adds none). Tasks 3 and 4 cover the working path natively over
   HTTP and stdio, and Task 3's evidence runs showed the failing path.
5. **The Prometheus registry with tool calls that succeed, fail with `-32602` and return
   `isError`.** All three are recorded under one meter name with identical tag keys. Task 6 has
   `every_outcome_has_the_same_tag_keys`, using `SimpleMeterRegistry` plus
   `DefaultMeterObservationHandler`.
6. **A store that fails while `/actuator/health` is polled.** It is DOWN, and its details name no
   host, URL or password. Task 8 has `a_failure_reports_the_class_not_the_message`.
7. **A tool called with a secret in its arguments, by a signed-in user, with an
   `InMemoryAuditEventRepository`.** One `MCP_TOOL_CALL` is stored with the user's subject, and no
   argument value appears anywhere in the event. Task 8 has
   `a_call_is_audited_without_its_arguments`.
8. **A client that sends trace context only in `_meta`, over stdio.** The server span is a child
   of the client's span. Task 6 has `a_meta_traceparent_becomes_the_parent`.
9. **A native stdio binary whose handler, or a library, prints to `System.out`.** Standard output
   still carries only JSON-RPC lines, and the print lands on standard error. Task 4 runs
   `stdout_carries_only_protocol_messages` against the binary.

---

### Task 1: Minimal AOT hints (Decisions 1, 5–8)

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
  - `autoconfigure/security/MethodSecurityHandlerAccess.java`: `ROLES_ALLOWED` becomes public;
  - `engine/replay/ElicitationShapes.java`, `engine/replay/Round.java` (step decode),
    `engine/handler/internal/HandlerContext.java` and `engine/handler/HandlerFailures.java`
    (error data): the native-only error of Decision 6, through a new
    `engine/internal/NativeImage.java` with `static boolean inImage()` and
    `static IllegalStateException missingBinding(Type type, Exception cause)` (deleted in Task 5,
    per Decision 6's update; `inImage()` stays for the prompt-template advice);
  - `autoconfigure/prompt/PlaceholderPromptTemplates.java`: add the native advice to `load`'s
    missing-resource message.
- Test: `.../autoconfigure/ClewHandlerAotProcessorTest.java`, `.../aot/ClewRuntimeHintsTest.java`
  and `clew-engine/src/test/java/org/jwcarman/clew/engine/internal/NativeImageTest.java`.

**Interfaces:**
- Produces: `ClewHandlerAotProcessor`, which contributes the following for each bean whose user
  class has handler methods:
  - `ExecutableMode.INVOKE` on each handler method;
  - `BindingReflectionHintsRegistrar` on each generic parameter type, resolved against the bean's
    user class (so a handler inherited from `Base<T>` gets `T`'s binding), except `ClewContext`,
    `StepKey` and header-bound `String`s;
  - the same on the return type, unwrapping `Optional` and `CompletionStage` as the result
    mapper does;
  - a resource hint for `@ClewTool(inputSchema)`.

- [ ] **Step 1: Write the failing tests:**
  - `handler_methods_get_invoke_hints`, covering a tool, a prompt, a resource, a resource
    template and a completion handler;
  - `parameter_and_return_types_get_binding_hints`: a nested record, a `List<Record>` and an
    `Optional<Record>`;
  - `inherited_generic_handler_gets_resolved_binding_hints`: `Child extends Base<Receipt>` whose
    inherited tool takes and returns `T`; `Receipt` has binding hints;
  - `input_schema_files_get_resource_hints`;
  - `a_bean_with_no_handlers_contributes_nothing`, so the processor returns null;
  - `every_model_type_has_binding_hints`: the test lists `org.jwcarman.clew.model` itself and
    asserts each type;
  - `present_probed_names_are_registered`: each name in `KNOWN_ANNOTATIONS`, `MARKERS` and
    `ROLES_ALLOWED` that is on the test class path has a type hint;
  - `prompts_pattern_is_registered`;
  - `a_missing_binding_hint_names_the_type`, which sets and clears
    `org.graalvm.nativeimage.imagecode` in a `try/finally`;
  - `off_image_errors_are_unchanged`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.** Nothing else: further hints wait for a native failure (Decision 20).
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-engine,clew-spring-boot-autoconfigure verify`.
  Expected: PASS, and `WithoutAnnotationJarsTest` is still green.
- [ ] **Step 5:** Amend design §7 "Build-time schemas" and §13 per Decision 1. Commit as
  `feat(aot): runtime hints for handlers, model types and templates`.

### Task 2: Native conformance image and workflow (Decisions 9, 11)

**Files:**
- Modify:
  - root `pom.xml` `pluginManagement`: `native-maven-plugin` 1.1.21, with
    `<metadataRepository><enabled>true</enabled></metadataRepository>`;
  - `clew-conformance/pom.xml`: a `native` profile with `spring-boot-maven-plugin` `process-aot`
    and `native-maven-plugin` `compile-no-fork`, `imageName` `clew-conformance`;
  - `clew-conformance/run-conformance.sh`: when `CLEW_CONFORMANCE_BINARY` is set, it skips the
    jar build and starts that binary with the same application arguments.
- Create `.github/workflows/native.yml` with the `native-conformance` job.

- [ ] Build: run `native-image --version` (Decision 11), then
  `./mvnw -Pnative -pl clew-conformance -am package -DskipTests`. Expected:
  `clew-conformance/target/clew-conformance` exists. Record the build time and binary size.
- [ ] Run `CLEW_CONFORMANCE_BINARY=clew-conformance/target/clew-conformance CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`.
  Record every difference from the JVM run's pass and fail counts in the task report, for Task 5.
  The conformance app has neither `jakarta.validation-api` nor `swagger-annotations`, so this is
  also the native "annotation jars absent" check of 6c.
- [ ] Write the workflow (Decision 9): `on: push: main` and `workflow_dispatch`,
  `permissions: contents: read`, setup-graalvm and setup-node, then the build and the script with
  `CLEW_CONFORMANCE_BINARY`. On failure, upload the app log as an artifact.
- [ ] Confirm `./mvnw -Pci clean verify` neither runs AOT nor needs GraalVM. Commit as
  `build: native conformance image and workflow`.

### Task 3: `clew-native-smoke`: stores, validation, security and body-only types (Decisions 6, 10)

**Files:**
- Create `clew-native-smoke/` (an unpublished app module, listed after `clew-conformance` in the
  root `<modules>`).
  - `pom.xml`: `clew-streamable-http-spring-boot-starter` (it brings webmvc),
    `clew-stdio-spring-boot-starter`, `clew-oauth2`, `clew-task-jdbc` plus H2,
    `clew-task-redis`, `jakarta.validation-api`, `swagger-annotations` and
    `jakarta.annotation-api`; a `native` profile whose `process-aot` `<profiles>` is
    `${native.store}` (default `jdbc`).
  - `src/main/java/org/jwcarman/clew/smoke/`:
    - `SmokeApp.java`, with a `JwtAuthenticationConverter` bean whose authorities come from
      `scope` with the prefix `PERM_`, and a `smokePolicy` bean with `boolean open()`;
    - `SmokeTools.java`:
      - a `@ClewTask` tool with two steps: the second returns a `Receipt` record named only in
        the body, and the first uses `new TypeRef<List<Receipt>>(){}`;
      - a tool that elicits an `Answer` record named only in the body: an enum component, a
        `@ClewParam(title = ...)` component and a `@Size(max = 8)` component;
      - `check_in(@Pattern(regexp = "[a-z]+", flags = CASE_INSENSITIVE) String code,
        @Schema(maxLength = 8) String label, @Nullable String note)`;
      - `refuse()`, which throws `SmokeException`;
    - `SmokeErrors.java`: a `ClewExceptionTranslator<SmokeException>` bean whose `TranslatedError`
      carries a `Problem` record as data;
    - `SmokeCatalog.java`: `abstract class Catalog<T>` with a `@ClewTool` method taking and
      returning `T`, and the bean `ReceiptCatalog extends Catalog<Receipt>`;
    - `SmokeGuardedTools.java`: `read_note` (`@Secured("PERM_smoke:read")`), `write_note`
      (`@PreAuthorize("hasAuthority('PERM_smoke:write') and @smokePolicy.open()")`), `sign`
      (`@PreAuthorize("#signer == authentication.name")`), `whoami`
      (`@PostAuthorize("returnObject == authentication.name")`), `audit_log`
      (`@RolesAllowed("AUDITOR")`, which no token has), and `seal`, a `@ClewTask` with
      `@PreAuthorize("hasAuthority('PERM_smoke:write')")`;
    - `SmokePrompts.java`: a prompt that `load`s `prompts/greeting.txt`;
    - `SmokeBindings.java`: `@RegisterReflectionForBinding({Receipt.class, Answer.class,
      Problem.class})`.
  - `src/main/resources/`: `application.properties` (`clew.tasks.store=memory`; OAuth2 with
    `public-key-location: ${CLEW_SMOKE_PUBLIC_KEY}`; `clew.oauth2.identity-claims=scope`),
    `application-jdbc.properties`, `application-redis.properties` and `prompts/greeting.txt`.
  - `src/test/java/org/jwcarman/clew/smoke/`:
    - `SmokeScenarios.java`: plain JDK `HttpClient` checks against a base URL and a token
      signer;
    - `JvmSmokeIT.java`: `@SpringBootTest(RANDOM_PORT)` on the in-memory store, which generates
      the key pair with Nimbus and uses `@DynamicPropertySource`;
    - `NativeSmokeIT.java`: `@EnabledIfSystemProperty(named = "clew.smoke.url", matches = ".+")`,
      which reads the private key path from `clew.smoke.private-key` and the binary's log from
      `clew.smoke.log`.
  - `native-smoke.sh <store>`: generates the key pair with openssl; starts
    `target/clew-native-smoke --spring.profiles.active=<store> --server.port=8092 --server.address=127.0.0.1`
    with its output in `target/native-smoke.log`; waits until it is ready; then runs
    `./mvnw -o -pl clew-native-smoke verify -Dit.test=NativeSmokeIT -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false`
    with the three properties.
- Modify `native.yml`: the `native-smoke` matrix `store: [jdbc, redis]`, with a `redis` service
  container for the redis leg. Each leg runs
  `./mvnw -Pnative -Dnative.store=<store> -pl clew-native-smoke -am install -DskipTests`, then
  `clew-native-smoke/native-smoke.sh <store>`.

**Interfaces:** `SmokeScenarios(URI mcp, Function<String, String> bearerFor)`, where the argument
is the token's space-separated `scope`. Each scenario method below is called by both ITs.

- [ ] **Step 1: Write the scenarios:**
  - `unauthenticated_calls_get_401_with_resource_metadata`;
  - `a_task_with_steps_completes`: `tools/call` returns a task; poll `tasks/get` until
    `completed`, within 10 s at most and polled every 100 ms; the result holds the `Receipt`
    fields and the `TypeRef` step's list;
  - `an_elicitation_round_trips`: input-required, whose form has the enum's values, the title
    and `maxLength: 8`; then a retry with `requestState` and the answer; then a result echoing
    `Answer`;
  - `an_invalid_elicitation_answer_is_refused`: a 9-character answer is refused with the code and
    message `JvmSmokeIT` shows (copy them from the JVM run when writing the assertion);
  - `annotation_keywords_validate_and_appear_in_the_schema`: `check_in`'s schema has `pattern`,
    `maxLength: 8` and a nullable `note`; `code: "ABC"` passes (the flag), `code: "ab1"` is
    `-32602`;
  - `a_translated_error_carries_its_data`: `refuse` returns the translator's code with `Problem`'s
    fields as `data`;
  - `an_inherited_generic_tool_binds`: `ReceiptCatalog`'s tool round-trips a `Receipt`;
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
  passes, and `NativeSmokeIT` is skipped.
- [ ] **Step 3:** Build and run natively for `jdbc` (and `redis` if Docker is running), with the
  two commands above. Record every failure in the task report, for Task 5.
- [ ] **Step 4:** Commit as `test: native smoke app for stores, validation, security and body-only types`.

### Task 4: Native stdio binary (Decisions 17–18)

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
- Modify `clew-stdio-it/src/test/java/org/jwcarman/clew/stdio/it/StdioProcessIT.java`: when the
  system property `clew.stdio.binary` is set, `Server` launches that file with only the
  application arguments (no `java`, `-XX:TieredStopAtLevel=1` or `-cp`); otherwise `java -cp` as
  today.
- Modify `native.yml`: the `native-stdio` job runs one command,
  `./mvnw -Pnative -pl clew-stdio-it -am verify -Dit.test=StdioProcessIT -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dclew.stdio.binary=$PWD/clew-stdio-it/target/clew-stdio-it`
  (the image is built in `package`, before failsafe runs).

- [ ] **Step 1: Write the failing assertion.** In `a_piped_request_is_answered_then_the_process_exits`,
  also assert that standard error contains `· stdio` and not `Tomcat started`.
- [ ] **Step 2:** Run `./mvnw -o -pl clew-stdio-it verify -Dit.test=StdioProcessIT`. Expected:
  FAIL until the move and the webmvc dependency are in, then PASS on the JVM. If
  `StdioSpringBootTestTest` now starts a mock web context, give it `webEnvironment = NONE`.
- [ ] **Step 3:** Run the `native-stdio` command above locally. Record every failure for Task 5.
  The tests that carry the M8 items:
  - `stdout_carries_only_protocol_messages`: the guard ran from `spring.factories` (the
    `chatty` print is on standard error) and logs reach standard error only;
  - `a_piped_request_is_answered_then_the_process_exits`: exit 0 when standard input ends, and
    AOT saw the guard's `web-application-type=none` default;
  - `a_blocked_call_is_cut_off_at_the_grace`: `--clew.stdio.shutdown-grace=1s` binds;
  - `an_elicitation_round_trip_with_request_state` and `a_task_is_created_polled_and_completed`.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-stdio-it verify`. Commit as
  `test: native stdio binary and its subprocess tests`.

### Task 5: Fix the gaps the native runs found (Decisions 5, 20)

**Files:** a registrar and a hint test for each gap Tasks 2–4 recorded, in the module that owns
the type (Decision 5), plus the resources already known to be needed:
- `clew-task-jdbc/src/main/java/org/jwcarman/clew/task/jdbc/JdbcTaskStoreRuntimeHints.java` with
  `META-INF/spring/aot.factories`: `org/jwcarman/clew/task/jdbc/*` and
  `META-INF/migratory.properties`. Test: `JdbcTaskStoreRuntimeHintsTest`
  (`changelog_and_schema_scripts_are_resources`, `migratory_descriptor_is_a_resource`).
- If `a_bean_reference_is_evaluated` failed natively: in `ClewMethodSecurityAutoConfiguration`, a
  `static @Bean @ConditionalOnMissingBean(PrePostAuthorizeHintsRegistrar.class)
  SecurityHintsRegistrar clewPrePostAuthorizeHints()` returning Spring Security's
  `new PrePostAuthorizeHintsRegistrar()`, tested by `pre_post_authorize_hints_are_contributed`.

- [ ] **Step 1:** For each recorded failure, write the hint test that fails, then the hint. A gap
  inside a library follows Decision 5's rule: stop and ask where it says to.
- [ ] **Step 2:** Re-run all three native runs (Tasks 2–4) until every one is green.
- [ ] **Step 3:** Fill in the "Proven by" column below from the green runs. An item that needed no
  hint says "needs no hint, proven by `<test>`".
- [ ] **Step 4:** Run `./mvnw -Pci -pl <the modules touched> verify`. Commit as
  `feat(aot): hints for the gaps the native runs found`.

| Carry-over | Proven by |
|---|---|
| Elicitation and step types (M3, Decision 6) | Task 3 `an_elicitation_round_trips`, `a_task_with_steps_completes`; Task 4 `an_elicitation_round_trip_with_request_state` |
| Prompt-template `load` (M6) | Task 3 `a_template_prompt_renders` |
| `Nullability` `Class.forName` (6b) | Task 1 hint; Task 3 `annotation_keywords_validate_and_appear_in_the_schema` (the nullable `note`) |
| OAuth2: the `ClewOAuth2Settings` binding, `AudienceCheckingJwtDecoder`, the metadata customizer, claim normalization; KeycloakIT JVM-only (M7) | Task 3 `unauthenticated_calls_get_401_with_resource_metadata` and every token scenario |
| mocapi §7: `inputSchema` files, templates, Liquibase, `requestState` and journal, task JSON, elicit and step types | Task 2 conformance; Task 3 on `jdbc` and `redis` |
| networknt validator, custom dialect, `BudgetedPatterns` (6c) | Task 3 `annotation_keywords_validate_and_appear_in_the_schema`, `an_invalid_elicitation_answer_is_refused` |
| victools Jakarta and Swagger modules, `AnchoredJakartaModule`, `JakartaPatterns` flags (6c) | Task 3 (jars present); Task 2 conformance (jars absent) |
| `ElicitationShape` reflection on elicited records (6c) | Task 3 `an_elicitation_round_trips` (the `Answer` record) |
| SpEL and the managers: `@PreAuthorize`, `@PostAuthorize`, `@Secured`, JSR-250, `@bean` (7a) | Task 3 security scenarios |
| Synthetic `Jwt` and the app's `JwtAuthenticationConverter` (7a) | Task 3 `a_task_run_rebuilds_the_jwt_caller` |
| Guarded-list cache (7a) | Task 9 (Decision 19) |
| `StdioOutputGuard` from `spring.factories`, its `DeferredLogFactory` constructor, no build-time stream (M8) | Task 4 `stdout_carries_only_protocol_messages` |
| `ClewStdioProperties`, `StdioSettings` and exit 0 at end of input (M8) | Task 4 `a_blocked_call_is_cut_off_at_the_grace`, `a_piped_request_is_answered_then_the_process_exits` |
| `StdioProcessIT` against the binary (M8) | Task 4 |
| `clew.stdio.enabled` read at run time (M8) | Decision 10; README in Task 10 |
| Both modules: HTTP only, one INFO line (M8) | Task 3 `both_starters_serve_http_and_log_stdio_off_once` |
| `web-application-type=none` default under AOT (M8) | Task 4 `a_piped_request_is_answered_then_the_process_exits` |
| `System.setOut` and `FileDescriptor.out` (M8 plan) | Task 4 `stdout_carries_only_protocol_messages` |

### Task 6: Observations and MDC in the engine (Decisions 2–4)

**Files:**
- Modify `clew-engine/pom.xml`: `io.micrometer:micrometer-observation` (compile);
  `micrometer-observation-test`, `micrometer-core` and `micrometer-tracing-test` (test).
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/`:
  `ClewObservations.java`, `ClewRequestObservationContext.java`,
  `ClewTaskObservationContext.java`, `ClewRequestObservationConvention.java`,
  `DefaultClewRequestObservationConvention.java`, `ClewTaskObservationConvention.java`,
  `DefaultClewTaskObservationConvention.java`, `ClewMdc.java`, `package-info.java`.
- Modify (paths under `clew-engine/src/main/java/org/jwcarman/clew/engine/`):
  - `ClewEngine.java`: a 3-argument constructor and the observation and MDC in `handleRequest`;
  - `dispatch/MethodHandler.java`: the `observedTarget` default;
  - `tool/ToolHandlers.java`, `prompt/PromptHandlers.java` and `resource/ResourceHandlers.java`:
    implement `observedTarget`;
  - `replay/Round.java`: `Services` gains `observations`, and `step` is observed;
  - `task/TaskRunner.java`: `runAndSettle` and `failAbandoned` are observed; `store.create` and
    the resume set the short task ID and `working` on the current request context;
  - `task/wire/TaskHandlers.java`: a successful `tasks/cancel` sets the short task ID and
    `cancelled` on the current request context.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java` and
  `ClewMdcTest.java`, with `TestObservationRegistry`.

**Interfaces (produced):**
- `public record ClewObservations(ObservationRegistry registry, ClewRequestObservationConvention
  request, ClewTaskObservationConvention task)`; `static ClewObservations NOOP`
  (`ObservationRegistry.NOOP`, no custom conventions); a null convention means the default.
- `public final class ClewRequestObservationContext extends ReceiverContext<JsonNode>`: the
  carrier is the request's `_meta` (`traceparent`, `tracestate`, `baggage`); getters for method,
  registered target (nullable), resource URI, request ID, protocol version, `ClewIdentity`,
  `networkTransport`, error code, `isError`, and the task change (`shortTaskId`, `TaskState`),
  both nullable.
- `public final class ClewTaskObservationContext extends Observation.Context`: `enum Kind {
  ROUND, STEP }`, tool name, short task ID, owner `ClewIdentity`, step name, outcome.
- `ClewRequestObservationConvention extends ObservationConvention<ClewRequestObservationContext>`
  and `ClewTaskObservationConvention extends ObservationConvention<ClewTaskObservationContext>`,
  with defaults that produce Decision 3's names and keys.
- `public final class ClewMdc`: constants `METHOD = "mcp.method"`, `REQUEST_ID =
  "mcp.request.id"`, `TOOL = "mcp.tool"`, `EXECUTION_ID = "mcp.execution.id"`, `TASK_ID =
  "mcp.task.id"`; `static AutoCloseable with(Map<String, String> values)`, which restores each
  key's previous value on close.
- `MethodHandler.observedTarget(JsonNode params)` is a default returning `Optional.empty()`.
  Tools and prompts return the registered name; resources the registered URI or template.
- `ClewEngine(MethodRegistry, JsonNode serverInfo, ClewObservations observations)`; the existing
  constructors pass `ClewObservations.NOOP`.
- `Round.Services` gains a fifth component, `ClewObservations observations`, and keeps the
  4-argument constructor, which defaults to `NOOP`.

- [ ] **Step 1: Write the failing tests.** In `ObservationTest`, one `@Nested` class per kind:
  - `a_request_is_observed_once_with_method_and_target`: `tools/call` of the registered `echo`
    gives one `mcp.server.operation.duration` observation, contextual name `tools/call echo`,
    `mcp.method.name=tools/call`, `gen_ai.tool.name=echo`, `gen_ai.operation.name=execute_tool`,
    `gen_ai.prompt.name=none`, `error.type=none`, `network.transport=tcp`;
  - `client_chosen_names_never_become_tag_values`: an unknown method is `_OTHER`, an unregistered
    tool `none`;
  - `a_json_rpc_error_sets_error_type_and_status_code`: `"-32602"` for both;
  - `an_is_error_result_sets_tool_error`;
  - `an_internal_failure_sets_error_type_and_the_error`: `"-32603"`, and the observation's error
    is the exception;
  - `every_outcome_has_the_same_tag_keys` (`SimpleMeterRegistry` plus
    `DefaultMeterObservationHandler`);
  - `a_meta_traceparent_becomes_the_parent`: with `SimpleTracer` and a
    `PropagatingReceiverTracingObservationHandler` whose test `Propagator` reads `traceparent`
    through the context's getter, the finished span is SERVER and its parent is the `_meta` one;
  - `the_request_id_and_resource_uri_are_sanitised`: a 500-character ID with control characters
    gives ≤64 characters with none; a resource URI with control characters has none;
  - `resource_target_is_the_template_not_the_uri`;
  - `request_context_carries_the_identity`;
  - `only_executed_steps_are_observed`: a two-round replay runs step `a` once, and only one
    `clew.step` is recorded across both rounds;
  - `a_task_round_records_tool_short_id_and_outcome`: outcome `completed`, and the task ID has
    8 characters;
  - `task_changes_are_on_the_observations`: a two-step task that elicits once shows `working`
    (the `tools/call`), `input_required` (round), `working` (the `tasks/update`), `completed`
    (round), in that order; `tasks/cancel` shows `cancelled`; a second `tasks/cancel` of the same
    task shows no change; an abandoned task's `failAbandoned` round is `failed`; a takeover claim
    shows no change;
  - `the_full_task_id_never_reaches_mdc_or_the_observation`.

  In `ClewMdcTest`:
  - `mdc_is_set_while_the_handler_runs`: the handler reads `MDC.get("mcp.tool")` as `echo`;
  - `previous_mdc_values_are_restored`: with `traceId=t1` and `mcp.method=outer` set before, both
    are unchanged afterwards;
  - `mdc_is_restored_when_the_handler_throws`.
- [ ] **Step 2:** Run `./mvnw -o -pl clew-engine test -Dtest='ObservationTest,ClewMdcTest'`.
  Expected: compile failure, then FAIL.
- [ ] **Step 3: Implement.**
  - `ClewEngine.handleRequest` starts the observation with
    `Observation.createNotStarted(custom, DEFAULT, () -> context, registry)`, opens its scope and
    the MDC before `dispatch`, and sets the error code or `isError` from the final response.
  - Handlers reach the current request context through
    `registry.getCurrentObservation().getContextView()`, which is null-safe under `NOOP`.
  - `mcp.execution.id` joins the MDC once `Replay.begin` knows the round's execution ID. It is
    not secret: §8.4 sends it downstream.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-engine verify`. Expected: PASS, with engine coverage
  ≥95%.
- [ ] **Step 5:** Commit as `feat(engine): Micrometer observations and MDC keys`.

### Task 7: Boot wiring for observations (Decisions 2–3)

**Files:**
- Modify:
  - `ClewEngineAutoConfiguration`: build `ClewObservations` from
    `ObjectProvider<ObservationRegistry>` (else `NOOP`) and the optional convention beans, and pass
    it to the engine and `Round.Services`;
  - autoconfigure `pom.xml`: `spring-boot-micrometer-observation`, `micrometer-core` and
    `micrometer-observation-test` at test scope; `micrometer-core` optional for the `MeterFilter`.
- Create `.../autoconfigure/observation/ClewMetricsAutoConfiguration.java`: the
  `clewOperationDurationBuckets` `MeterFilter` bean, `@ConditionalOnClass(MeterFilter.class)`,
  `@ConditionalOnMissingBean(name = "clewOperationDurationBuckets")`; `package-info.java`; an
  `AutoConfiguration.imports` line.
- Test: `.../observation/ClewObservationAutoConfigurationTest.java`, with
  `ApplicationContextRunner`.

- [ ] **Step 1: Write the failing tests:** `no_registry_means_noop`;
  `a_registry_is_used_by_the_engine`; `a_user_convention_replaces_the_default`;
  `the_duration_histogram_has_the_advisory_buckets` (the 14 boundaries of Decision 3);
  `an_application_bucket_filter_wins`.
- [ ] **Step 2:** Run them. Expected: FAIL. Implement. `ClewHttpController`'s
  `ContextSnapshotFactory` already carries the observation scope onto the request thread; check
  that no change is needed there.
- [ ] **Step 3:** Run `./mvnw -Pci -pl clew-spring-boot-autoconfigure verify`, then
  `CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh`. Expected: PASS, with
  conformance unchanged.
- [ ] **Step 4:** Commit as `feat: Boot wiring for clew observations and duration buckets`.

### Task 8: Health, info and audit, with native scenarios (Decisions 12–16)

**Files:**
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/actuate/`:
  `ClewTaskStoreHealthIndicator.java`, `ClewInfoContributor.java`, `ClewAuditEvents.java`,
  `AuditingObservationHandler.java`, `package-info.java`.
- Create `.../autoconfigure/ClewActuatorAutoConfiguration.java`, beside
  `ClewEngineAutoConfiguration`, because it reads the package-private `ClewHandlerScanner.Identity`
  bean.
- Modify:
  - autoconfigure `pom.xml`: `spring-boot-health`, `spring-boot-actuator` and
    `spring-boot-actuator-autoconfigure` optional at compile scope; `AutoConfiguration.imports`;
  - `clew-native-smoke`: `spring-boot-starter-actuator`; an `InMemoryAuditEventRepository` bean in
    `SmokeApp`; `management.endpoints.web.exposure.include=health,info,metrics,auditevents` and
    `management.endpoint.health.show-details=always` (the app listens on loopback only).
- Test: in `.../autoconfigure/actuate/`: `ClewTaskStoreHealthIndicatorTest.java`,
  `ClewInfoContributorTest.java`, `AuditingObservationHandlerTest.java`; and
  `.../autoconfigure/ClewActuatorAutoConfigurationTest.java`.

**Interfaces:**
- Consumes: Task 6's `ClewRequestObservationContext` and `ClewTaskObservationContext`;
  `BannerTransport`; the registries.
- Produces:
  - `ClewTaskStoreHealthIndicator(TaskStore store)`;
  - `ClewInfoContributor(...)` over the registries, `BannerTransport`, the server's
    `Implementation` (from `ClewHandlerScanner.Identity.serverInfo()`, read by the
    auto-configuration) and the store;
  - `ClewAuditEvents`: `TOOL_CALL = "MCP_TOOL_CALL"`, `PROMPT_GET = "MCP_PROMPT_GET"`,
    `RESOURCE_READ = "MCP_RESOURCE_READ"`, `TASK_STATE = "MCP_TASK_STATE"`, and the data keys
    `NAME`, `OUTCOME`, `CODE`, `ISSUER`, `TASK`, `TOOL`, `STATE`;
  - `AuditingObservationHandler(ApplicationEventPublisher publisher)`, supporting both clew
    context types.

- [ ] **Step 1: Write the failing tests**, with `ApplicationContextRunner` and an
  `InMemoryAuditEventRepository`:
  - `ClewTaskStoreHealthIndicatorTest`: `memory_is_up_without_a_call` (a counting fake store);
    `a_reachable_store_is_up_with_its_name`; `a_failure_reports_the_class_not_the_message` (the
    fake throws with `"jdbc:postgresql://secret"`; the details hold `IllegalStateException` and no
    `secret`).
  - `ClewInfoContributorTest`: `info_has_counts_not_names`; `transport_and_auth_are_reported`
    (`Streamable HTTP at /mcp`, `oauth2`); `stdio_transport_is_reported` (`stdio`, `none`);
    `no_transport_is_engine_only`.
  - `AuditingObservationHandlerTest`: `a_call_is_audited_without_its_arguments` (a tool called with
    `{"password":"hunter2"}`: one `MCP_TOOL_CALL`, principal the subject, data `name`, `outcome
    success`, `issuer`, and `hunter2` absent from `event.toString()`);
    `a_tool_error_is_outcome_tool_error`; `a_json_rpc_error_records_its_code`;
    `prompts_and_resources_have_their_own_types`; `an_unregistered_name_is_not_audited`;
    `anonymous_is_anonymous_user`; `task_changes_are_audited_with_the_short_id`.
  - `ClewActuatorAutoConfigurationTest`: `no_repository_means_no_audit_handler`;
    `boots_auditevents_property_turns_it_off`; `without_actuator_nothing_is_registered`
    (`FilteredClassLoader` over `AuditApplicationEvent`, `HealthIndicator` and `InfoContributor`);
    `boots_health_and_info_switches_are_honoured`;
    `health_and_info_register_without_a_web_server` (a non-web runner, as for stdio).
- [ ] **Step 2:** Run `./mvnw -o -pl clew-spring-boot-autoconfigure test -Dtest='Clew*Test,AuditingObservationHandlerTest'`.
  Expected: FAIL. Implement.
- [ ] **Step 3: Add the native scenarios** to `SmokeScenarios`:
  - `health_reports_the_store`: `clewTaskStore` is UP with `store` equal to the leg's store
    (`memory` on the JVM), which also proves Decision 10's run-time profile;
  - `info_has_clew_counts`;
  - `a_call_records_an_observation_metric`: `/actuator/metrics/mcp.server.operation.duration`
    exists after a call;
  - `a_call_is_audited`: `/actuator/auditevents?type=MCP_TOOL_CALL` holds the call.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-engine,clew-spring-boot-autoconfigure,clew-native-smoke -am verify`
  and the JVM conformance on port 8091. Expected: PASS, coverage ≥95%, conformance unchanged.
  Run the `jdbc` native smoke (Task 3's commands) if `native-image` is present; the gate runs both
  legs in CI.
- [ ] **Step 5:** Commit as `feat(actuate): task store health, info contributor and audit events`.

### Task 9: Profiling-pass carry-overs (M5, tasks review, 7a)

**Files:**
- `clew-engine/src/main/java/org/jwcarman/clew/engine/task/TaskJson.java`;
- `clew-task-jdbc/src/main/java/org/jwcarman/clew/task/jdbc/JdbcTaskStore.java`;
- `clew-task-multinode/src/test/java/org/jwcarman/clew/multinode/MultiNodeIT.java`;
- `clew-benchmarks/src/main/java/org/jwcarman/clew/benchmarks/ToolListBenchmark.java` and
  `SpringSecurityFixtures.java`;
- create `docs/notes/performance-history.md`.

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
  - add `toolsListTwoHundredGuardedTools`, whose gates are
    `@PreAuthorize("hasAuthority('SCOPE_read') and @policy.open()")`, with `@RolesAllowed` on
    every fourth tool;
  - make the guarded and open fixtures use the same tool descriptors, so the difference between
    `toolsListFiftyGuardedTools` and its open twin is the gate cost alone.

  Run it and record the numbers in `performance-history.md`. Expected: the 200-tool list is well
  under 1 ms, which closes the cache item. If not, stop and ask James.
- [ ] Run `./mvnw -Pci -pl clew-engine,clew-task-jdbc,clew-task-multinode,clew-benchmarks verify`,
  and commit as `perf: profiling-pass carry-overs`.

### Task 10: Docs and gate

- [ ] Docs:
  - README: "Observability" (names, keys, buckets, `_meta` trace context, MDC, how to replace a
    convention or the bucket filter); "Health, info and audit" (the contributor names, Boot's
    switches, JMX for a stdio app, the event types and data, audit versus `error.type` for a
    `tool_error`, that denials are Boot's `AUTHORIZATION_FAILURE` once the app declares a
    `SpringAuthorizationEventPublisher` bean, adding `clewTaskStore` to a readiness group on
    purpose only); "Native image" (the profile, `@RegisterReflectionForBinding` for Decision 6's
    body-only types, template hints beyond `prompts/**`, a native stdio binary, that
    `clew.stdio.enabled`, `spring.main.web-application-type` and the application's own
    `@Profile` and `@ConditionalOnProperty` handler beans are build-time in a native image, and
    that the README's `-Xlog` flags are for the JVM only);
  - `llms.txt`;
  - CHANGELOG (Added only, present tense);
  - design §7, §12 and §13 per Decisions 1–3, §12 per Decisions 12–16, §13 per Decisions 17 and
    20, and §11's method-security row 9 per Decision 19;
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
    - if `native-image --version` works locally: the native conformance, the `jdbc` native smoke
      and the native stdio run;
    - always: `./native-acceptance.sh` on the Mac and `./native-acceptance.sh --host hodor` (Linux),
      with all four legs green; `native.yml` is weekly and is not dispatched at the gate;
  - coverage ≥95% in every module;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - Sonar showing 0 issues on the draft PR;
  - merge to main and push.
