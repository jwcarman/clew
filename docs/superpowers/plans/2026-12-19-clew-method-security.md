# Spring Method Security (7a) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Handlers honour Spring Security's own `@PreAuthorize` and `@Secured`:
- what a caller may not use is hidden from `tools/list`, `prompts/list`, `resources/list` and
  `resources/templates/list`;
- every call is checked;
- an `AccessDeniedException` becomes a JSON-RPC error;
- tasks are checked at acceptance.

There are no clew annotations and no guard SPI.

**Architecture:**
- The engine stays Spring-free. It gains a small internal seam, `HandlerAccess` and `HandlerGate`
  in `org.jwcarman.clew.engine.access`. Startup asks it for one gate per handler, and the
  handler's `HandlerInvoker` holds that gate.
- `clew-spring-boot-autoconfigure` implements the seam with Spring's own
  `PreAuthorizeAuthorizationManager` and `SecuredAuthorizationManager`, configured from the
  application's beans.
- It also rebuilds an `Authentication` from a stored `ClewIdentity` for task runs and for
  transports with no live principal.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Security 7.2.1 (`authorization.method`, SpEL),
methodical 0.14.0 (`MethodInterceptor`), Jackson 3.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §5 (the engine is Spring-free), §9.3
  (identity and ownership) and §11 (slim OAuth2).
- The roadmap row 7a in `docs/superpowers/plans/2026-12-17-clew-roadmap.md`.
- The 6b performance note in `docs/superpowers/plans/2026-12-18-clew-polish-carryovers.md`.
- `docs/superpowers/plans/2026-12-18-clew-m7-carryovers.md` names no 7a item. Its `ClewIdentity`
  claim rules bind the rebuild in Decision 6.

**When:** after 6c merges. M8 (stdio) follows.

**Prior art:** mocapi's `mocapi-spring-security-guards` and `mocapi-server/.../guards` may be read
as prior art, never copied. mocapi had its own `Guard` SPI, `@RequiresScope`/`@RequiresRole` and
`-32010 Forbidden`. clew drops the SPI and the annotations in favour of Spring's.

## Decisions (made 2026-12-19 for James's review)

1. **Spring evaluates, clew only asks.**
   - Each secured handler gets Spring's `PreAuthorizeAuthorizationManager` and/or
     `SecuredAuthorizationManager`, given a `SimpleMethodInvocation(bean, method, arguments)`.
   - Annotation lookup is Spring's own: method, class, interfaces and meta-annotations. The
     managers take the application's `MethodSecurityExpressionHandler`, `RoleHierarchy` and
     `AnnotationTemplateExpressionDefaults` beans when present, and the `ApplicationContext` for
     `@bean` references.
   - A handler with both annotations needs both to grant, as with `@EnableMethodSecurity`.
   - Why: the same expression means the same thing inside and outside MCP.
2. **Arguments at list time.**
   - At startup, the `@PreAuthorize` expression is parsed with `SpelExpressionParser` and its AST
     is walked. Any `VariableReference` other than `#this` or `#root` makes the handler
     *argument-dependent* (fail closed). So does an expression that will not parse alone, such as an
     unexpanded template.
   - An argument-dependent handler is listed. It is checked only at call time, with the bound
     arguments.
   - Every other handler is evaluated with null arguments, both for lists and at the start of a
     call.
   - Why: a list cannot know arguments. Hiding a tool the caller might be allowed to use is
     worse than showing one that a call then refuses.
3. **clew enforces every annotation itself; no proxy is required** (revised in Task 3 review; for
   James).
   - *Superseded 2026-12-20 by R1/R6–R8 of the proxy plan.*
   - clew enforces all of Spring's method-security annotations on a handler, whether or not a
     proxy wraps the bean. It uses Spring's own authorization managers and expression handler,
     built once per handler and only for the annotations present:
     - `PreAuthorizeAuthorizationManager`, `SecuredAuthorizationManager` and
       `Jsr250AuthorizationManager` (the last only when Jakarta Annotations is on the classpath);
     - `PostAuthorizeAuthorizationManager`;
     - the expression handler's `filter` for `@PreFilter` and `@PostFilter`, which is what Spring's
       filter interceptors call.
   - The argument-free check covers `@Secured`, JSR-250 and an argument-free `@PreAuthorize`. It
     runs when a call starts (before binding, schema checks or the replay round) and filters lists.
   - Around the bound invocation, the gate applies only what needs arguments or the result, in
     Spring's interceptor order: `@PreFilter`, an argument-dependent `@PreAuthorize`, then (after
     the body) `@PostFilter` and `@PostAuthorize`. It does not repeat the argument-free checks.
   - The call still goes through the bean reference, which is the proxy if there is one, so
     `@Transactional` and other advice keep working. If the app also proxies the handler with
     `@EnableMethodSecurity`, the checks run twice. The outcome is the same, but a `@bean` method
     with side effects in SpEL runs twice. This is documented.
   - There is no proxy detection and no startup failure for proxy-only annotations: every
     annotation is enforced.
   - On a `@ClewTask` tool, `@PostAuthorize` and `@PostFilter` fail startup, naming the handler.
     The result reaches the caller later, through the task, so clew cannot apply them.
   - `@HandleAuthorizationDenied` is not honoured: a denial always throws. This is stricter than
     Spring's proxy.
   - Why: correctness must not depend on `@EnableMethodSecurity`, or on which of its features are
     enabled. Detecting which proxy advisor covers which annotation proved unreliable, and the
     safe default is to enforce everything.
