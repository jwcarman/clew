# Simplification (9b) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Shrink clew before 0.1.0 by applying every accepted 9b finding. Each defence that stays
names its attacker, each feature has one way to do it, and the public surface holds only what a
user touches. The last task then moves the README manual onto the docs site.

**Architecture:**
- This plan adds no features. It deletes, merges and narrows code, and it adds a few fail-loud
  startup checks: C20, C21, D10, D12's refusal and D17.
- SPI and API shrinks land before the code that depends on them:
  - the store SPI (Tasks 6–7) before the TCK and JDBC SQL (Task 8) and the runner (Task 9);
  - the engine's narrowing (Task 3) before the transports (Task 13);
  - the transport settings (Task 13) before the autoconfigure wiring and the generated
    metadata (Task 14).
- Tasks marked **Opus implementer; multinode ITs and native acceptance required** carry a
  group-2 finding (A4, B3, B4, B5, B6, C6, C10, C11, D7). They touch task fencing, untrusted-input
  validation or the transports.
- Every task leaves its module gate green on its own and is reviewed on its own; the full
  reactor runs at the gate (pre-flight L-2).
- Work on the branch `simplify-9b`.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Security 7.2.1, Jackson 3, Micrometer
Observation and Tracing, `spring-boot-configuration-processor`, GraalVM Liberica NIK 25, and
MkDocs Material 9.7.7 (pinned in `docs/requirements.in`).

**Spec:**
- `.superpowers/9b/triage.md` is binding. James accepted every recommendation, including the
  leans in group 3.
- `.superpowers/9b/review-a-engine-core.md`, `review-b-tasks-replay.md`,
  `review-c-api-transports.md` and `review-d-autoconfigure-build.md` give each finding's
  file:line, its deletion argument and its risk. Read the finding's entry before you start its
  task. Its line numbers are from `main` at `de7a094` and drift as tasks land.
- The rulings that apply:
  - **Keep:** C12 prompt templates, `native-acceptance.sh --host`, C14, C22, A18, B7, B22, D18,
    D21, D22, and the B15 conversion question.
  - **Cut:** D12, D5, D6, D11 and `--keep`.
  - **D15:** no longer deferred. It is Task 16, after every code task.
  - **D16:** the modules stay separate.
- The docs site follows the `docs-site` and `llms-txt` items of jwcarman/.github `STANDARD.md`,
  and models its nav on `~/IdeaProjects/methodical/mkdocs.yml` and
  `~/IdeaProjects/bulla/mkdocs.yml`.

## James's additions (2026-12-19, binding)

After reading mocapi's elicitation API, James ruled two more changes into 9b. They supersede C14's "keep" and C5's `ElicitOptions` overload:

1. **`@Schema` is the one way to describe a value; `@ClewParam` only wires a parameter to MCP.**
   `@ClewParam` keeps `name` and `header` and loses `title` and `description` (`required` goes
   with C4). Titles, descriptions and static defaults come from Swagger's `@Schema` on tool,
   prompt, resource-template and completer parameters and on record components, including
   elicited records. Enum constants take `@Schema(title = …)` as their choice titles.
   `${…}` placeholders resolve in `@Schema` text, as they did in `@ClewParam`'s. Task 11 owns
   this change.
2. **A form customizer replaces `ElicitOptions`**, with choices built from the caller's own
   objects, mocapi-style. `ElicitOptions` and `Choice` go. Task 10 owns this change.

## Global Constraints

- No suppressions.
- No star imports.
- No FQNs.
- No mocks.
- snake_case `@Nested` JUnit names.
- License headers.
- Two mappers: the clew mapper is for MCP wire only.
- Nothing deprecated: no sampling, roots or logging.
- Cancel is tasks-only.
- Pre-release, so no upgrade migrations: edit the reference `schema-*.sql` scripts in place (pre-flight L-1).
- Targeted tests while iterating, a module `-Pci verify` per task, and the full reactor only at the gate.
- Agent ports 8093 to 8095.

**Verification legs:** each task names the legs it runs.
- **Iterate:** `./mvnw -pl <module> -Dtest=<Class> test`.
- **Module gate:** `./mvnw -pl <modules> -am -Pci verify`.
- **Dependents compile:** `./mvnw -q -pl <changed module> -amd -DskipTests test-compile`. Run it
  whenever a public signature changes, so no downstream module breaks unseen.
- **Store contract:** `./mvnw -pl clew-task-jdbc,clew-task-redis -am verify`. It runs the
  `*ContractIT` legs on H2, Postgres, MySQL, MariaDB, MariaDB 10.6 and Redis, and needs Docker.
- **Multinode:** `./mvnw -pl clew-task-multinode -am verify` (needs Docker).
- **Conformance:** `CLEW_CONFORMANCE_PORT=8093 clew-conformance/run-conformance.sh`. Never use
  the script's default port 8081 (pre-flight H-1).
- **Examples:** `./mvnw -Pci verify -f examples/pom.xml -Dexamples.skipITs=false`.
- **Native:** `./native-acceptance.sh --host hodor`, all four legs. For a local run, set
  `CLEW_CONFORMANCE_PORT=8093 CLEW_SMOKE_PORT=8094`.
- **Gate (after Task 16):**
  - the full `./mvnw -Pci verify`;
  - the conformance, examples, multinode and native legs;
  - zero SonarCloud issues on the branch.

**How each finding is written up:** each step that applies a finding says three things:
- **Delete:** what goes.
- **Instead:** what replaces it, if anything.
- **Proof:** the test that shows the behaviour survives. Where a finding removes a defence,
  **Guard kept** names the test that pins the untrusted-input check that stays.

Write any new test named here before the cut and run it green. It should pass both before and
after the cut, except where a step says "fails first".

## Review Focus

1. **A handler returns without responding (C6).** On both transports the client gets exactly one
   -32603 when the request was not cancelled, and nothing when it was. Neither transport ever
   writes two responses. Test in Task 13.
2. **An elicited answer outside the Java range (B5).** `3000000000` for an `int`, and `1e39` for
   a `float`, are refused with -32602 after the three validation layers become one. They never
   bind as an overflowed value or as `Infinity`. Test in Task 10.
3. **Two identities that differ only in where their characters fall (C11).** `("a\",\"b", "c")`
   and `("a", "b\",\"c")`, or a `null` issuer and the issuer `"null"`, must still get different
   keys once Jackson writes the key. Test in Task 12.
4. **A FAIL-policy takeover that crashes between claim and settle (B2).** The two writes replace
   one, so the task must still end FAILED when the next reader finds the claimed lease expired.
   Test in Task 6.
5. **Both store modules on the classpath and `clew.tasks.store` unset (D7).** Redis is chosen by
   the documented default. A property that names a store whose module is absent still fails
   startup, and the message names the fix. Test in Task 14.

---

### Task 1: Repository housekeeping (D1, D13, D14 `--keep`)

**Files:**
- Delete: `spike/native/pom.xml`, `spike/native/src/main/java/spike/SpikeApp.java`
- Modify: `.github/workflows/native.yml`, `native-acceptance.sh` (usage text at lines 27–39, the
  argument parsing, and the `--keep` copies at about lines 401–412)

**Interfaces:**
- Consumes: nothing.
- Produces: the matrix legs `conformance`, `jdbc`, `redis` and `stdio`. `--leg`, `--no-mise` and
  `--host` keep their meaning.

- [ ] **Step 1: D1.**
  - **Delete:** `spike/`. Nothing references it.
  - **Proof:** `git grep -n spike -- ':!docs/superpowers' ':!.superpowers'` prints nothing.
- [ ] **Step 2: D13.**
  - **Instead:** one job, `native`, with `strategy.matrix.leg: [conformance, jdbc, redis, stdio]`
    and `fail-fast: false`, running `./native-acceptance.sh --no-mise --leg ${{ matrix.leg }}`.
    It does the checkout, GraalVM setup and Node setup once.
  - The job uploads `target/native-acceptance` plus the union of the three current log paths,
    with `if-no-files-found: ignore`. The artifact is named `native-${{ matrix.leg }}`.
  - Keep the `schedule` and `workflow_dispatch` triggers as they are.
- [ ] **Step 3: D14, `--keep` only.**
  - **Delete:** `--keep`, its usage lines and both copies of the binary-keeping block.
  - **Keep:** `--host` with its remote clone cleanup. Under `--host` the remote clone is now
    always deleted.
  - **Proof:**
    - `bash -n native-acceptance.sh` passes.
    - `./native-acceptance.sh --keep` exits non-zero with the unknown-option usage.
    - `actionlint .github/workflows/native.yml` passes, if actionlint is installed. If it isn't,
      check that the YAML parses: `python3 -c 'import yaml,sys;yaml.safe_load(open(sys.argv[1]))' .github/workflows/native.yml`.
- [ ] **Step 4: Verify.** Run `./native-acceptance.sh --host hodor --leg stdio`. It is the
  cheapest leg, and it proves the script still works end to end.
- [ ] **Step 5: Commit** as `build: drop spike, matrix native.yml, cut --keep`.

### Task 2: Engine handler plumbing (A5, A6, A11, A12, A13, A14, A15)

**Files:**
- Modify:
  - `clew-engine/src/main/java/org/jwcarman/clew/engine/handler/VisibleList.java`
  - `handler/HandlerFailures.java`
  - `handler/HandlerInvoker.java`
  - `tool/ToolHandlers.java`
  - `prompt/PromptHandlers.java`
  - `resource/ResourceHandlers.java`
  - `completion/CompletionHandlers.java`
  - `completion/CompletionRegistry.java`
  - `observe/ClewObservations.java`
  - `LogSafe.java`
  - `ClewEngine.java`
- Delete: `handler/Pagination.java`, `tool/ToolInputValidator.java`, `PaginationTest`
- Test: `VisibleListTest` (new; it takes over `PaginationTest`), `HandlerFailuresTest`,
  `ToolHandlersTest`, `ToolValidationTest`, `CompletionHandlersTest`, `CompletionRegistryTest`,
  `LogSafeTest`, `ObservationTest`

**Interfaces:**
- Produces:
  - `static MethodHandler VisibleList.handler(JsonNode prebuilt, String field, List<HandlerInvoker> invokers)`.
    It refuses a cursor with -32602 and returns `prebuilt` when every invoker is visible to all.
  - `static JsonNode HandlerFailures.write(String label, Supplier<JsonNode> render)`.
  - `static Throwable HandlerFailures.unwrap(Throwable thrown)`. It rethrows an `Error`, maps a
    cancellation, and unwraps `MethodInvocationException`.
  - `static Translation HandlerFailures.translate(String label, Throwable cause)`, a sealed
    result with three states: `Translated(TranslatedError)`, `None` (the error is unknown) and
    `TranslatorFailed` (the translator threw or returned null; the failure is logged once).
    `ToolHandlers` maps `TranslatorFailed` to `ToolError.of(GENERIC_FAILURE)` at once, skipping
    its `ClewToolException` and `ClewProtocolException` branches, as it does today. The other
    handlers map it to -32603 (pre-flight H-2).
  - `Optional<List<String>> CompletionRegistry.argumentsVisibleTo(<ref>, <caller>)`, with the
    same parameter types `knows(ref, caller)` takes today. It replaces both `knows` overloads.
  - `LogSafe.clientString` returns its argument itself when it drops nothing and fits.

- [ ] **Step 1: Pin the guards that stay.** Write these tests, or confirm an existing one
  asserts the same thing, and run them green:
  - `VisibleListTest.a_cursor_is_refused_with_invalid_params` (A5; moved from `PaginationTest`).
  - `HandlerFailuresTest.an_unexpected_exception_never_reaches_the_client`: the error's message
    is `Internal error` and its data holds no exception text. Write a twin in `ToolHandlersTest`
    for the `ToolError` path (A6).
  - `ToolHandlersTest.a_tool_exception_whose_translator_throws_still_gets_the_generic_message`:
    a `ClewToolException` whose translator throws yields the generic message, not its own, and
    logs the generic-failure WARN once (pre-flight H-2).
  - `CompletionHandlersTest.a_hidden_prompt_is_completed_as_unknown`, plus a test that pins the
    error order: static resource, then unknown ref, then unknown argument (A11).
  - `ToolValidationTest.arguments_that_fail_the_schema_are_invalid_params` (A12).
  - `ToolHandlersTest.an_unknown_tool_name_is_logged_sanitised`: a name holding `\n` is logged
    without it (A14 keeps `LogSafe` on client strings).
  - `LogSafeTest.a_clean_value_is_returned_as_is` (`assertSame`) and
    `ObservationTest.a_request_id_with_control_characters_is_sanitised`, next to the existing
    `a_request_id_is_its_text` (A15). The `assertSame` test fails first.
  - `ObservationTest.a_64_character_request_id_is_kept_whole` (pre-flight M-7).
- [ ] **Step 2: A5.**
  - **Delete:** the four list-handler copies and `Pagination`.
  - **Instead:** each list registers `VisibleList.handler(...)`.
  - **Proof:** each list's handler test, and `VisibleListTest`.
- [ ] **Step 3: A6.**
  - **Delete:** the four `render` try/catch copies, `ToolHandlers.failure/toolError/translated`'s
    copy of the unwrap and translate steps, and the duplicate "translator threw" log.
  - **Instead:** `HandlerFailures.write`, `unwrap` and `translate`. `ToolHandlers` keeps only its
    `ToolError` branching. The `Character.toUpperCase(label.charAt(0))` idiom becomes one
    package-level helper in `HandlerFailures`.
  - **Proof:** `HandlerFailuresTest`, `ToolHandlersTest` and the Step 1 masking tests. Log-line
    assertions may change wording; update them to the single message.
- [ ] **Step 4: A11.**
  - **Delete:** `CompletionRegistry.knows(ref, caller)` and `knows(ref, name)`, and the
    per-request argument-name list.
  - **Instead:** `argumentsVisibleTo`, with argument names computed once at registration.
    `namesStaticResource` stays first so the error order holds.
  - **Proof:** `CompletionHandlersTest` and the Step 1 order test.
- [ ] **Step 5: A12.**
  - **Delete:** `ToolInputValidator`.
  - **Instead:** `ToolHandlers` holds `SchemaValidator`s directly, through one private
    `compile(RegisteredTool tool, String which, JsonNode schema)` that wraps the
    `IllegalArgumentException` into the same startup message. `check` is inlined in
    `invalidArguments`.
  - **Proof:** `ToolValidationTest`.
- [ ] **Step 6: A13.**
  - **Delete:** the "task tool, but no task runner was given" check at `ToolHandlers.java:232-236`,
    the bean-instance-of-class check at `HandlerInvoker.java:83-87`, and their tests. Both guard
    only clew's own scanner.
  - **Proof:** none needed; the module gate.
- [ ] **Step 7: A14.**
  - **Delete:** `LogSafe` on registered labels: `settleLabel`, `PromptHandlers.java:183` and
    `HandlerFailures` at `:94,130,173,203`.
  - **Instead:** one `label(name)` helper in `ToolHandlers`.
  - **Guard kept:** `an_unknown_tool_name_is_logged_sanitised`.
- [ ] **Step 8: A15.**
  - **Delete:** `ClewObservations.requestId`'s fast path and its private `safe()`, and the
    second computation at `ClewEngine.java:243`.
  - **Instead:** the fast path lives inside `LogSafe.clientString`. `ClewEngine.handleRequest`
    computes the ID once and passes it down. `requestId` keeps its own
    `length <= MAX_REQUEST_ID_LENGTH` check (or the fast path takes the cap the caller states),
    so a clean ID of 62 to 64 characters is not cut to 61 + "..." (pre-flight M-7).
  - **Guard kept:** `LogSafeTest` and the two `ObservationTest` request-ID tests.
- [ ] **Step 9: Verify.**
  - Module gate: `./mvnw -pl clew-engine -am -Pci verify`.
  - Dependents compile: `-pl clew-engine -amd`.
  - Conformance, with `CLEW_CONFORMANCE_PORT=8093` (pre-flight H-1).
- [ ] **Step 10: Commit** as `refactor(engine): one list helper, one failure path, one lookup`.

### Task 3: Engine surface (A7, A8, A9, A10, A16, A17)

**Files:**
- Delete: `clew-engine/.../internal/NativeImage.java`, `NativeImageTest`
- Move:
  - `internal/GuardedSink.java` into `org.jwcarman.clew.engine`, package-private;
  - `handler/internal/ArgumentResolver.java` and `Invocation.java` into `handler`,
    package-private;
  - `resource/internal/UriTemplate.java` into `resource`, package-private.
- Create: `tool/CustomInputSchema.java` (package-private), `CustomInputSchemaTest`, and
  `clew-engine/src/test/.../TestEngines.java`
- Modify:
  - `ClewEngine.java` (constructors at `:99-116`, and the meta re-check at `:267-276`);
  - `tool/ToolHandlers.java` (`:156-188`);
  - `tool/RegisteredTool.java`;
  - `discover/DiscoverHandler.java:47-51`;
  - `resource/ResourceMatch.java`, `ResourceRegistry.java`, `ResourceTemplateSignature.java`;
  - `completion/CompletionRegistry.java`;
  - `observe/ClewObservations.java`;
  - `dispatch/RequestMeta.java` (Javadoc);
  - `clew-spring-boot-autoconfigure/.../prompt/PlaceholderPromptTemplates.java:121-127`;
  - `ClewHandlerScanner.java:304` and `:418` (`signature.template().skeleton()`; pre-flight H-3);
  - `clew-benchmarks/.../Fixtures.java`.
- Test: about 70 call sites in engine tests, `HandlerContextTest`, `GuardedSinkTest`,
  `UriTemplateTest`, `RegisteredToolTest`, `PlaceholderPromptTemplatesTest` and
  `ObservationTest:756` (it calls `currentRequest()`; pre-flight L-4)

**Interfaces:**
- Produces:
  - `ClewEngine` has one constructor, the current 3-argument one.
  - `ToolHandlers` has only the `Options` constructor; `Options.of` goes.
  - `RegisteredTool` loses its 4-argument `of` and its 4-argument constructor.
  - `DiscoverHandler` and `GuardedSink` keep one constructor each.
  - `ResourceTemplateSignature` becomes a final class with `List<String> variables()` and
    `String skeleton()` in place of the `template()` component. `ClewHandlerScanner:418` is a
    second outside caller of `template()`, besides `CompletionRegistry:156`; Task 14 D8 deletes
    that scanner use, and `skeleton()` with it if nothing else needs it (pre-flight H-3).
  - `ClewObservations.currentRequest()` becomes private.
  - `CompletionRegistry.size()` goes.
  - Test-only: `TestEngines.engine(...)` builds the defaults the removed overloads supplied.
    It sits beside `TestReplays`.

- [ ] **Step 1: Pin the guards that stay.**
  - `RequestMetaTest`: missing `_meta`, or missing client capabilities, gives -32602.
  - `ClewHttpControllerTest` and `StdioTransportTest`: a request with bad `_meta` gets -32602
    from the transport (A9).
  - `UriTemplateTest`: the length and backtracking bounds still hold after the move (A17).
  - `PlaceholderPromptTemplatesTest.a_missing_prompt_resource_names_both_fixes`: the message
    names the classpath fix and the `RuntimeHintsRegistrar` fix (A7). It fails first.
- [ ] **Step 2: A7.**
  - **Delete:** `NativeImage` and its test.
  - **Instead:** `PlaceholderPromptTemplates` always appends the native advice. There is no
    branch.
  - **Proof:** Step 1's prompt test.
- [ ] **Step 3: A8.**
  - **Delete:** the test-only overloads listed above.
  - **Instead:** tests use `TestEngines`, and benchmarks call the 3-argument constructor.
  - **Proof:** the compile, then the module gate.
- [ ] **Step 4: A9.**
  - **Delete:** `ClewEngine.dispatch`'s `_meta` and capabilities re-check, and the
    `ClewEngineTest` cases that build a null meta or null capabilities.
  - **Keep:** the protocol-version support check at `:272`, which stdio relies on.
  - **Instead:** `RequestMeta.parse`'s Javadoc says: "A transport must parse every request's
    `_meta` with this before it calls `ClewEngine.handle`."
  - **Guard kept:** the Step 1 `RequestMetaTest` and transport tests.
- [ ] **Step 5: A10.**
  - **Narrow:** `ResourceMatch` and `ResourceRegistry.resolve` become package-private;
    `ArgumentResolver` and `Invocation` move into `handler`; `GuardedSink` moves to the root
    package; `currentRequest()` becomes private.
  - **Delete:** `CompletionRegistry.size()`. The scanner logs `all().size()`.
  - `HandlerContextTest:303,322` uses a small test sink instead of `GuardedSink`.
  - `DefaultClewTaskObservationConvention.nameOf` is left for Task 5.
- [ ] **Step 6: A16 (a move, not a cut).**
  - **Move:** `RegisteredTool.java:203-398` (`withInputSchema`, `requireAgreement`, `suits` and
    the four `requireHeaderFree*` walkers) into package-private `CustomInputSchema`, nested walk
    included. `RegisteredTool` keeps data, `of` and the `with*` methods.
  - **Proof:** move the custom-schema cases from `RegisteredToolTest` into
    `CustomInputSchemaTest` unchanged. The count of cases stays the same.
- [ ] **Step 7: A17.**
  - **Narrow:** `UriTemplate` moves into `resource`, package-private; the `resource/internal`
    package is gone.
  - **Instead:** `CompletionRegistry` reads `signature.variables()`, and `ClewHandlerScanner:418`
    reads `signature.skeleton()` (pre-flight H-3).
  - **Guard kept:** `UriTemplateTest`'s bounds cases.
- [ ] **Step 8: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure,clew-benchmarks -am -Pci verify`.
  - Dependents compile.
  - Conformance, with `CLEW_CONFORMANCE_PORT=8093` (pre-flight H-1).
- [ ] **Step 9: Commit** as `refactor(engine): narrow internals, drop test-only overloads`.

### Task 4: Method security gates (A2, A3, D12, D17, C20)

**Files:**
- Modify:
  - `clew-engine/.../access/HandlerGate.java`
  - `handler/HandlerInvoker.java:94`
  - `tool/ToolHandlers.java:237-244`
  - `clew-spring-boot-autoconfigure/.../security/MethodSecurityHandlerAccess.java`
  - `security/MethodSecurityGate.java`
  - `security/CallerGate.java`
  - `security/CallChecks.java`
  - `security/ClewMethodSecurityAutoConfiguration.java`
- Test:
  - `MethodSecurityHandlerAccessTest`
  - `MethodSecurityGateTest` (new file; pre-flight L-5)
  - `ToolHandlersTaskTest` (`~1080-1095`)
  - `HandlerGateTest`
  - `HandlerGatesTest`
  - test gates `RecordingGate` and `SubjectGate`
  - `ClewMethodSecurityAutoConfigurationTest`

**Interfaces:**
- Produces: `HandlerGate` has four methods, `visibleToAll()` (default `false`; `OPEN` returns
  `true`), `permits`, `admits` and `invoke`. `argumentDependent()` and `isOpen()` are gone.
- Consumes: `VisibleList` from Task 2, the caller of `permits` for lists.

- [ ] **Step 1: Write the tests.**
  - `MethodSecurityHandlerAccessTest.an_argument_dependent_pre_authorize_on_a_task_tool_fails_startup`.
    It moves from `ToolHandlersTaskTest` with the same message text (A2).
  - `MethodSecurityHandlerAccessTest`:
    - `a_pre_filter_on_a_handler_fails_startup`;
    - `a_post_filter_on_a_handler_fails_startup`;
    - `a_class_level_pre_filter_fails_startup`, plus one case for an interface-declared or
      meta-annotated filter (pre-flight H-4).

    Each message names the fix: "filter the collection in the handler body" (D12). Both fail
    first.
  - `MethodSecurityGateTest`:
    - `a_list_hides_an_entry_whose_expression_throws_and_warns`. The WARN names the handler and
      never the expression's values.
    - `a_call_whose_expression_throws_still_errors` (D17). The first fails first.
  - `ClewMethodSecurityAutoConfigurationTest.mode_global_fails_startup` (C20). It sets
    `SecurityContextHolder.setStrategyName(MODE_GLOBAL)` and restores it in `finally`. The
    message names the fix: remove `MODE_GLOBAL`, because it shares one `Authentication` across
    MCP requests. It fails first.
- [ ] **Step 2: A2.**
  - **Delete:** `HandlerGate.argumentDependent()` and its `OPEN` override; the check in
    `ToolHandlers.registerWith`; `MethodSecurityGate`'s field, constructor parameter and
    override; `CallerGate`'s override; the test-gate overrides; and the six `argumentDependent()`
    assertions.
  - **Instead:** `MethodSecurityHandlerAccess.gate(...)` throws next to its existing
    `@ClewTask` check and `requireTaskCompatible`.
  - **Proof:** Step 1's moved test.
- [ ] **Step 3: A3.**
  - **Delete:** `isOpen()` and its overrides.
  - **Instead:** `HandlerInvoker` tests `gate != HandlerGate.OPEN`.
  - **Proof:** `HandlerGateTest` and `HandlerInvokerTest`.
- [ ] **Step 4: D12.**
  - **Delete:** the filtering logic: the `preFilter` branch of `requireTaskCompatible`,
    `MethodSecurityGate.preFilterTarget`, the filter branches of `check`, the three filter
    components of `CallChecks`, and about 10 filter tests.
  - **Keep, for detection only:** `preFilterScanner` and `postFilterScanner`, so a class-level,
    interface or meta-annotated `@PreFilter`/`@PostFilter` is still found (pre-flight H-4).
  - **Instead:** a startup refusal shaped like `requireNoReturnObjectAuthorization`, detecting
    through the kept scanners. Change `requireNoReturnObjectAuthorization`'s message
    (`MethodSecurityHandlerAccess:334-339`) to recommend `@PostAuthorize` or filtering in the
    handler body, since `@PostFilter` is now refused (pre-flight H-4).
  - **Guard kept:** Step 1's refusal tests. No annotation is ever silently ignored.
- [ ] **Step 5: D17.** In `MethodSecurityGate.decide`, when `reported == false` (list
  filtering), catch `RuntimeException`, log a WARN naming the handler, and return `false`.
  `admits` still propagates the exception.
- [ ] **Step 6: C20.** Add a `SmartInitializingSingleton` bean in
  `ClewMethodSecurityAutoConfiguration`. It throws `IllegalStateException` when
  `SecurityContextHolder.getContextHolderStrategy().getClass().getSimpleName()` equals
  `GlobalSecurityContextHolderStrategy`, because Spring keeps that class package-private.
  `clew-oauth2` brings `PreAuthorizeAuthorizationManager`, so the check covers the OAuth2-only
  setup too.
- [ ] **Step 7: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure -am -Pci verify`.
  - Dependents compile.
  - Examples (`SecuredExampleIT`).
  - Native: the jdbc leg.