4. **Errors.**
   - A call refused by the argument-free check gets exactly the unknown-name error:
     - `tools/call`: -32602 `Unknown tool: <name>`;
     - `prompts/get`: -32602 `Unknown prompt: <name>`;
     - `resources/read`: -32602 `Resource not found` with `{"uri": ...}`;
     - `completion/complete`: its existing unknown-ref error.
     So a hidden handler's existence never leaks, the same rule as task ownership (§9.3).
   - An `AccessDeniedException` thrown during the call becomes -32001 `Forbidden` with no data.
     That covers the argument-dependent check, a proxy, and downstream secured beans. A
     `ClewExceptionTranslator<AccessDeniedException>` bean with `@Order(LOWEST_PRECEDENCE)` does
     the mapping, so an application translator for the type outranks it.
   - `ErrorCodes.FORBIDDEN = -32001` and `FORBIDDEN_MESSAGE = "Forbidden"`.
   - MCP 2026-07-28 defines no authorization code, so clew uses the server range next to its
     -32000.
   - There is no separate JSON-RPC "unauthenticated" error. Authentication belongs to the
     transport (M7's 401 and challenge). Inside the engine, an anonymous caller is an
     `AnonymousAuthenticationToken`, so it is only ever forbidden.
   - The exception's message never reaches the client.
5. **Which `Authentication`.**
   - *Amended 2026-12-20 by R6 and R5 of the proxy plan.*
   - A live request (a list, a plain call, or a task's acceptance) uses the `SecurityContextHolder`
     on the handler thread. `ClewHttpController` already propagates it through the context
     snapshot, by way of Spring Security's `SecurityContextHolderThreadLocalAccessor`.
   - When that holds no authentication (stdio, or an embedding test), clew rebuilds one from the
     `ClewIdentity`.
   - Every task run (the first run, a resume or a takeover) uses the rebuilt one. It goes into a
     fresh `SecurityContext` for the invocation, and the previous context is restored afterwards.
   - The gate installs the `Authentication` it decided with whenever the holder is empty or the
     invocation is a task run. So downstream `@PreAuthorize` beans and any proxy see the caller.
   - Why: a task behaves the same on every node.
6. **Rebuilding from `ClewIdentity`.** A public `IdentityAuthentications` interface (`Authentication
   rebuild(ClewIdentity)`) in `autoconfigure.security`, replaceable with `@ConditionalOnMissingBean`:
   - `ANONYMOUS` becomes an `AnonymousAuthenticationToken` (key `clew`, principal `anonymousUser`,
     `ROLE_ANONYMOUS`).
   - With `clew-oauth2` and an identity that has an issuer: `JwtIdentityAuthentications` (in
     `autoconfigure.oauth2`) builds a synthetic `Jwt` from `iss`, `sub` and the snapshot claims.
     The token value is `clew-rebuilt` and the header is `alg: none`. It converts the `Jwt` with
     the application's `JwtAuthenticationConverter` bean, or Spring's default. Authorities come
     only from claims listed in `clew.oauth2.identity-claims`, so `scope` must be listed there for
     `SCOPE_` authorities in tasks. This is documented.
   - Otherwise it builds an authenticated `UsernamePasswordAuthenticationToken` with the subject
     as principal and no authorities.
   - This is a conversion hook, not a guard SPI. Spec §9.3's "not a rebuilt Spring
     Authentication" is revised accordingly.
7. **Tasks.**
   - *Superseded 2026-12-20 by R1/R6–R8 of the proxy plan.*
   - Access is decided once, at acceptance, by the argument-free check at the start of
     `tools/call`.
   - The first run, `tasks/update` resumes and takeovers do not check again. Ownership still
     applies.
   - A role revoked after acceptance does not stop an accepted task. This is documented.
   - An argument-dependent expression on a `@ClewTask` tool fails startup: a task tool that
     cannot step hands off before its arguments are bound.
8. **Spring Security absent.**
   - *Amended 2026-12-20 by R6 and R5 of the proxy plan.*
   - `ClewMethodSecurityAutoConfiguration` is `@ConditionalOnClass(PreAuthorizeAuthorizationManager)`
     and runs after `ClewOAuth2AutoConfiguration`, whose `IdentityAuthentications` it must see
     first. The scanner reads the access through an `ObjectProvider`, so its order against
     `ClewEngineAutoConfiguration` does not matter (revised in Task 4; for James).
   - Without it, the scanner uses `HandlerAccess.OPEN`. Open gates add no interceptor, and the
     lists return their prebuilt node exactly as today.
   - With it, a handler with no annotation gets a gate that is visible to all (`visibleToAll()`, a
     new default method on `HandlerGate`), so its lists stay the prebuilt node, but that is not
     open, so each call still installs its caller (Decision 5). Call starts ask `admits()`, lists
     ask `permits()`, so only a refused call is published to an `AuthorizationEventPublisher`
     (added in Task 4; for James).
   - Spring Security stays an optional dependency of autoconfigure.
   - The seam is internal engine API, not documented for users: users only write Spring's
     annotations.
9. **Lists and the 6b encode cache.**
   - Descriptor nodes are still built once. When every gate is open, a list returns its one
     prebuilt node.
   - Otherwise it assembles an `ArrayNode` of the shared descriptor nodes the caller may see. The
     nodes are not copied, and nothing is cached per caller (the statelessness rule).
   - The encoded-bytes cache is **deferred** to M9 as a carry-over:
     - Jackson `RawValue` nodes would break every consumer that inspects the tree;
     - a byte cache keyed by the visibility mask needs a transport seam for pre-encoded results.
   - The benchmark gains `tools_list_fifty_guarded_tools` to measure the cost.
   - `CacheScope.PRIVATE` stays and its comment now says why.
   - `server/discover` capabilities stay static.
10. **Edges.**
    - `completion/complete` needs the referenced prompt or template to be visible and the
      completer's own annotations to grant. A hidden prompt or template gives the unknown-ref error.
      A visible one whose completer refuses the caller gives the same empty result as an argument
      with no completer, logged at DEBUG (amended in Task 2 review; for James).
    - A hidden static resource counts as absent, so `resources/read` goes on to match templates.
    - Over stdio (M8) every request is anonymous: only handlers anonymous callers may use are
      listed. This becomes an M8 note.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- Lean, fast, stable: no reflection per call.
  - Annotations and the argument-dependence are computed once per handler at startup (proxy
    detection was dropped in Task 3: clew enforces every annotation itself).
  - An open gate allocates nothing extra; a gated call allocates a `SimpleMethodInvocation`, a
    `GatedCall` and a method reference.
  - Spring's expression cache is keyed per method.
- No warning suppression, no star imports, no FQNs.
- Tests use snake_case names with `@Nested` and no mocks. Use fakes and real Spring contexts.
- Each module covers itself at ≥95% of lines. No coverage aggregation.
- `clew-api` changes are additive. This plan needs none.
- Sonar: zero issues. Watch S6213, S7467, S5778, S1192, S1181, S3077, S1141, at most 7
  parameters, and S5853.
- Every client-supplied string in logs or messages goes through `LogSafe`. Denials log at DEBUG
  with the handler name and the exception class, never authorities or claims.
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi is prior art only; never open ripcurl.
- Native concerns are logged as M9 carry-overs: SpEL and the managers under AOT, and the
  synthetic `Jwt`.
- The conformance suite still passes. It has no Spring Security, so it exercises the open path.

## Review Focus

1. **`@PreAuthorize("#owner == authentication.name")` on a tool.** It is listed for everyone.
   A call with another owner gets -32001 and the body never runs. Task 3 has
   `argument_dependent_handler_is_listed_and_checked_with_arguments`.
2. **A handler bean also proxied by `@EnableMethodSecurity`** (revised in Task 3 review; for
   James). Every annotation is enforced by clew whatever the proxy enables. Under a secured-only
   proxy, an owner `@PreAuthorize` is still checked. The proxy's own checks run as well, to the
   same outcome. Task 3 has `an_owner_check_is_enforced_under_a_secured_only_proxy`.
3. **A task taken over by another node, with a stale `SecurityContext` from an unrelated request
   on the runner thread.** The handler sees the rebuilt owner, not the stale one. Task 4 has
   `task_run_replaces_any_inherited_context`.
4. **A hidden tool called by name.** The caller gets the byte-identical error of a name that
   never existed. Task 2 has `denied_call_is_indistinguishable_from_unknown`.
5. **`@PostAuthorize`, `@PostFilter`, `@PreFilter` and JSR-250 with no proxy** (revised in Task 3
   review; for James). They are enforced: a refused result throws after the body ran, and the
   filters change the argument or the result. On a `@ClewTask` tool, `@PostAuthorize` and
   `@PostFilter` fail startup. Task 3 has `post_authorize_refuses_on_the_returned_value_after_the_body_ran`
   and `jsr_250_annotations_are_enforced_with_or_without_a_proxy`.

---

### Task 1: The engine's access seam

**Files:**
- Create `clew-engine/.../engine/access/HandlerAccess.java`, `HandlerGate.java`, `GatedCall.java`
  and `package-info.java`.
- Modify `handler/HandlerInvoker.java`, `handler/internal/HandlerContext.java` (a `taskRun` flag),
  `task/TaskRunner.java` (builds its contexts with `taskRun = true`) and `jsonrpc/ErrorCodes.java`.
- Add `withGate(HandlerGate)` to `RegisteredTool`, `RegisteredPrompt`, `RegisteredResource`,
  `RegisteredResourceTemplate` and `RegisteredCompletion`.
- Test: `clew-engine/src/test/.../access/HandlerGateTest.java`, plus `HandlerInvokerTest` additions.

**Interfaces:**
- Produces:
  - `interface HandlerAccess { HandlerAccess OPEN; HandlerGate gate(HandlerMethod handler, Object bean); }`.
    Called once per handler at startup. It may throw `IllegalStateException` to fail startup.
  - `interface HandlerGate`:
    - `HandlerGate OPEN`;
    - `boolean isOpen()`;
    - `boolean argumentDependent()`;
    - `boolean permits(ClewIdentity caller)`, the argument-free check for a live request;
    - `Object invoke(GatedCall call, Supplier<Object> proceed)`.
  - `record GatedCall(Method method, Object bean, Object[] arguments, ClewIdentity caller, boolean taskRun)`.
  - `HandlerInvoker`: `withGate(HandlerGate)`, `permits(ClewIdentity)` and `gate()`. An open gate
    adds no interceptor. A closed one adds one methodical `MethodInterceptor` that builds a
    `GatedCall` from `MethodInvocation.resolvedParameters()` and the `Invocation`'s
    `HandlerContext`.
  - `ErrorCodes.FORBIDDEN = -32001` and `FORBIDDEN_MESSAGE = "Forbidden"`.

- [ ] **Step 1: Write the failing tests.** Use a hand-written `RecordingGate` fake.
  - `open_gate_adds_no_interceptor`: invoking with `HandlerGate.OPEN` never touches the fake.
  - `closed_gate_sees_bound_arguments`: the `GatedCall` has the converted argument values, the
    method and the bean.
  - `gate_can_refuse_before_the_body_runs`: the fake throws, and the handler's counter stays 0.
  - `task_runner_contexts_are_task_runs`: `GatedCall.taskRun()` is true under `TaskRunner` and
    false for a plain call.
  - `with_gate_keeps_everything_else`: each `Registered*` keeps its signature, schemas and task
    options.
- [ ] **Step 2:** Run `./mvnw -pl clew-engine test -Dtest='HandlerGateTest,HandlerInvokerTest'`
  and see the tests fail to compile.
- [ ] **Step 3: Implement.** Keep the methodical builder call in the one private constructor.
  `withGate` rebuilds the invoker from the stored handler, bean and resolver.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and see it pass.
- [ ] **Step 5:** Commit as `feat(engine): handler access seam`.

### Task 2: The engine enforces gates

**Files:** `tool/ToolHandlers.java`, `prompt/PromptHandlers.java`,
`resource/ResourceHandlers.java` and `completion/CompletionHandlers.java`, plus their tests.

**Interfaces:**
- Consumes `HandlerInvoker.permits` and `isOpen` from Task 1.
- Produces nothing new. The behaviour follows Decisions 4, 7, 9 and 10.

- [ ] **Step 1: Write the failing tests**, using a fake gate that permits by subject.
  - `list_hides_what_the_caller_may_not_use`, for tools, prompts, resources and templates.
  - `all_open_list_is_the_prebuilt_node`: `assertSame` across two calls.
  - `denied_call_is_indistinguishable_from_unknown`: the serialized error of a hidden tool, prompt
    or resource equals that of an absent one, byte for byte.
  - `entry_check_precedes_header_and_schema_checks`: a hidden tool with a bad `Mcp-Param-*` still
    gets "Unknown tool".
  - `hidden_static_resource_falls_through_to_template`.
  - `completion_needs_a_visible_ref_and_its_own_grant`.
  - `task_tool_is_checked_at_acceptance_only`: the gate's `permits` is called once on
    `tools/call`, and never on the run or a resume.
  - `argument_dependent_task_tool_fails_startup`: `registerWith` throws, naming the tool and
    Decision 7's fix.
- [ ] **Step 2:** Run them and quote the failing output.
- [ ] **Step 3: Implement.**
  - Each list keeps its descriptor nodes in registry order and filters by `permits`.
  - Each entry method treats a refused handler as not found, through the existing not-found
    branch, so the message cannot drift.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and the conformance suite.
- [ ] **Step 5:** Commit as `feat(engine): lists and calls honour handler gates`.

### Task 3: Spring Security gates

**Files:**
- Create in `clew-spring-boot-autoconfigure/.../autoconfigure/security/`:
  - `MethodSecurityHandlerAccess.java`;
  - `MethodSecurityGate.java`;
  - `ArgumentReferences.java`;
  - `package-info.java`.
- Test: `MethodSecurityHandlerAccessTest.java`, `ArgumentReferencesTest.java`.

**Interfaces:**
- Consumes `HandlerAccess`, `HandlerGate` and `GatedCall` from Task 1, and `IdentityAuthentications`
  from Task 4. Build Task 4's interface first if the implementer prefers; the tests here use the
  plain implementation.
- Produces:
  - `MethodSecurityHandlerAccess(ApplicationContext context, IdentityAuthentications identities)`.
    It reads `MethodSecurityExpressionHandler`, `RoleHierarchy` and
    `AnnotationTemplateExpressionDefaults` through `context.getBeanProvider(...)`.
  - `static boolean ArgumentReferences.references(String expression, List<String> parameterNames)`.

- [ ] **Step 1: Write the failing tests** in a real `AnnotationConfigApplicationContext`.
  - `unannotated_handler_gets_the_open_gate`.
  - `pre_authorize_and_secured_are_evaluated_by_spring`: `hasRole`, `hasAuthority`, `@bean`
    references, and a `RoleHierarchy` bean honoured.
  - `both_annotations_must_grant`.
  - `class_level_and_meta_annotations_count`.
  - `argument_dependent_handler_is_listed_and_checked_with_arguments`: `permits` is true, and
    `invoke` with a wrong `#owner` throws `AuthorizationDeniedException` before `proceed`.
  - `argument_references`: `#owner`, `#p0`, `#a1`, `@svc.can(#id)` are true; `hasRole('X')`,
    `#root` and `authentication.name` are false; an unparseable expression is true.
  - `proxied_handler_is_checked_once`: an `@EnableMethodSecurity` context; a `@bean` check method
    counts 1 evaluation per call.
  - `unsupported_annotation_without_proxy_fails_startup`.
  - `unsupported_annotation_with_proxy_is_allowed`.
- [ ] **Step 2:** Run them and quote the failing output.
- [ ] **Step 3: Implement.**
  - `gate(...)` finds the annotations with `MergedAnnotations` (`TYPE_HIERARCHY`) on the method
    and the user class.
  - It precomputes the managers, the argument-dependence and the proxy flag.
  - `permits` builds a `SimpleMethodInvocation` with an all-null argument array. It is true for
    an argument-dependent gate.
  - `invoke` checks (unless proxied or argument-free) with `AuthorizationManager.verify`, which
    throws `AuthorizationDeniedException`.
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure verify`.
- [ ] **Step 5:** Commit as `feat(security): evaluate @PreAuthorize and @Secured on handlers`.

### Task 4: Authentication, error mapping and wiring

**Files:**
- Create `autoconfigure/security/IdentityAuthentications.java`,
  `PlainIdentityAuthentications.java` and `ClewMethodSecurityAutoConfiguration.java`.
- Create `autoconfigure/oauth2/JwtIdentityAuthentications.java`, registered in
  `ClewOAuth2AutoConfiguration`.
- Modify `ClewHandlerScanner` (`HandlerServices` gains a `HandlerAccess`; every registration calls
  `withGate(access.gate(signature.handler(), bean))`) and `ClewEngineAutoConfiguration`
  (`ObjectProvider<HandlerAccess>`, default `OPEN`).
- Add the new auto-configuration to the `AutoConfiguration.imports` file.
- Tests: `ClewMethodSecurityAutoConfigurationTest`, `JwtIdentityAuthenticationsTest`, and
  `MethodSecurityIT` (Boot app over HTTP).

**Interfaces:**
- Consumes everything from Tasks 1–3.
- Produces:
  - `interface IdentityAuthentications { Authentication rebuild(ClewIdentity identity); }`;
  - the beans `clewHandlerAccess`, `clewIdentityAuthentications` and
    `clewAccessDeniedTranslator`.

- [ ] **Step 1: Write the failing tests.**
  - `anonymous_rebuilds_to_anonymous_token`.
  - `issuer_identity_rebuilds_through_the_apps_jwt_converter`: a custom converter's authorities
    appear, and `name` is `sub`.
  - `issuer_less_identity_rebuilds_without_authorities`.
  - `live_context_is_used_for_plain_calls`.
  - `empty_holder_gets_the_rebuilt_authentication_during_the_call_only`.
  - `task_run_replaces_any_inherited_context`.
  - `access_denied_maps_to_forbidden`: -32001 `Forbidden`, no data, and the exception message
    absent.
  - `application_translator_outranks_clews`.
  - `backs_off_without_spring_security`: `FilteredClassLoader(PreAuthorizeAuthorizationManager.class)`
    leaves the scanner `OPEN`.
  - `MethodSecurityIT`, a Boot app with a JWT chain and a `scope`-based `@PreAuthorize`:
    - a `SCOPE_admin` token lists and calls the admin tool;
    - a plain token sees no admin tool and gets "Unknown tool" when calling it;
    - a task tool accepted for an admin completes. Its run sees a rebuilt `JwtAuthenticationToken`
      with `SCOPE_admin`, since `identity-claims` lists `scope`.
- [ ] **Step 2:** Run them and quote the failing output.
- [ ] **Step 3: Implement.** Swap and restore the context with
  `SecurityContextHolder.getContextHolderStrategy()` in `try`/`finally`. Do not catch `Throwable`
  (S1181).
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify` and the conformance
  suite.
- [ ] **Step 5:** Commit as `feat(security): authentication for handler calls and tasks; Forbidden mapping`.

### Task 5: Benchmark and multi-node proof

**Files:**
- `clew-benchmarks/.../ToolListBenchmark.java`: a `toolsListFiftyGuardedTools` method with fifty
  `@PreAuthorize("hasAuthority('SCOPE_read')")` fixture tools, half of them granted.
- `clew-benchmarks/pom.xml`: `spring-security-core` at compile scope.
- `clew-task-multinode/.../MultiNodeIT.java`: one secured task tool.

- [ ] Add `takeover_runs_with_the_rebuilt_owner`. Node A accepts and dies; node B's run sees the
  owner's subject in `SecurityContextHolder`, and B's own request context plays no part.
- [ ] Run the benchmarks locally (`-f 1 -wi 1 -i 2`) and record the open and guarded numbers in
  the task report and in the M9 carry-over (Decision 9).
- [ ] Run `./mvnw -Pci verify`; it stays green.
- [ ] Commit as `test: guarded tools/list benchmark; takeover with rebuilt authentication`.

### Task 6: Docs and gate

- [ ] Update the docs:
  - README: a "Method security" section with an example, Decisions 2, 4, 5 and 7 in user terms,
    and `scope` in `identity-claims`.
  - llms.txt.
  - CHANGELOG (Added only).
  - Design §9.3: replace "not a rebuilt Spring Authentication".
  - Design §11: a 7a subsection with Decisions 1–10.
  - Roadmap: mark 7a done.
  - `docs/superpowers/plans/2026-12-19-clew-method-security-carryovers.md`:
    - to M9: the SpEL/manager/synthetic-`Jwt` hints, and the encode cache with the benchmark
      numbers;
    - to M8: the stdio anonymous note.

  Commit as `docs: Spring method security`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree;
  - javadoc with 0 warnings;
  - conformance on port 8091;
  - coverage ≥95% per module;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - Sonar showing 0 issues on a draft PR;
  - then merge and push.