- [ ] **Step 8: Commit** as `refactor(security): gate SPI to four methods, refuse filters and MODE_GLOBAL`.

### Task 5: Observations, audit and actuator (A1, A4, D10, D11, D5, D6)

**Opus implementer; multinode ITs and native acceptance required.** (A4)

**Files:**
- Delete:
  - `clew-engine/.../observe/ClewRequestObservationConvention.java`
  - `observe/ClewTaskObservationConvention.java`
  - `clew-spring-boot-autoconfigure/.../actuate/ClewTaskStoreHealthIndicator.java`
  - `actuate/ClewInfoContributor.java`
  - their tests (`ClewTaskStoreHealthIndicatorTest`, `ClewInfoContributorTest`)
- Modify:
  - `observe/ClewObservations.java` (`:43-140`, `NamedTaskConvention`, `taskChanged`)
  - `observe/DefaultClewTaskObservationConvention.java`
  - `observe/ClewRequestObservationContext.java` (`:56,72-90,181-210`)
  - `dispatch/MethodHandler.java:43-76`
  - `ClewEngine.java:231`
  - `tool/ToolHandlers.java`
  - `prompt/PromptHandlers.java`
  - `resource/ResourceHandlers.java:128-145`
  - `task/TaskRunner.java` (around `:1203`)
  - `task/wire/TaskHandlers.java` (around `:119`)
  - `ClewEngineAutoConfiguration.java` (`:115-116` Javadoc, `:245-266`)
  - `ClewActuatorAutoConfiguration.java`
  - `actuate/AuditingObservationHandler.java:125-164`
  - `actuate/ClewAuditEvents.java`
- Test:
  - `ObservationTest`
  - `ObservedServer.java:356-366`
  - `HandlerGatesTest:269`
  - `ClewObservationAutoConfigurationTest`
  - `AuditingObservationHandlerTest` (its `Tasks` group goes)
  - `ClewActuatorAutoConfigurationTest`
  - `TaskConfigurationTest`
  - `clew-native-smoke` `SmokeScenarios`: `assertHealthReportsTheStore` and
    `assertInfoHasClewCounts` go

**Interfaces:**
- Produces:
  - `DefaultClewTaskObservationConvention(String name)`, with
    `static final DefaultClewTaskObservationConvention ROUND, STEP`.
  - `void ClewObservations.targetNamed(String target)`: it sets the current request's target.
    Pass only a registered name.
  - `ClewRequestObservationContext.setTarget(String)`.
  - `MethodHandler` is a pure `@FunctionalInterface`.
  - `ClewAuditEvents` keeps `MCP_TOOL_CALL`, `MCP_PROMPT_GET` and `MCP_RESOURCE_READ` (with
    their keys). `TASK_STATE`, `TASK`, `TOOL` and `STATE` go.
  - Supported overrides drop from ten to eight. Update the class Javadoc count.

- [ ] **Step 1: Write the tests.**
  - `ObservationTest`:
    - `a_global_convention_replaces_the_default_request_name`;
    - `a_global_convention_replaces_the_default_round_name` (A1, on a
      `GlobalObservationConvention<ClewTaskObservationContext>`).
  - `ObservationTest`:
    - `the_span_is_named_after_a_target_set_during_handling`, using micrometer-tracing-test's
      `SimpleTracer` (A4 relies on the rename at `stop()`);
    - `an_unknown_tool_leaves_the_target_unset` (tag cardinality: no client string becomes a
      tag);
    - `a_refused_read_names_the_registered_template`;
    - `a_resource_read_matches_the_template_once`, with a counting registry or a resolve
      counter.
  - `ClewObservationAutoConfigurationTest`:
    - `two_observation_registries_fail_startup`;
    - `two_clocks_fail_startup` (D10). Both expect `NoUniqueBeanDefinitionException`, and both
      fail first.
  - Rewrite the `TenantConvention` case as a `GlobalObservationConvention` bean.
- [ ] **Step 2: A1.**
  - **Delete:** the two convention interfaces, the `request`/`task` slots, `NamedTaskConvention`
    and its Javadoc paragraphs, the two `ObjectProvider`s, and
    `ObservationTest.Conventions.user_conventions_replace_the_defaults`.
  - **Instead:** Micrometer's `GlobalObservationConvention` beans, which Boot registers.
    `task(...)` becomes one `createNotStarted(null, kind == STEP ? STEP : ROUND, ...)` call.
    `nameOf` goes.
  - **Proof:** Step 1's global-convention tests.
- [ ] **Step 3: A4.**
  - **Delete:** `MethodHandler.observedTarget`, `withTarget`, the `BiFunction`s in the three
    primitive handlers, the call at `ClewEngine.java:231`, and the pre-dispatch double match.
  - **Instead:** each handler calls `targetNamed(registered.name())` once it has found the
    registered entry and before its gate check. `resources/read` calls the visibility-blind
    `resolve` only when the visible one misses.
  - **Proof:** Step 1's A4 tests, and the audit tests in autoconfigure.
- [ ] **Step 4: D10.**
  - **Delete:** `registry.getIfUnique()` → `ClewObservations.NOOP`, and
    `getIfUnique(Clock::systemUTC)`.
  - **Instead:** `getIfAvailable(() -> ObservationRegistry.NOOP)` and
    `getIfAvailable(Clock::systemUTC)`. Delete `ClewObservations.NOOP` if no main caller is left
    after Task 3. The method-security `getIfUnique` calls stay. Also fix the Javadoc at
    `ClewEngineAutoConfiguration:110-112` ("none without one (or with several)"), which is outside
    the listed ranges (pre-flight L-8).
- [ ] **Step 5: D11.**
  - **Delete:** `auditTaskChange`, `auditRound` and `publishTaskState` with its switch; the four
    task audit constants; the context's `taskState`, `taskChangedAt`, `taskToolName` and
    `setTaskChange`; `ClewObservations.taskChanged` and its two callers; and the `Tasks` test
    group.
  - **Proof:** the call-audit tests in `AuditingObservationHandlerTest` stay green.
- [ ] **Step 6: D5 and D6.**
  - **Delete:** the health indicator and the info contributor (`Registries` included), their
    `Health` and `Info` configurations, their tests, the `storeName` mapping, and the two
    native-smoke scenarios with their calls in `JvmSmokeIT` and `NativeSmokeIT`.
  - `ClewActuatorAutoConfiguration` now holds the audit only.
  - **Proof:** `ClewActuatorAutoConfigurationTest` shows the audit handler only.
- [ ] **Step 7: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure,clew-native-smoke -am -Pci verify`.
  - Dependents compile.
  - Multinode.
  - Native, all legs.
- [ ] **Step 8: Commit** as `refactor(observe): Micrometer conventions, handler-set targets, call audit only`.

### Task 6: Store SPI: forwarding wrapper, `releaseLease` and `failAbandoned` go (B13, B1, B2, B18)

**Files:**
- Create: `clew-engine/src/test/.../task/ForwardingTaskStore.java`, and a package-private copy in
  `clew-task-multinode/src/main/.../ForwardingTaskStore.java`
- Modify:
  - `clew-engine/.../task/TaskStore.java` (`:101-160`)
  - `InMemoryTaskStore.java`
  - `TaskRunner.java` (`:395-453`, `launch`, `lostOnClaim`, `orphaned`, `failClaimed`)
  - `clew-task-jdbc/.../JdbcTaskStore.java`
  - `JdbcTaskStatements.java` (`LOST`, `failAbandoned` and `releaseLease`)
  - `clew-task-redis/.../RedisTaskStore.java` (the `lost` prelude and both scripts)
  - `clew-task-tck/.../TaskStoreContract.java` (`Release_lease` `:900-1022`, `Fail_abandoned`
    `:739-836`, `Concurrency.claim_versus_fail_abandoned`)
  - `HookedStore`, `SerializingTaskStore`, `CountingTaskStore` and `StallingTaskStore`
  - the three test stores that also implement the two cut methods:
    `ToolHandlersTaskTest.CountingStore`, `TaskConfigurationTest.CountingStore` and
    `TaskConfigurationTest.CompletionSignalStore` (pre-flight L-7)
- Test: `TaskRunnerTest`, `MultiNodeIT`

**Interfaces:**
- Produces:
  - `TaskStore` has 11 methods: `create`, `get`, `claim`, `renewLease`, `recordJournal`,
    `reportStatus`, `settle`, `awaitInput`, `resume`, `cancel` and `countActive`.
  - `ForwardingTaskStore(TaskStore delegate)` forwards all 11 methods. Each wrapper extends it
    and overrides only what it hooks.

- [ ] **Step 1: B13.**
  - **Delete:** the hand-written forwards in the four wrappers.
  - **Instead:** `ForwardingTaskStore`; `CountingTaskStore` shrinks to about 20 lines.
  - **Proof:** the wrappers' users pass unchanged. Run
    `./mvnw -pl clew-engine -Dtest='TaskRunnerTest,TaskHandlersTest' test`.
- [ ] **Step 2: Review Focus 4. Write
  `TaskRunnerTest.a_fail_policy_task_claimed_but_never_settled_is_failed_by_the_next_reader`.**
  Both tests below fail first: today's FAIL path never claims, so they cannot be set up on
  current code (pre-flight L-6).
  - A `HookedStore` lets the takeover `claim` land, then throws on the following `settle`.
  - Advance `ManualClock` past the claimed lease.
  - A second read takes it over and settles it FAILED with -32603.
  - Also write `fail_policy_takeover_claims_then_settles_failed`. It asserts the claim, then
    the settle, under the claimed lease, and that the runner's running count is unchanged after
    the takeover (pre-flight H-5).
- [ ] **Step 3: B1.**
  - **Delete:** `TaskStore.releaseLease`, its implementations, statement and script, the
    wrappers' forwards, and TCK `Release_lease`.
  - **Instead:** `released` calls `store.renewLease(taskId, held, new Lease(held.owner(), clock.instant()))`.
    Keep two cases under TCK `Renew_lease`:
    - `renewing_to_a_deadline_of_now_frees_the_task_for_an_immediate_claim`;
    - `a_claim_after_renewing_to_now_counts_an_attempt`.
  - **Proof:** those two TCK cases, `TaskRunnerTest` `Attempts` and `Closing`, and TCK
    `Claim.taking_over_an_expired_lease_counts_an_attempt`.
- [ ] **Step 4: B2.**
  - **Delete:** `TaskStore.failAbandoned`; the FAIL branch of `takeOverIfAbandoned`; the
    `failAbandoned` implementations, the JDBC `LOST` fragment and the Redis `lost` prelude; TCK
    `Fail_abandoned` and `Concurrency.claim_versus_fail_abandoned`.
  - **Instead:** a FAIL-policy takeover reserves like any claim (one path), sees
    `attempts > read.attempts`, and settles through `lostOnClaim`. `lostOnClaim` runs inside
    `launch`, whose `finally` calls `release()` (`running.decrementAndGet()`), so the reserve
    keeps the count balanced; a claim without `reserve()` would leave `running` one too low per
    takeover and let the node exceed `maxRunning` (pre-flight H-5).
  - **Proof:** Step 2's tests, `TaskRunnerTest` `Attempts` and `Stale_reads`, and
    `MultiNodeIT` `Fencing.fail_policy_fails_the_task_on_takeover_across_nodes`.
- [ ] **Step 5: B18.**
  - **Delete:** `orphaned`'s body.
  - **Instead:** `failClaimed(created, INTERNAL_ERROR_MESSAGE, "orphaned", warn)`.
  - **Proof:** `TaskRunnerTest` `Orphans`.
- [ ] **Step 6: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-task-tck,clew-task-jdbc,clew-task-redis,clew-task-multinode,clew-spring-boot-autoconfigure -am -Pci verify`.
  - Store contract.
  - Multinode.
- [ ] **Step 7: Commit** as `refactor(tasks): store SPI to 11 methods; one way to fail a lost task`.
  Note in the body that `ForwardingTaskStore` is copied package-private into
  `clew-task-multinode/src/main` (about 40 duplicated lines; pre-flight L-9).

### Task 7: Lease tokens, clock-free stores, records and IDs (B4, B6, B11, B15, B20)

**Opus implementer; multinode ITs and native acceptance required.** (B4, B6)

**Files:**
- Modify:
  - `clew-engine/.../task/Lease.java`
  - `ActiveCounts.java`
  - `TaskRecord.java` (`:94-117`, `:265-367`)
  - `TaskRunner.java` (`lastLeaseEnds` `:104`, `newLease` `:273-286`, `forgetIdleLeaseEnd`
    `:256-263`, `trackedLeaseEnds`)
  - `TaskStore.java` (`get`'s Javadoc `:76-91`)
  - `InMemoryTaskStore.java`
  - `TaskIds.java`
  - `TaskJson.java:83-101`
  - `task/wire/TaskHandlers.java:142-145`
  - `replay/RequestStateCodec.java`
  - `clew-task-jdbc/.../JdbcTaskStore.java`, `JdbcTaskStatements.java` (`selectLive` and the
    held-lease fragment), `JdbcTaskColumns.java`
  - all four `schema-*.sql` files, edited in place
  - `clew-task-redis/.../RedisTaskStore.java` and its field codec
  - `clew-task-tck/.../TaskStoreContract.java` (the `clock()` contract `:118-131`, `Expiry`,
    and the five `toBuilder()` calls at `:511`, `:512`, `:534`, `:1701` and `:1934`, which swap a
    record's request or clear its lease; pre-flight M-2)
  - `ClewJdbcTaskStoreAutoConfiguration.java:70`, `ClewRedisTaskStoreAutoConfiguration.java:68`
    and `ClewEngineAutoConfiguration.java:308`
- Delete: `replay/ExecutionIds.java`, `ExecutionIdsTest`, `TaskBuildersTest`'s `Lease` and
  `ActiveCounts` cases, and `clew-task-tck/src/test/.../MovableClock.java` once it has no user
  (if a user remains, replace it with a copy of the engine's `ManualClock`; the private clock at
  `JdbcTaskStoreTest:239` uses the TCK-module copy; pre-flight L-3)
- Test: `TaskRunnerTest` (`:1374`, `:1592`), `TaskHandlersTest`, `TaskJsonTest:76-94`, the TCK
  memory/H2 suites and `MultiNodeIT`

**Interfaces:**
- Produces:
  - `record Lease(String owner, Instant expiresAt, String token)`. It has no builder. The token
    comes from `TaskIds.newId()`. A renewal keeps the token; a claim mints a new one.
  - `record ActiveCounts(...)` has no builder.
  - `TaskRecord` loses `toBuilder()` and `withInput`. It keeps `withPhase`, `withJournal`,
    `withLease` and `withAttempts`, gains `withRequest(TaskRequest)` for the TCK (pre-flight
    M-2), and keeps its `Builder`. `TaskRequest`, `TaskPhase` and
    `TaskInput` keep their builders.
  - Constructors: `InMemoryTaskStore()`, `JdbcTaskStore(DataSource dataSource, String tableName)`,
    and `RedisTaskStore` without its `Clock` parameter.
  - `TaskStore.get(String)` returns the stored row whatever its expiry. Callers judge expiry.
  - `public static final int TaskIds.LENGTH = 22`. `TaskIds.newId()` is the one ID generator.
  - Stored shape: a `lease_token VARCHAR(32)` column, and a `leaseToken` Redis hash field.

- [ ] **Step 1: Write the tests (all fail first except the Guard-kept one; pre-flight L-10).**
  - `TaskRunnerTest.two_leases_minted_in_the_same_instant_differ`. It replaces
    `leases_are_unique_per_task_not_per_node` and
    `each_renewed_lease_ends_later_than_the_last_even_at_the_same_instant`.
  - TCK `Renew_lease.a_lease_with_another_token_is_refused`: same owner, same deadline, another
    token.
  - TCK `Expiry`:
    - `get_returns_an_expired_task_unless_the_backend_expires_keys_itself`. Add a
      `protected boolean expiresKeysItself()` hook to the TCK (default `false`; the Redis
      contract returns `true`). Assert the row is returned when the hook is `false`, and only
      "absent or the row" when it is `true`. Delete `Expiry.an_expired_task_is_absent`'s
      `get(...)).isEmpty()` assertions explicitly (pre-flight H-7);
    - `resume_and_cancel_refuse_a_task_whose_ttl_is_up`, judged by the `now` they are given.
      Split it out of `an_expired_task_is_absent` rather than adding a rule for fenced writes:
      the TCK pins "The task's ttl is not checked" for `Report_status`, `Settle` and
      `Await_input`, which Task 8 keeps, so there is no `every_write_refuses_an_expired_task`
      (pre-flight H-6).
  - **Guard kept** (B6): `TaskHandlersTest.an_expired_task_is_not_found`. The message is the
    same as for an absent task and for another caller's task.
- [ ] **Step 2: B4.**
  - **Also:** `TaskRunner.released` (from Task 6) becomes
    `new Lease(held.owner(), clock.instant(), held.token())`; without the token the release
    write is refused as another lease (pre-flight M-3).
  - **Delete:** `lastLeaseEnds`, the 1 ms nudging in `newLease`, `forgetIdleLeaseEnd`,
    `trackedLeaseEnds` and the lease-end bookkeeping tests.
  - **Instead:** the token. Every held-lease guard compares owner, deadline and token: the JDBC
    `AND lease_token = ?`, the Redis scripts and the in-memory `equals`. Add `lease_token` to the
    four SQL scripts in place.
  - **Proof:** Step 1's tests, TCK `Renew_lease` and `Record_journal`, and `MultiNodeIT`
    `Fencing`.
- [ ] **Step 3: B6.**
  - **Delete:** every store's `Clock`, JDBC `selectLive` (it becomes a plain select by ID), the
    TCK's "must be the very clock" `clock()` override, and the stores' expiry check in `get`.
  - **Instead:**
    - The JDBC and in-memory create-time sweep judges by `initial.request().createdAt()`.
    - `TaskHandlers.owned` keeps its `task.expired(clock.instant())` check, now the only one.
    - `TaskRunner.abandoned` keeps `!task.expired(now)`.
    - The `acquired`, `settle` and `orphaned` read-backs compare leases only.
  - **Guard kept:** `an_expired_task_is_not_found`.
- [ ] **Step 4: B11.**
  - **Delete:** `Lease.Builder`, `ActiveCounts.Builder`, `TaskRecord.toBuilder()` and
    `withInput`.
  - **Instead:** store decoders use the constructors.
  - **Proof:** `TaskBuildersTest` (the rest) and the TCK.
- [ ] **Step 5: B15.**
  - **Delete:** `TaskJson.exact`, `holdsFloat`, and
    `a_float_free_tree_is_written_without_copying` / `a_tree_holding_a_float_is_copied`.
  - **Instead:** always `decimalCopy`.
  - **Proof:** `TaskJsonTest`'s fixed-point case and TCK `Payloads`.
- [ ] **Step 6: B20.**
  - **Delete:** `ExecutionIds`.
  - **Instead:** replay calls `TaskIds.newId()`, and `RequestStateCodec` uses `TaskIds.LENGTH`.
  - **Proof:** `TaskIdsTest` (the length, the alphabet and that two IDs differ) and
    `RequestStateCodecTest`.
- [ ] **Step 7: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-task-tck,clew-task-jdbc,clew-task-redis,clew-task-multinode,clew-spring-boot-autoconfigure -am -Pci verify`.
  - Store contract.
  - Multinode.
  - Native: the jdbc and redis legs.
- [ ] **Step 8: Commit** as `refactor(tasks): token leases, clock-free stores, one ID generator`.

### Task 8: TCK compaction and JDBC SQL as text blocks (B12, B10)

**Files:**
- Modify:
  - `clew-task-tck/.../TaskStoreContract.java` (the per-operation guard negatives, `Exact_owners`
    `:1788-1925`, and `Payloads.a_status_with_nul_is_kept_or_refused_loudly`)
  - `clew-task-jdbc/.../JdbcTaskStatements.java`
  - `JdbcTaskColumns.java`
  - `JdbcTaskStore.java` (`probe` `:122-134`)
  - `clew-spring-boot-autoconfigure/.../task/jdbc/JdbcTaskTable.java:50`
- Test: `JdbcTaskStoreTest:272-279`, `ClewJdbcTaskStoreAutoConfigurationTest`

**Interfaces:**
- Consumes: the 11-method SPI (Task 6) and token leases (Task 7).
- Produces: `TaskStoreContract` stays the TCK's only public type. `JdbcTaskStore.probe` is gone.

- [ ] **Step 1: Count the cases.** Record the number of guard-negative and exact-owner tests
  before you change anything.
- [ ] **Step 2: B12.**
  - **Delete:** the hand-written per-operation negatives, the nine `Exact_owners` tests, and the
    NUL test (the engine strips NUL before every store call).
  - **Instead:**
    - `@ParameterizedTest` `a_fenced_write_is_refused(String operation, String guard)`, over a
      `@MethodSource` cross product. The operations are `renewLease`, `recordJournal`,
      `reportStatus`, `settle` and `awaitInput`. The guards are another lease, the owner's lease
      with another deadline, another token, no lease, not working, and an unknown task.
    - `an_owner_must_match_exactly(String operation, String variant)`. The operations are
      `resume`, `cancel` and `countActive`; the variants are case, a trailing space and an
      accent.
  - **Proof:** the invocation count is at least Step 1's count minus 1 (the NUL test). Step 1
    already counts the cases after Task 6 and Task 7, so do not subtract the
    `releaseLease`/`failAbandoned` rows again (pre-flight M-4). List the count in the commit
    message.
- [ ] **Step 3: B10.**
  - **Delete:** the fragment constants and concatenation in `JdbcTaskStatements`, the column
    constants used only to feed it, `JdbcTaskStore.probe`, its field, and its
    `JdbcTaskStoreTest` case.
  - **Instead:**
    - One text block per statement, `"""...""".formatted(table)`, after the existing
      table-name validation.
    - `JdbcTaskTable.require` calls `store.get("clew-table-probe")`, and keeps its message that
      names the script and property.
  - **Guard kept:** the table-name regex test in `JdbcTaskStoreTest`, and
    `ClewJdbcTaskStoreAutoConfigurationTest`'s missing-table startup failure.
- [ ] **Step 4: Verify.**
  - Module gate: `./mvnw -pl clew-task-tck,clew-task-jdbc,clew-task-redis,clew-spring-boot-autoconfigure -am -Pci verify`.
  - Store contract.
- [ ] **Step 5: Commit** as `test(tck): parameterize guard negatives; refactor(jdbc): SQL as text blocks`.

### Task 9: `TaskRunner` resolves unknown store outcomes one way (B3, B8, B9, B19)

**Opus implementer; multinode ITs and native acceptance required.** (B3)

**Files:**
- Modify:
  - `clew-engine/.../task/TaskExecution.java` (`pending`, `leases()`, `renewing`, `renewed` and
    the read-order comment `:96-101`; `StatusFailure` and `lastStatusFailureLogged` `:170-205`)
  - `TaskRunner.java` (`fenced` `:288-312`, `renewFromAny` `:419-433`, `stopAndRelease`
    `:399-415`, `settle` `:560-592`, `Settlement` `:728-737`, `failed` `:817-823`,
    `statusFailed` `:705-726`, and `Tick`/`tick` `:729-765`)
  - `StoreRetry.java:118-124`
- Test: `TaskRunnerTest` (`Resilient_heartbeat` `:1981-2161`, `Store_errors`, `Failed_status`
  `:2217-2250`, `Status_throttle`, `Closing`, `Fencing_and_failures`)

**Interfaces:**
- Consumes: `Lease.token` (Task 7). A read-back compares the whole lease (owner, deadline and
  token). A foreign lease differs in owner or token. The old and new leases of one renewal share
  a token and differ only in deadline; when the deadlines are equal, either is correct
  (pre-flight M-1).
- Produces: `TaskExecution` holds exactly one lease and a `ReentrantLock` that serializes a
  renewal against the execution's fenced writes. `pendingLeases` (the test hook) is gone.
  `Settlement` becomes `(write, outcome)`.

- [ ] **Step 1: Write the tests.** Rewrite `Resilient_heartbeat` as:
  - `a_renewal_that_threw_but_landed_is_adopted_by_read_back`;
  - `a_renewal_that_threw_and_did_not_land_keeps_the_old_lease`;
  - `a_renewal_whose_read_back_throws_stops_the_execution`;
  - `a_write_never_races_a_renewal`: a `HookedStore` stalls `renewLease` while a `recordJournal`
    waits on the lock;
  - `close_releases_the_lease_a_lost_reply_stored`, which replaces
    `close_releases_a_lease_a_renewal_stored_before_its_reply_was_lost`.

  Also write `TaskRunnerTest.a_failed_status_write_is_not_retried_before_the_interval` (B9),
  which fails first.
- [ ] **Step 2: B3.**
  - **Delete:** the pending-lease set and its accessors, `fenced`'s re-read loop,
    `renewFromAny`, `stopAndRelease`'s loop over every lease, and `StoreRetry.leaseEnd`'s loop
    over every lease.
  - **Instead:**
    - When a renewal throws, `store.get(taskId)` decides: the new lease is stored (adopt it),
      the old one is (keep it), or another is (stop).
    - If the read-back throws too, stop the execution as a refused write does.
    - Fenced writes and renewals take the execution's lock.
  - **Proof:** Step 1's tests, `Fencing_and_failures`, `Store_errors`, `Closing`, TCK
    `a_renewal_racing_a_settle_never_outlives_it`, and `MultiNodeIT` `Fencing`.
- [ ] **Step 3: B8.**
  - **Delete:** `Settlement.landed` and `warning`, the `threw` flag and settle's read-back, and
    `failed`'s `landed` predicate.
  - **Instead:** the WARN is logged when the settlement is built.
  - **Proof:** `Store_errors`; update its log assertions.
- [ ] **Step 4: B9.**
  - **Delete:** `StatusFailure`, `statusFailed`'s CAS throttle and `lastStatusFailureLogged`.
  - **Instead:** `lastStatus` advances on every attempt, and each failure logs one plain WARN.
  - **Proof:** `Status_throttle`, `Failed_status` and Step 1's B9 test.
- [ ] **Step 5: B19.**
  - **Delete:** `Tick`.
  - **Instead:** schedule `this::tick`. `tick()` catches `RuntimeException | Error`, logs a WARN,
    and rethrows an `Error`; its `finally` re-arms.
  - **Proof:** `Resilient_heartbeat`.
- [ ] **Step 6: Verify.**
  - Module gate: `./mvnw -pl clew-engine -am -Pci verify`.
  - Store contract.
  - Multinode.
  - Native: the jdbc and redis legs.
- [ ] **Step 7: Commit** as `refactor(tasks): one read-back for unknown outcomes`.

### Task 10: Replay and elicitation (B5, B14, B16, B17, B21, C5)

**Opus implementer; multinode ITs and native acceptance required.** (B5)

**Files:**
- Modify:
  - `clew-engine/.../replay/ElicitationShape.java` (`:155-176`, `:221-254`, `:414-427`,
    `:477-608`)
  - `Journal.java` (`:57-71`, `:112-119`, `:160-243`)
  - `RequestStateCodec.java:221-253`
  - `Round.java:228-264`
  - `Replay.java` (`:113-115`, `:190-205`)
  - `task/TaskSink.java`
  - the engine's `ClewContext` implementation
  - `clew-api/.../ClewContext.java` (`:214-324`)
  - `ElicitResult.java`
  - callers in `clew-conformance`, `clew-native-smoke` and `examples/*/TrailTools.java`
  - the other `elicitOrThrow` and unnamed `elicit` callers (pre-flight M-5): `clew-http`
    `TestEngines`, `clew-stdio-it` `StdioTestApp`, `clew-task-multinode` `MultiNodeApp`,
    autoconfigure `ReplayIT` and `TasksIT`, and about 10 engine tests
  - `tool/ToolSchemaGenerator.java`, only if Step 1's float test shows it is needed
- Test:
  - `ElicitationShapeTest`
  - `ElicitationFormTest`
  - `ElicitationOptionsTest`
  - `JournalTest`
  - `RoundTest`
  - `RequestStateCodecTest`
  - `ReplayTest`
  - `ElicitResultTest`
  - `ToolValidationTest`

**Interfaces:**
- Produces:
  - `ClewContext` keeps `<T> ElicitResult<T> elicit(String name, String message, Class<T> type)`
    and `<T> ElicitResult<T> elicit(String name, String message, Class<T> type,
    Consumer<ElicitForm> form)` (James's addition 2). The unnamed `elicit`, all three
    `elicitOrThrow` methods, `ElicitOptions` and `Choice` go.
  - `public interface ElicitForm` in `org.jwcarman.clew.api`:
    - `<T> ElicitForm choose(String component, Collection<T> items, Function<T, ?> value,
      Function<T, String> title)`: the choices for a `String` or enum component (a single
      choice), or a `List`/`Set` component (a multi-select);
    - `<T> ElicitForm choose(String component, Collection<T> items, Function<T, ?> value)`: the
      title is the value's text;
    - `ElicitForm defaultValue(String component, Object value)`: overrides a static
      `@Schema(defaultValue)`.
    - Errors are unchanged from today's `ElicitOptions`: an unknown component, choices on
      another type, or a default that does not fit fail with `IllegalArgumentException` naming
      the record and the component.
  - `default T ElicitResult.orElseThrow()` throws `ClewElicitationDeclinedException.declined()`
    or `cancelled()`.
  - `TaskSink` is package-private.
  - `Replay` has one `begin(request, ctx, boolean handOffAtFirstStep)` and one
    `settle(..., @Nullable TaskHandoff handoff)`. `TaskHandoff` stays.
  - `Round` has only its main constructor.

- [ ] **Step 1: Review Focus 2. Write `ElicitationShapeTest`:**
  - `an_int_answer_beyond_int_range_is_refused` (`3000000000`, gives -32602);
  - `a_long_answer_beyond_long_range_is_refused`;
  - `a_float_answer_beyond_float_range_is_refused` (`1e39`);
  - `a_fractional_answer_for_an_int_is_refused` (`1.5`);
  - `a_number_answer_for_a_boolean_is_refused`;
  - `an_answer_outside_the_offered_choices_is_refused`.

  Run them green on today's code.
- [ ] **Step 2: B5.**
  - **Delete:** `checked`, `integral`, `exact`, `range`, `fitsFloat`, `fitsDouble`, `isValue*`,
    the `INTEGERS`/`NUMBERS` tables, `MAX_INTEGER_DIGITS`, `SIGNIFICAND_BITS`, the second (form)
    validator, `withUniqueSets`, and the `ElicitationShapeTest`/`ElicitationFormTest` cases that
    pin only those helpers.
  - **Instead:** one compiled schema, the full schema with the form customizer's choices and
    defaults merged in (as `requestedSchema(options)` builds them today). Validate once, then bind with the
    application `JsonMapper` (two mappers). The mapper refuses integral overflow, and `read`
    maps that to -32602.
  - **If `1e39` binds to `Infinity`:** add `minimum`/`maximum` of `±Float.MAX_VALUE` (and
    `±Double.MAX_VALUE`) to `ToolSchemaGenerator`'s `float`/`double` schemas. Add the twin
    `ToolValidationTest.a_float_argument_beyond_float_range_is_refused`, so tools are covered
    too.
  - **Guard kept:** all of Step 1's tests.
- [ ] **Step 3: B14.**
  - **Delete:** `MAX_FORMS`, the LRU map, and the cache-reuse tests.
  - **Instead:** the no-options form, computed once; compile per call when options are given.
- [ ] **Step 4: B16.**
  - **Delete:** `Sizes`, the lazy `encodedSize`, `UNKNOWN = -1` and the race note.
  - **Instead:** each entry stores its encoded size when `node(entry)` builds it.
    `encodedSize = 2 + sum + (n - 1)`.
  - **Guard kept:** `RoundTest`'s journal-cap cases (`clew.replay.max-journal-size` stays).
- [ ] **Step 5: B17.**
  - **Delete:** the field-by-field post-GCM checks in `RequestStateCodec.payload()` and
    `Journal.fromJson`, and their malformed-payload tests.
  - **Instead:** one `try { ... } catch (RuntimeException e) → InvalidRequestState("payload is not valid")`.
    Keep the `Journal` rule that only the last entry may be pending.
  - **Guard kept:** `RequestStateCodecTest`'s tampered-token, wrong-key and expired cases. They
    give the uniform `Invalid requestState`.
- [ ] **Step 6: B21.** Narrow `TaskSink`. Delete `Round`'s two test constructors; `RoundTest`
  builds `Round.Execution` and uses the main constructor. Collapse the `Replay` overloads.
- [ ] **Step 7: C5.**
  - **Delete:** the four methods.
  - **Instead:** `orElseThrow()`. Positional keys (`elicit-<n>`) go, so callers name each
    elicitation (`"item-" + i` in a loop).
  - **Proof:** `ElicitResultTest`:
    - `or_else_throw_returns_the_accepted_value`;
    - `or_else_throw_throws_declined`;
    - `or_else_throw_throws_cancelled`.
  - Update every caller so the reactor compiles. Task 11 aligns idioms.
- [ ] **Step 7b: the form customizer (James's addition 2).**
  - **Delete:** `ElicitOptions`, `Choice` and their tests; every caller moves to the customizer.
  - **Instead:** `ElicitForm`, as in Interfaces, implemented by a package-private engine class.
    It builds the same per-call choices and defaults that `ElicitOptions` built.
  - **Enum titles:** a component of enum type offers its constants as choices, titled by
    `@Schema(title)` on each constant (the constant's name otherwise). This needs no customizer.
  - **Tests,** moving `ElicitOptionsTest`'s cases, plus:
    - `choose_builds_titled_choices_from_domain_objects`;
    - `choose_without_a_title_function_titles_by_value`;
    - `choose_on_a_list_component_is_a_multi_select`;
    - `an_enum_component_takes_its_titles_from_schema_on_the_constants`;
    - `default_value_overrides_the_static_schema_default`;
    - `choose_on_an_unknown_component_fails_naming_record_and_component`.
- [ ] **Step 8: Verify.**
  - Module gate: `./mvnw -pl clew-api,clew-engine,clew-conformance,clew-native-smoke,clew-http,clew-stdio-it,clew-task-multinode,clew-spring-boot-autoconfigure -am -Pci verify`
    (the last four hold elicit callers; pre-flight M-5).
  - Dependents compile.
  - Conformance (its elicitation scenarios), with `CLEW_CONFORMANCE_PORT=8093` (pre-flight H-1).
  - Examples.
  - Multinode.
  - Native, all legs.
- [ ] **Step 9: Commit** as `refactor(replay): one validation for elicited answers; two elicit methods`.

### Task 11: Public API and wire model (spec-area packages, C3, C4, C13, C15, C16, C24)

**Files:**
- Move within `clew-model` into spec-area subpackages (James, 2026-12-19; replaces C1 and C2,
  which are dropped: the model mirrors the spec, and every spec type stays public and present):
  - `org.jwcarman.clew.model` (root) keeps `Annotations`, `Icon`, `Role`, `ResultType`,
    `CacheScope`, `InputRequiredResult` and `ProgressNotificationParams`;
  - `.server`: `DiscoverResult`, `ServerCapabilities`, `Implementation`, `ProtocolVersion`;
  - `.content`: `ContentBlock`, `TextContent`, `ImageContent`, `AudioContent`,
    `EmbeddedResource`, `ResourceLink`;
  - `.tool`: `Tool`, `ToolAnnotations`, `CallToolRequestParams`, `CallToolResult`,
    `ListToolsResult`;
  - `.prompt`: `Prompt`, `PromptArgument`, `PromptMessage`, `GetPromptResult`,
    `ListPromptsResult`;
  - `.resource`: `Resource`, `ResourceTemplate`, `ResourceContents`, `TextResourceContents`,
    `BlobResourceContents`, `ReadResourceResult`, `ListResourcesResult`,
    `ListResourceTemplatesResult`;
  - `.completion`: `CompleteResult`;
  - `.elicitation`: `ElicitRequest`, `ElicitRequestFormParams`;
  - `.task`: `CreateTaskResult`, `GetTaskResult`, `TaskStatus`.
  - Each new package gets a `package-info.java` naming its spec section (and `@NullMarked`
    if the root's has it).
- Modify:
  - `clew-model/.../package-info.java`
  - `clew-api/.../ClewParam.java:59`
  - `ClewContext.java` (`:100-102`, `:146-192`)
  - `ClewToolException.java`
  - `ProtocolError.java`
  - `ClewPrompt`/`ClewCompletion`/`ClewResource`/`ClewResourceTemplate` Javadoc
  - engine `HandlerMethod.java:199` (the one reader of `ClewParam.required()`) and the
    `@ClewParam(required = false)` error messages in `CompletionSignature.java:113,120`. Do not
    touch `ToolSchemaGenerator.java:390`, which reads `HandlerParameter.required()` (pre-flight
    H-8)
  - `CustomInputSchema` (Task 3; it took `RegisteredTool:261-263`, which holds the same message)
  - `ResourceHandlers.java:295` and the `HandlerFailures:75` Javadoc, which use
    `ProtocolError.resourceNotFound` (pre-flight M-6)
  - `ClewRuntimeHints` (the package names)
  - `clew-benchmarks`
  - `ConformanceTasks.java:70`
  - `examples/http/.../TrailTools.java`, `TrailResources.java` and
    `examples/stdio/.../TrailTools.java`
- Test: `SchemaConformanceTest` (moves with the types), `TaskModelTest`, `FactoriesTest`
  (`Server_capabilities` and `Input_required`), `ClewToolExceptionTest`, the 7 test files using
  `required = false` (with 5 main files, not "12 test files"; pre-flight H-8),
  `CustomInputSchemaTest`, `CompletionSignatureTest` and `ResourceHandlersTest`

**Interfaces:**
- Produces:
  - `clew-model`'s spec-area packages as listed under Files. Every type stays public; no type
    is deleted.
  - `<T> T stepWithKey(String name, Class<T> type, Function<StepKey, T> work)` and
    `stepWithKey(String name, TypeRef<T> type, Function<StepKey, T> work)`. `step` keeps the two
    `Supplier` forms.
  - `ClewToolException` holds a `transient ToolError` and exposes only `toolError()`.
  - `@ClewParam` has no `required`. `ProtocolError.resourceNotFound` is gone.

- [ ] **Step 1: Pin.**
  - `ResourceHandlersTest.a_null_return_is_resource_not_found_with_the_requested_uri` (C13).
  - `ToolSchemaGeneratorTest`:
    - `an_optional_argument_is_not_required`;
    - `a_nullable_argument_is_not_required` (C4).
  - `CustomInputSchemaTest.a_required_primitive_error_names_optional_or_nullable` and
    `CompletionSignatureTest.a_required_primitive_error_names_optional_or_nullable`. The new
    message is "declare it Optional or @Nullable". Both fail first. They do not belong in
    `HandlerMethodTest`: `HandlerMethod`'s primitive message is about `@Nullable` on a primitive
    (pre-flight H-8).
- [ ] **Step 2: spec-area packages.**
  - **Move:** the types as listed under Files, with `git mv`, so history follows. Update
    imports across every module, the examples and the tests.
  - **Native hints:** `ClewRuntimeHints` (and any other registrar or `@RegisterReflectionForBinding`
    that names the model package) must cover every subpackage. Add
    `ClewRuntimeHintsTest.every_model_type_has_a_reflection_hint`: scan `clew-model`'s classes
    with Spring's `ClassPathScanningCandidateComponentProvider` (or the existing scanner) and
    assert `RuntimeHintsPredicates.reflection().onType(type)` for each.
  - **Proof:** `SchemaConformanceTest`, the hint test, and the native conformance leg.
- [ ] **Step 3: C3.**
  - **Delete:** the compact-constructor checks and `requirePayload` in `GetTaskResult`, the
    checks in `CreateTaskResult`, `withMeta` on the four types, `TaskStatus.isKnown`, and the
    `TaskModelTest`/`Input_required` cases that pin them.
  - **Proof:** the conformance `tasks-*` scenarios and the engine's `TaskResults` tests.
- [ ] **Step 3b: `@Schema` is the one description annotation (James's addition 1).**
  - **Delete:** `@ClewParam.title()` and `@ClewParam.description()`, the code that reads them,
    and the precedence rule between them and `@Schema`.
  - **Instead:** descriptions, titles and static defaults come only from `@Schema`, on
    parameters and record components alike. `${…}` placeholders resolve in `@Schema`
    `title`/`description` through the same resolver `@ClewParam` used. `@ClewParam` keeps
    `name` and `header`.
  - **Move every use** in main, tests, `clew-conformance`, `clew-native-smoke`, `clew-stdio-it`,
    `clew-benchmarks` and `examples/`. `git grep -n 'ClewParam(.*\(description\|title\)'` must
    come back empty.
  - **Tests:**
    - `a_schema_description_on_a_tool_parameter_reaches_the_input_schema`;
    - `a_schema_title_on_a_record_component_reaches_the_elicited_form`;
    - `a_placeholder_in_a_schema_description_is_resolved`;
    - `clew_param_name_and_header_still_apply`.
- [ ] **Step 3c: the Java type is the only optional rule (James, 2026-12-19).**
  - **Rule:** a parameter or record component is optional exactly when its type is `Optional`,
    `OptionalInt`, `OptionalLong` or `OptionalDouble`, or it is a non-primitive with a known
    `@Nullable`. Nothing else makes it optional or required.
  - **Delete:** `AnnotationModules.requiredByAnnotation`/`nullableByAnnotation`,
    `SwaggerParameterKeywords.required`/`nullable`, and every caller that adds them to clew's rule.
  - **Refuse at startup:** `@Schema(requiredMode = …)` other than `AUTO`, `@Schema(nullable = true)`
    and the deprecated `@Schema(required = true)` on any handler parameter or on a component of a
    record clew generates a schema for. The `IllegalStateException` names the handler (or record),
    the parameter or component, and the fix: "declare it Optional or @Nullable instead".
  - **Swagger is mandatory:** `clew-api` (or the module that owns the generator, whichever exposes
    `@Schema` to users) depends on `io.swagger.core.v3:swagger-annotations` at compile scope.
    Delete the `SWAGGER` presence flag and its fallback branches; keep `jsonschema-module-swagger-2`
    where the generator needs it. `dependency:analyze` must stay clean.
  - **Tests:**
    - `a_schema_required_mode_on_a_parameter_fails_startup_naming_the_fix`;
    - `a_schema_nullable_on_a_record_component_fails_startup_naming_the_fix`;
    - `an_optional_component_is_not_required_and_a_primitive_is`;
    - delete the tests that pinned `requiredMode = REQUIRED` forcing a component required.
- [ ] **Step 3d: LLM-friendly defaults (James, 2026-12-19).**
  - **Names:** a handler's default name becomes its method name in snake_case (`findTrails` →
    `find_trails`; an acronym stays one word, as `HandlerNames` does today). Update
    `HandlerNames`, its tests and the `@ClewTool`/`@ClewPrompt`/`@ClewResource`/
    `@ClewResourceTemplate` Javadoc. Remove explicit `name = "…"` from examples, tests and fixtures
    wherever it now equals the default.
  - **Handler descriptions are required:** a tool, prompt, resource or resource template whose
    `description` is blank (after `${…}` resolution) fails startup:
    `IllegalStateException("add description = \"…\" to @ClewTool on TrailTools.findTrails")`,
    naming the annotation, the class and the method.
  - **Model-facing parameter descriptions are required:** every tool parameter, every component of
    a record a tool takes as its arguments, every prompt argument and every resource-template
    variable needs `@Schema(description = …)`. A blank one fails startup:
    "add @Schema(description = \"…\") to parameter maxMiles of TrailTools.findTrails" (for a
    record component, name the record and the component). Injected parameters (`ClewContext`,
    `ClewIdentity`, and any other parameter clew resolves itself) are exempt. Elicited records are
    exempt: their forms are for people, and titles stay optional everywhere.
  - **Fixtures:** add descriptions across `clew-conformance`, `clew-native-smoke`, `clew-stdio-it`,
    `clew-benchmarks`, `examples/` and the engine and autoconfigure tests. A test that builds a
    deliberately bare handler goes through the scanner's own failure path, not around it.
  - **Tests:**
    - `the_default_name_is_snake_case`;
    - `a_tool_without_a_description_fails_startup_naming_the_fix`;
    - `a_tool_parameter_without_a_description_fails_startup_naming_the_fix`;
    - `a_record_argument_component_without_a_description_fails_startup_naming_record_and_component`;
    - `an_injected_context_parameter_needs_no_description`;
    - `an_elicited_record_needs_no_descriptions`.
- [ ] **Step 4: C4.**
  - **Delete:** `ClewParam.required()` and the `clewParam.required()` term at
    `HandlerMethod:199`, its one reader. `HandlerParameter.required()` (read at
    `RegisteredTool:261`, `CompletionSignature:117` and `ToolSchemaGenerator:390`) encodes
    Optional and `@Nullable` and stays (pre-flight H-8).
  - **Instead:** `Optional` or `@Nullable`. Rewrite the two `@ClewParam(required = false)` error
    messages (`CustomInputSchema`, `CompletionSignature`) to say "declare it Optional or
    @Nullable", and the `ClewPrompt`/`ClewCompletion` Javadoc. Switch the 7 test files, the
    5 main files and `ConformanceTasks` to `@Nullable`.
  - **Proof:** Step 1's C4 tests.
- [ ] **Step 5: C13.**
  - **Delete:** `ProtocolError.resourceNotFound` and its tests.
  - **Instead:** return `null`. `TrailResources` returns null. The engine's own null-result path
    (`ResourceHandlers.notFound`, `:295`) builds the error itself, as
    `ProtocolError.invalidParams("Resource not found").withData(Map.of("uri", uri))` or a
    private helper (pre-flight M-6).
- [ ] **Step 6: C15.** Rename the keyed `step` forms, delete the cast paragraph, and update the
  callers (engine tests, conformance, smoke and examples).
- [ ] **Step 7: C16.**
  - **Delete:** the `code`/`details` fields and accessors.
  - **Instead:** `toolError()`. The engine reads it.
  - **Proof:** `ClewToolExceptionTest`.
- [ ] **Step 8: C24.**
  - The examples use `ctx.elicit(name, ...).orElseThrow()` and `return null` for a missing
    resource, as the docs will.
  - Explicit `name = "snake_case"` stays in both the examples and the docs, which already agree.
    Task 16 adds one sentence that shows the kebab-case default.
- [ ] **Step 9: Verify.**
  - Module gate: `./mvnw -pl clew-model,clew-api,clew-engine,clew-spring-boot-autoconfigure,clew-conformance,clew-benchmarks -am -Pci verify`.
  - Dependents compile.
  - Conformance, with `CLEW_CONFORMANCE_PORT=8093` (pre-flight H-1).
  - Examples.
  - Native: the conformance leg.
- [ ] **Step 10: Commit** as `refactor(api): handler-facing model only; one way per idiom`.

### Task 12: Identity and OAuth2 (C8, C11, C17, C18, C21)

**Opus implementer; multinode ITs and native acceptance required.** (C11)

**Files:**
- Modify:
  - `clew-api/.../ClewIdentity.java` (`:44-47`, `:129`, `:148-200`)
  - `ClewIdentityResolver.java:31`
  - `clew-oauth2/.../JwtIdentityResolver.java:44`
  - `ClewOAuth2Settings.java` (`:298-303`, `:364-370`, `:386-439`)
  - `ClewOAuth2Configurer.java:149`
  - `clew-spring-boot-autoconfigure/.../oauth2/ClewOAuth2AutoConfiguration.java:168-171`
- Delete: `clew-oauth2/.../HeaderOnlyBearerTokenResolver.java` and its test
- Test:
  - `ClewIdentityTest`
  - `TaskIdentityTest:124-188`
  - `TaskJsonTest`
  - `RedisTaskFieldsTest:128`
  - `TaskStoreContract:86,476`
  - `JwtIdentityResolverTest:209`
  - `ClewOAuth2SettingsTest`
  - `ClewOAuth2AutoConfigurationTest`
  - `ClewOAuth2ConfigurerTest` (the C17 guard tests; pre-flight L-12)
  - `SecuredExampleIT`

**Interfaces:**
- Produces:
  - `ClewIdentity.key()` keeps exactly today's text, `["iss","sub"]` or `[null,"sub"]`. It is
    written with `tools.jackson.core.io.JsonStringEncoder.getInstance().quoteAsString(...)`
    (Jackson's encoder, not a mapper).
  - An integer claim is a `Long`. A `BigInteger` that fits is narrowed; a larger one is refused,
    and the resolver leaves it out.

- [ ] **Step 1: Review Focus 3. Write `ClewIdentityTest`:**
  - `keys_differ_when_a_quote_moves_between_issuer_and_subject`;
  - `a_null_issuer_and_the_issuer_null_have_different_keys`;
  - `control_characters_are_escaped_as_json` (the existing escaping cases stay as the spec).

  Run them green before you change anything.
- [ ] **Step 2: C11.**
  - **Delete:** `appendJsonString` and `HEX`.
  - **Instead:** `JsonStringEncoder`.
  - **Guard kept:** Step 1's tests; the TCK owner assertions use `caller.key()`.
- [ ] **Step 3: C8.**
  - **Delete:** the `BigInteger` claim kind, the contradicting Javadoc, and the round-trip test
    cases in the test files above (pre-flight L-12).
  - **Proof:** `ClewIdentityTest.a_big_integer_claim_that_fits_becomes_a_long` and
    `JwtIdentityResolverTest.an_integer_claim_beyond_long_is_left_out`.
- [ ] **Step 4: C17.**
  - **Delete:** `HeaderOnlyBearerTokenResolver` and its test.
  - **Instead:** Spring's default resolver; set none in `ClewOAuth2Configurer`.
  - **Guard kept:** `ClewOAuth2ConfigurerTest`:
    - `a_token_only_in_the_query_string_is_unauthenticated` (401);
    - `a_header_token_authenticates_even_with_a_query_token`.
- [ ] **Step 5: C18.**
  - **Delete:** `isSafePath`/`isSafeSegment`, the `offline_access` ban, the RFC 6749
    scope-grammar parser, and their tests.
  - **Instead:**
    - The `resource` checks stay.
    - A scope is refused when it holds whitespace, `"`, `\`, CR or LF.
    - `clew.http.path` is refused when it holds `"`, CR or LF.
  - **Guard kept:**
    - `ClewOAuth2SettingsTest.a_scope_with_a_quote_is_refused`;
    - `a_path_with_a_quote_is_refused`;
    - the existing resource cases.

    Every rejection fails startup, before anything reaches a `WWW-Authenticate` header.
- [ ] **Step 6: C21.**
  - **Delete:** `getIfUnique(JwtAuthenticationConverter::new)` and its INFO log.
  - **Instead:** `getIfAvailable(JwtAuthenticationConverter::new)`.
  - **Proof:** `ClewOAuth2AutoConfigurationTest.two_jwt_authentication_converters_fail_startup`
    and `no_converter_uses_the_default_quietly`.
- [ ] **Step 7: Verify.**
  - Module gate: `./mvnw -pl clew-api,clew-oauth2,clew-engine,clew-task-tck,clew-spring-boot-autoconfigure -am -Pci verify`.
  - Store contract.
  - Examples (`SecuredExampleIT`).
  - Multinode.
  - Native: the jdbc and redis legs.
- [ ] **Step 8: Commit** as `refactor(identity): Jackson-written keys, Long claims, Spring's token resolver`.

### Task 13: Transports and settings (C6, C7, C19, C23, C9, D9, C10, D20)

**Opus implementer; multinode ITs and native acceptance required.** (C6, C10)

**Files:**
- Modify:
  - `clew-engine/.../GuardedSink.java` (it moved there in Task 3)
  - `ClewEngine.java` (`handle`, and `handleNotification` `:155-168`)
  - `clew-http/.../ClewHttpController.java` (constructors, `@Autowired`, `:95`, `run`
    `:245-285`, notifications `:287-302`)
  - `HttpResponseSink.java`
  - `ClewHttpSettings.java`
  - `PrincipalIdentityResolver.java` (fold it into `ClewIdentityResolver.fromUserPrincipal()`)
  - `clew-http/.../package-info.java`
  - `clew-stdio/.../StdioTransport.java` (`:79`, `:188`, `:209-256`)
  - `StdioResponseSink.java:74`
  - `StdioSettings.java`
  - `ClewHttpAutoConfiguration.java` (`:55-59`, `:92-136`)
  - `ClewStdioAutoConfiguration.java` (`:62-66`, `:108-121`)
  - `ClewOAuth2AutoConfiguration.java:109`
  - `ClewEngineAutoConfiguration` (the override count)
- Test:
  - `ClewEngineTest`
  - `ClewHttpControllerTest`
  - `StdioTransportTest`
  - `ClewHttpSettingsTest`
  - `StdioSettingsTest`
  - `ClewHttpAutoConfigurationTest` (`:123`, `:155-165`)
  - `ClewStdioAutoConfigurationTest`
  - `ClewOAuth2ConfigurerTest:149`
  - `PrincipalIdentityResolverTest`
  - `ResponseThreadingIT`
  - `ClewHttpTimeoutIT`
  - `StdioProcessIT`

**Interfaces:**
- Produces:
  - `ClewEngine.handle` guarantees one response. When the dispatch returns or throws with no
    response sent and `!cancelRequested()`, it calls `guarded.tryRespond(<-32603>)` and logs
    the "ended without a response" WARN once. Before that fallback it clears the thread's
    interrupt, as HTTP does today with `Thread.interrupted()` before answering a still-connected
    client (pre-flight M-8). Only a `VirtualMachineError` is rethrown after the one response;
    an `AssertionError` or any other `Error` gets the one -32603 and is not rethrown
    (pre-flight L-14).
  - The transports lose `responded()`, `abort`, their copy of the WARN, and stdio's
    `requireOpen`.
  - Notifications: HTTP answers 202 and stdio drops the line, each with a DEBUG log on the
    reader or servlet thread. `ClewEngine.handleNotification` goes if it has no caller left.
  - Both request-thread builders set `.inheritInheritableThreadLocals(false)`.
  - `ClewHttpController` has one constructor, with no `@Autowired`.
  - Settings:
    - The settings record's constructor is the one validator. Its messages start with the
      kebab-case field name and a colon, as in `max-request-bytes: ...`.
    - `toSettings` wraps each `IllegalArgumentException` with the prefix `clew.http.` or
      `clew.stdio.`, giving `clew.http.allowed-origins: ...`.
    - The `DEFAULT_*` constants, the null-defaulting, the `MAX_REQUEST_TIMEOUT` check, the
      throwaway instance and `ClewHttpSettings.defaults()` go.
    - One `MAX_REQUEST_BYTES_LIMIT` check stays.
  - The settings beans `ClewHttpSettings`, `StdioSettings` and `ClewOAuth2Settings` lose
    `@ConditionalOnMissingBean`. `clew-http`'s `package-info` drops the "supported exception"
    for `ClewHttpSettings`. Supported overrides drop from eight to seven (only `ClewHttpSettings`
    of the three settings beans is among the ten today, so ten, minus A1's two conventions in
    Task 5, minus one); update the Javadoc count (pre-flight H-10).

- [ ] **Step 1: Review Focus 1. Write `ClewEngineTest`:**
  - `a_handler_that_never_responds_gets_one_internal_error`;
  - `a_cancelled_request_gets_no_response`;
  - `a_handler_that_responds_then_throws_sends_nothing_more`;
  - `a_virtual_machine_error_is_rethrown_after_the_one_response` (use a `StackOverflowError`);
  - `an_assertion_error_gets_the_one_internal_error_and_is_not_rethrown` (pre-flight L-14);
  - `a_handler_that_leaves_the_thread_interrupted_and_returns_nothing_still_gets_its_one_error`
    (it pins the interrupt clear; pre-flight M-8).

  Each fails first, except `a_cancelled_request_gets_no_response` and probably
  `a_handler_that_responds_then_throws_sends_nothing_more`, which pass on today's engine and pin
  the behaviour (pre-flight L-13).
- [ ] **Step 2: C6.**
  - **Delete:** the transport copies listed above, and the transport tests for "ended without a
    response". Those tests move to Step 1's engine tests.
  - **Keep:** HTTP's `sink.complete()` after `engine.handle` returns.
  - **Proof:** Step 1's tests, `ResponseThreadingIT`, the HTTP disconnect and cancel ITs, and
    `StdioProcessIT`.
- [ ] **Step 3: C7.**
  - **Delete:** `acceptNotification`'s and `runNotification`'s thread and snapshot, stdio's
    `notice` thread and its `inFlight` tracking, `handleNotification`, and the tests that assert
    a notification reached the engine.
  - **Guard kept:** `ClewHttpControllerTest.a_notification_with_an_invalid_protocol_version_header_is_refused`.
    HTTP header validation still runs for notifications.
  - **Proof:** `a_notification_is_accepted_with_202` and the conformance suite's
    `notifications/*`.
- [ ] **Step 4: C19.** Write the tests first:
  - `ClewHttpControllerTest.a_request_thread_does_not_inherit_inheritable_thread_locals`;
  - `StdioTransportTest.a_request_thread_does_not_inherit_inheritable_thread_locals`.

  Then make the change.
- [ ] **Step 5: C23.**
  - **Delete:** the 3-argument constructor, `@Autowired`, `defaults()`, and
    `PrincipalIdentityResolver` (its test folds into the interface's test).
  - **Keep:** the null check on the user resolver in `identityOf`.
- [ ] **Step 6: C9 and D9.**
  - **Delete:** the duplicates listed above, and their duplicate tests in `ClewHttpSettingsTest`,
    `StdioSettingsTest` and the autoconfig tests.
  - **Proof:** one test per rule in the settings tests, and one message test per prefix in each
    autoconfig test:
    - `ClewHttpAutoConfigurationTest.a_bad_origin_names_its_property`;
    - `an_oversized_byte_limit_names_its_property`;
    - `ClewStdioAutoConfigurationTest.a_bad_limit_names_its_property`.
- [ ] **Step 7: C10 and D20.**
  - **Delete:** the three `@ConditionalOnMissingBean`s and the user-settings-bean tests.
  - **Instead:** properties only. `ClewOAuth2ConfigurerTest` builds its controller through the
    properties path, or through a package-visible test factory in `clew-http`'s test sources.
  - **Proof** that settings still reach the transports:
    - `ClewHttpAutoConfigurationTest.max_request_bytes_reaches_the_controller` (a body over
      `clew.http.max-request-bytes=1KB` is refused with 413);
    - `ClewStdioAutoConfigurationTest.the_line_limit_reaches_the_transport`;
    - `ClewHttpTimeoutIT`.
- [ ] **Step 8: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-http,clew-stdio,clew-oauth2,clew-spring-boot-autoconfigure,clew-stdio-it -am -Pci verify`.
  - Dependents compile.
  - Conformance, with `CLEW_CONFORMANCE_PORT=8093` (pre-flight H-1).
  - Examples.
  - Multinode.
  - Native, all legs.
- [ ] **Step 9: Commit** as `refactor(transports): engine guarantees one response; properties are the one config path`.

### Task 14: Autoconfigure wiring and generated metadata (D7, D19, D3, D8, D4, D2)

**Opus implementer; multinode ITs and native acceptance required.** (D7)

**Files:**
- Delete:
  - `ac/task/ConditionalOnClewTaskStore.java`
  - `ac/task/OnClewTaskStoreCondition.java`
  - `ac/task/TaskStoreRuntimeHints.java`
  - `ac/security/MethodSecurityRuntimeHints.java`
  - `ac/stdio/StdioRuntimeHints.java`
  - `ac/oauth2/ClewOAuth2RuntimeHints.java`
  - their four tests
  - most of `act/task/DurableStoreClasses.java`
  - `META-INF/spring-configuration-metadata.json`
  - `act/ClewConfigurationMetadataTest.java`
- Modify:
  - `ac/ClewProperties.java` (`:243-276`, and `Replay` `:174-188`)
  - `ac/task/ClewTaskStores.java`
  - `ac/task/redis/ClewRedisTaskStoreAutoConfiguration.java:53`
  - `ac/task/jdbc/ClewJdbcTaskStoreAutoConfiguration.java:55`
  - `ac/ClewEngineAutoConfiguration.java:300-309`
  - `ac/aot/ClewRuntimeHints.java`
  - `META-INF/spring/aot.factories`
  - `ac/ClewHandlerScanner.java` (`:411-489`)
  - the engine's `ToolRegistry`, `PromptRegistry`, `ResourceRegistry` and `CompletionRegistry`
    duplicate messages
  - the visibility and packages for D4
  - `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
  - `clew-spring-boot-autoconfigure/pom.xml`
- Test:
  - `TaskStoreSelectionTest`
  - `ClewPropertiesTest`
  - `ClewRuntimeHintsTest`
  - `ClewHandlerScannerEdgeTest`
  - `ClewEngineAutoConfigurationTest`
  - the registry tests
  - the redis and jdbc autoconfig tests

**Interfaces:**
- Consumes: clock-free store constructors (Task 7); the actuator cut to audit only (Task 5).
- Produces:
  - `ClewProperties.Tasks.store` is the enum `TaskStoreType { MEMORY, REDIS, JDBC }` and may be
    null (unset). Boot binds it case-insensitively.
  - `static int ClewProperties.intBytes(DataSize size, String property)`. It throws
    `IllegalArgumentException` naming `property` when the size is not positive or exceeds
    `Integer.MAX_VALUE`. Both journal caps use it.
  - Redis store auto-configuration: `@ConditionalOnProperty(name = "clew.tasks.store", havingValue = "redis", matchIfMissing = true)`.
    It is ordered before JDBC and has no `@ConditionalOnBean`.
  - JDBC store auto-configuration: the same, with `havingValue = "jdbc"`.
  - The memory bean is `@ConditionalOnMissingBean(TaskStore.class)`. It keeps one check: the
    property names a durable store whose module is absent.
  - `ClewRuntimeHints.probedNames()` includes every autoconfigure probe, listed as string
    literals. It is the one registrar. The probing classes keep their constants (package-private
    after D4), and one test per probing package asserts that its constant is among
    `ClewRuntimeHints.probedNames()` (pre-flight H-11).
  - After D4, these stay public:
    - the auto-configurations;
    - the five `*Properties`, with `TaskStoreType`;
    - `IdentityAuthentications`;
    - `ClewAuditEvents`.

    Everything else listed in D4 becomes package-private, with packages collapsed as needed:
    `task`, `task/redis` and `task/jdbc` fold into `task`, and `ClewTaskRunnerLifecycle` moves
    beside the engine auto-configuration. `ClewEngineAutoConfiguration.clock(...)` becomes
    package-private once no store auto-configuration calls it.

- [ ] **Step 1: Review Focus 5. Rewrite `TaskStoreSelectionTest` around the new matrix:**
  - `both_modules_and_no_property_choose_redis`;
  - `property_jdbc_with_both_modules_chooses_jdbc`;
  - `property_memory_always_chooses_memory`;
  - `property_redis_without_the_module_fails_naming_the_dependency`;
  - `a_durable_module_without_its_connection_fails_with_springs_missing_bean_message`;
  - `an_unknown_store_name_fails_listing_the_accepted_values`.
  (`TaskStoreSelectionTest` owns `an_unknown_store_name_fails_listing_the_accepted_values`;
  pre-flight L-15.)
- [ ] **Step 2: D19.**
  - **Delete:** the `VALID` list check, `ClewTaskStores.VALID`, and the two `maxJournalBytes`
    clamp helpers.
  - **Instead:** the enum, and `intBytes`.
  - **Proof:** `ClewPropertiesTest.a_journal_cap_over_two_gib_names_its_property`, and Step 1's
    `TaskStoreSelectionTest.an_unknown_store_name_fails_listing_the_accepted_values` (not
    repeated in `ClewPropertiesTest`; pre-flight L-15).
- [ ] **Step 3: D7.**
  - **Delete:** the custom condition and its annotation; `@ConditionalOnBean(DataSource / RedisConnectionFactory)`;
    `requireMemoryAllowed`'s "both present" and "no bean" branches; most of
    `DurableStoreClasses`.
  - **Instead:** the property conditions and ordering above.
  - **Proof:** Step 1.
- [ ] **Step 4: D3.**
  - **Delete:** the four registrars, their `aot.factories` lines and their tests.
  - **Instead:** `ClewRuntimeHints.probedNames()` lists each probed name as a string literal.
    The probing classes keep their own constants, which D4 makes package-private, so `aot`
    cannot read them (pre-flight H-11).
  - **Tests:** one per probing package, asserting that the prober's constant is among
    `ClewRuntimeHints.probedNames()`: `StdioOutputGuard.TRANSPORT`/`HTTP`,
    `MethodSecurityHandlerAccess.ROLES_ALLOWED`/`GRANTED_AUTHORITY_DEFAULTS`,
    `ClewOAuth2AutoConfiguration.DISPATCHER_SERVLET_PATH` and `ClewTaskStores.*_STORE_CLASS`.
    String drift fails them.
  - **Guard kept:** `ClewRuntimeHintsTest`'s parameterized probe case lists every probe, and
    the native legs check them.
- [ ] **Step 5: D8.**
  - **Delete:** the scanner's `Origin` and `Seen` records, `requireUnique`, and the two inline
    template and completer checks. Also delete the scanner's `signature.template().skeleton()`
    use (`:418`) and Task 3's `ResourceTemplateSignature.skeleton()` accessor if nothing else
    needs it (pre-flight H-3).
  - **Instead:** each registry's duplicate message names both declarations with
    `HandlerMethod.describe()`.
  - **Proof:** `ClewHandlerScannerEdgeTest`'s duplicate cases, with updated text, and the
    registry tests.
- [ ] **Step 6: D4.** Narrow and move as above. Fix the imports file.
  - **Proof:**
    - `ClewEngineAutoConfigurationTest`;
    - every auto-configuration test;
    - `git grep -nE 'public +((static|final|abstract|sealed) +)*(class|record|interface|enum|@interface)' clew-spring-boot-autoconfigure/src/main`
      lists only the types kept public, nested ones included (the old pattern missed
      `public static class`, `public enum` and nested `public record`; pre-flight L-15).
- [ ] **Step 7: D2.**
  1. Add `spring-boot-configuration-processor` as an optional dependency, with
     `annotationProcessorPaths` if the parent pins processors.
  2. Build once.
  3. Diff `target/classes/META-INF/spring-configuration-metadata.json` against the deleted
     hand-written file. For every property whose description, default or hint is missing from
     the generated file, write a line in the commit message body under the heading
     `Missing from generated metadata:`. Task 16 adds those to
     `additional-spring-configuration-metadata.json`.
  4. Delete the hand-written JSON and `ClewConfigurationMetadataTest`.
- [ ] **Step 8: Verify.**
  - Module gate: `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure,clew-task-jdbc,clew-task-redis -am -Pci verify`.
  - Dependents compile.
  - Examples (`JdbcTasksIT`, `RedisTasksIT`).
  - Multinode.
  - Native, all legs.
- [ ] **Step 9: Commit** as `refactor(autoconfigure): Boot conditions pick the store; one hints registrar; generated metadata`.

### Task 15: Native smoke case for a super-interface guard (D18)

**Files:**
- Modify: `clew-native-smoke/src/main/java/org/jwcarman/clew/smoke/SmokeDeclaredGuards.java`,
  `clew-native-smoke/src/test/java/org/jwcarman/clew/smoke/SmokeScenarios.java`,
  `JvmSmokeIT.java` and `NativeSmokeIT.java`

**Interfaces:**
- Consumes: nothing. It cuts nothing: `ClewHandlerAotProcessor`'s walk stays as it is.

- [ ] **Step 1: Write the case.**
  - The existing `Ledger` → `AuditedLedger` → `LedgerTools` case puts the guard two interfaces
    up, on a method the handler implements. Add the case it does not cover: a guard declared on
    a super-interface that the handler's class does not name directly, reached through a
    superclass.
    - `public interface Vault` declares `@PreAuthorize("hasAuthority('PERM_smoke:write')") String sealVault();`.
    - `public interface AuditedVault extends Vault {}`.
    - `public abstract static class VaultBase implements AuditedVault {}`.
    - `@Component public static class VaultTools extends VaultBase` declares
      `@ClewTool(name = "seal_vault", description = "Seals the vault") public String sealVault()`.
  - In `SmokeScenarios`, add `assertAnInheritedSuperInterfaceGuardRefusesAtCallTime()`. It calls
    `assertRefused("seal_vault", Map.of(), "vault sealed")`. Wire it into `JvmSmokeIT` and
    `NativeSmokeIT`.
- [ ] **Step 2: Verify.**
  - Module gate: `./mvnw -pl clew-native-smoke -am -Pci verify` (JVM).
  - Native: the jdbc and redis legs pass.
- [ ] **Step 3: Experiment, not committed.** On a scratch branch, remove the interface half of
  `registerDeclaringSupertypes` and run the jdbc leg on hodor.
  - Record the result in the commit message: "super-interface guard holds without the interface
    walk: yes/no".
  - Discard the scratch branch. James rules on any cut later.
- [ ] **Step 4: Commit** as `test(native-smoke): guard on an inherited super-interface`.

### Task 16: Docs site, README, llms.txt, CHANGELOG and metadata (D15 and every cut's docs)

**Sonnet implementer; Opus reviewer.** The reviewer checks every page against the post-9b code,
not against the old README.

**Files:**
- Create, under `docs/guides/`:
  - `getting-started.md`
  - `tools.md`
  - `prompts.md` (including templates and placeholders in annotations)
  - `resources.md` (resources and templates)
  - `completion.md`
  - `elicitation.md`
  - `tasks.md` (tasks and task stores)
  - `security.md` (OAuth2 and method security)
  - `transports.md` (Streamable HTTP and stdio)
  - `native-image.md`
  - `observability.md` (metrics, tracing and audit)
- Create also:
  - `docs/configuration.md`, the configuration reference;
  - `clew-spring-boot-autoconfigure/src/main/resources/META-INF/additional-spring-configuration-metadata.json`,
    only if Task 14's commit lists anything missing.
- Modify:
  - `mkdocs.yml` (the nav, and `exclude_docs`, which gains `notes/` so the tracked rationale
    ledgers under `docs/notes/` are not published or checked under `--strict`; the theme block
    and `extra_css` stay as they are; pre-flight L-16)
  - `README.md`
  - `llms.txt`
  - `CHANGELOG.md` (`[Unreleased]`)
  - `docs/examples.md` (it stays at its path)
- Unchanged: `docs/index.md` (the hero), `docs/stylesheets/jwcarman.css` and `clew.css`

**Interfaces:**
- Consumes: the post-9b API from Tasks 1–15.
- Produces: this nav:

```yaml
nav:
  - Home: index.md
  - Guides:
      - Getting Started: guides/getting-started.md
      - Tools: guides/tools.md
      - Prompts: guides/prompts.md
      - Resources and Templates: guides/resources.md
      - Completion: guides/completion.md
      - Elicitation: guides/elicitation.md
      - Tasks and Task Stores: guides/tasks.md
      - Security: guides/security.md
      - Transports: guides/transports.md
      - Native Image: guides/native-image.md
      - Observability: guides/observability.md
      - Examples: examples.md
  - Configuration: configuration.md
  - Reference:
      - API (Javadoc): https://javadoc.io/doc/org.jwcarman.clew/clew-api
      - Changelog: https://github.com/jwcarman/clew/blob/main/CHANGELOG.md
```

- [ ] **Step 1: Map the headings.** Before writing, list every `##`/`###` heading of the current
  `README.md` (`grep -n '^##' README.md`). Write each heading's destination (a page and a
  section), or "removed by <finding>", into the PR description.
  - Sections that only described removed features are marked removed:
    - the health and info contributors (D5, D6);
    - task-state audit (D11);
    - `@PreFilter`/`@PostFilter` (D12, now a refusal);
    - `--keep` (D14);
    - convention beans (A1);
    - `elicitOrThrow` and positional elicit (C5);
    - `@ClewParam(required)` (C4);
    - `ProtocolError.resourceNotFound` (C13);
    - `BigInteger` claims (C8);
    - settings-bean overrides (C10, D20);
    - the `MODE_GLOBAL` caveat (now refused, C20);
    - the `MODE_INHERITABLETHREADLOCAL` caveat (C19).
  - Benchmarks and "What's in a name?" move to `getting-started.md`'s end or stay in the README;
    choose and record which.
- [ ] **Step 2: Write the guide pages and `configuration.md`.**
  - Describe the API as it stands after 9b:
    - `stepWithKey`;
    - `elicit(...).orElseThrow()`;
    - `return null` for a missing resource;
    - `Optional`/`@Nullable` for optional arguments;
    - `GlobalObservationConvention<ClewRequestObservationContext>` beans for custom names;
    - the call audit only;
    - D7's store selection and its Redis-wins default;
    - `clew.tasks.store` as an enum;
    - the startup refusals (`MODE_GLOBAL`, two `JwtAuthenticationConverter`s, two
      `ObservationRegistry` or `Clock` beans, `@PreFilter`/`@PostFilter`);
    - `native-acceptance.sh`'s `--leg`, `--host` and `--no-mise`.
  - Add the kept-finding notes:
    - In `tools.md` and `elicitation.md`, James's addition 1: `@Schema` describes a value and
      `@ClewParam` only names it or mirrors it into a header. Show enum constant titles and
      `form.choose(…)`.
    - C22 in `transports.md`: `clew.http.request-timeout` overrides
      `spring.mvc.async.request-timeout`, and carries the time left across the streaming
      hand-over.
    - C24 in `tools.md`: one sentence showing that the default tool name is the method name in
      kebab-case.
  - `configuration.md` lists every `clew.*` property, its type and its default, from the
    generated metadata.
- [ ] **Step 3: Shrink the README** to about the size of the siblings' READMEs. Keep:
  - the logo `<h1>` and the badge block exactly as they are;
  - the pitch;
  - a quick start (dependency plus one `@ClewTool`);
  - the module table;
  - a link to `https://jwcarman.org/clew/`;
  - the Acknowledgements and License sections exactly as they are.
- [ ] **Step 4: Rewrite `llms.txt`** to the `oss-repo-standard` `templates/llms.txt.md` shape,
  modelled on `~/IdeaProjects/bulla/llms.txt`:
  - the `# Clew` title and a one-sentence blockquote;
  - the Maven coordinates (`org.jwcarman.clew`: import `clew-bom`, then add
    `clew-streamable-http-spring-boot-starter` or `clew-stdio-spring-boot-starter`), and the
    pre-1.0 stability line;
  - the rules an agent needs, each checked against the post-9b code. It must not restate the
    manual, and it must drop every removed feature (for example, the `TaskStore` method list
    becomes the 11 methods).
- [ ] **Step 5: CHANGELOG `[Unreleased]`.**
  - It stays Added-only and pre-release: edit the existing entries in place so they state
    current behaviour. Add no Changed or Removed sections.
  - Touch at least the entries at lines 56, 137, 212, 284, 337–371, 471–473, 505, 532, 562,
    580, 625–698, 820, 851, 868, 874–881, and any entry Tasks 1–15 made stale (grep each
    finding's removed name).
- [ ] **Step 6: Metadata.** Write `additional-spring-configuration-metadata.json` with every
  entry Task 14 listed as missing, then rebuild. The generated
  `target/classes/META-INF/spring-configuration-metadata.json` must then hold a description
  for every `clew.*` property.
- [ ] **Step 7: Verify.**
  - Run `python3 -m venv /tmp/clew-docs && /tmp/clew-docs/bin/pip install -r docs/requirements.txt && /tmp/clew-docs/bin/mkdocs build --strict`.
    It must pass with no warnings.
  - Every heading from Step 1 has a destination.
  - `git grep -n -e elicitOrThrow -e releaseLease -e failAbandoned -e resourceNotFound -e 'required = false' -e ClewRequestObservationConvention -e clewTaskStore -e 'info.clew' -e MCP_TASK_STATE -e '[-][-]keep' -- README.md llms.txt docs/*.md docs/guides CHANGELOG.md`
    prints nothing.
  - Module gate: `./mvnw -pl clew-spring-boot-autoconfigure -am -Pci verify`.
- [ ] **Step 8: Commit** as `docs: move the manual onto the site; trim README and llms.txt`. Then
  run the gate.
