# Method Security Through Spring's Proxy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Spring's `@EnableMethodSecurity` proxy enforces every method-security annotation on a
handler. clew stops evaluating annotations around the invocation, fails startup when no proxy
would apply an annotation, and keeps only the MCP glue: list visibility, error mapping and the
caller's `Authentication` on task threads.

**Architecture:**
- Today clew enforces every annotation itself (7a Decision 3), and an app that also has
  `@EnableMethodSecurity` gets every check twice. James, 2026-12-20: "I don't like that we enforce
  every method security annotation ourselves twice." This plan reverses Decision 3.
- The proxy does every check around the call. clew still asks Spring's authorization managers the
  argument-free question "may this caller see this handler?" for lists and at the start of a
  call, so a hidden handler still looks unknown.
- A new startup check, `AdvisorCoverage`, asks each Spring Security advisor on the handler's
  bean which annotation its pointcut matches, and refuses an annotation that none applies.
- The engine seam narrows: `GatedCall` goes, and a gate's `invoke` only installs the caller.

**Is the startup check reliable? Yes, with the per-annotation probe below. The evidence:**
- **The advisors.** `@EnableMethodSecurity` registers one advisor bean per annotation family:
  `preFilter`, `preAuthorize`, `postFilter`, `postAuthorize`, `secured`, `jsr250` and
  `authorizeReturnObject`. Its flags decide which exist (`MethodSecuritySelector`,
  `MethodSecurityAdvisorRegistrar`, Spring Security 7.2.1).
- **Their pointcuts.** Each is fixed and known before the interceptor is built
  (`DeferringMethodInterceptor.getPointcut()`). It is
  `AuthorizationMethodPointcuts.forAnnotations(...)`: a union of `AnnotationMatchingPointcut`s on
  the method and on the class, with `checkInherited = true`. That is merged lookup through
  interfaces, superclasses and meta-annotations.
- **The proxy.** `Advised.getAdvisors()` on the handler's bean lists exactly the advisors the
  auto-proxy creator applied to it.
- **Why 7a's detection failed.** 7a's `proxied(...)` (removed in `e3b82c4`) asked whether *any*
  `AuthorizationAdvisor` matched the method. A secured-only proxy matched a method carrying
  `@Secured` and `@PreAuthorize("#owner ...")`, so clew skipped an owner check that nothing then
  enforced. 7a's test `an_owner_check_is_enforced_under_a_secured_only_proxy` pinned the fix. The
  flaw was asking per method rather than per annotation.
- **The fix.** The probe below asks per annotation, using Spring's own pointcuts against a probe
  method that carries only that annotation. It also excludes any advisor whose pointcut also
  matches an unannotated probe, since such an advisor does not look at annotations.
- **What fails loudly** (safe, documented):
  - `mode = AdviceMode.ASPECTJ`, where nothing is proxied;
  - opaque proxies;
  - beans created before the auto-proxy creator;
  - a security advisor that is not Spring Security's `AuthorizationAdvisor` type.
- **What could pass falsely.** Spring's pointcut could match while its own manager's lookup
  abstains. Task 1 proves every placement clew supports by calling through the proxy with a
  refused caller. A gap found there is a Spring bug: report it upstream and document it, with no
  workaround (error-handling rule 5).

**How much goes:**
- About 270 lines of main gate code go:
  - `GatedCall` (77);
  - `CallChecks` (38);
  - `MethodSecurityGate`'s in-call checks (about 60);
  - `MethodSecurityHandlerAccess`'s post-authorize manager, filter scanners, filter refusal and
    task-tool refusal (about 80);
  - `clewPrePostAuthorizeHints` (about 15).
- About 150 lines come back: `AdvisorCoverage`, `MethodSecurityProbes`, and the
  `@HandleAuthorizationDenied` rule.
- In tests, about 600 lines go and about 350 come back.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Security 7.2.1 (`authorization.method`,
`config.annotation.method.configuration`), Spring AOP (`Advised`, `PointcutAdvisor`), methodical,
GraalVM Liberica NIK 25.

**Spec:**
- This plan's Decisions. They supersede 7a Decisions 3 and 7, and amend 7a Decisions 5 and 8.
- `docs/superpowers/plans/2026-12-19-clew-method-security.md`: Decisions 1, 2, 4, 6 and 9 stand.
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §9.3 (identity, takeover) and §11
  "Method security (M7a)".
- `docs/notes/error-handling.md`.

## Decisions (2026-12-20, for James's review)

**Look at these first: R3, R6, R9 and R14.**

1. **R1. Spring enforces at call time** (reverses 7a Decision 3).
   - The app declares `@EnableMethodSecurity`. Its proxy applies these around the handler:
     - `@PreAuthorize`, `@PostAuthorize`, `@PreFilter` and `@PostFilter`;
     - `@Secured` and JSR-250;
     - `@HandleAuthorizationDenied`.
   - clew calls the bean reference, which is the proxy. The scanner already requires a CGLIB
     proxy with no `final` handler method.
   - clew deletes its in-call checks: the argument-dependent `@PreAuthorize`, `@PostAuthorize`,
     and `CallChecks`.
2. **R2. Fail fast when no proxy applies an annotation** (`AdvisorCoverage`).
   - **When.** `MethodSecurityHandlerAccess.gate` runs it once per handler, at startup, for each
     annotation clew finds. Lookup is Spring's: `SecurityAnnotationScanners` for Spring's
     annotations, and `MergedAnnotations` with `TYPE_HIERARCHY` for JSR-250.
   - **The rule.** Annotation `T` is covered when all of these hold:
     - the bean is `Advised`;
     - one of its advisors is a `PointcutAdvisor` that is, or whose `getAdvice()` is, an
       `AuthorizationAdvisor`. The second form is the `AdvisorWrapper` that `@EnableMethodSecurity`
       registers;
     - that advisor's pointcut matches the probe method for `T`;
     - it does not match the unannotated probe method;
     - it matches the handler's method on its user class.
   - **The message.** One `IllegalStateException` names the handler, every uncovered annotation,
     and one combined fix (copy in Task 1).
   - **Proven by spike (2026-12-20).** A throwaway test ran this rule over six annotations, five
     `@EnableMethodSecurity` setups, four placements (method, class, interface method, interface
     type) and both proxy kinds: 216 cases, every "covered" enforced and every "not covered"
     not enforced, including 7a's secured-only false pass. What it taught:
     - The usual failing case is **no proxy at all**: the auto-proxy creator applies only
       advisors whose pointcut can match the class, so a bean whose only annotation is uncovered
       is not `Advised`. "Proxied but this annotation uncovered" arises only with mixed
       annotations. The message must read right for both; it does not say "proxy" as if one
       exists.
     - `getAdvisors()` lists only the advisors that apply to the class. With secured only, it is
       one `AdvisorWrapper` whose `getAdvice()` is a `DeferringMethodInterceptor`, itself the
       `AuthorizationAdvisor`; the unwrap above is exactly that.
     - Under Boot's `AopAutoConfiguration` without aspectjweaver, the creator is
       `InfrastructureAdvisorAutoProxyCreator` and the proxy is CGLIB; the rule holds there too.
     - Native was reasoned, not built: `getAdvisors()` and the annotation pointcuts need no
       reflection beyond method introspection, plus a hint for the probe class (R11).
   - **Without Spring Security.** The check does not exist. Without annotations, it is a no-op.
   - **The attacker** is a misconfiguration that would leave a declared check unenforced, which is
     the worst outcome.
3. **R3. clew still asks, before the call, whether the caller may see the handler** (keeps 7a
   Decisions 2 and 4). **Decided by James, 2026-12-20:** keep it. A hidden tool stays
   indistinguishable from a missing one; the extra evaluation is the accepted price.
   - `permits` filters lists and `admits` runs when a call starts. Both work as they do today:
     Spring's `PreAuthorizeAuthorizationManager`, `SecuredAuthorizationManager` and
     `Jsr250AuthorizationManager`, with null arguments, for argument-free annotations only.
   - **Consequence.** An argument-free expression is evaluated twice per allowed tool or prompt
     call: once by clew (`admits`), once by the proxy. A `resources/read` evaluates it three
     times: `permits` while resolving the URI, `admits` on the match, then the proxy. A `@bean`
     method with side effects in such an expression runs that often. An argument-dependent
     expression, `@PostAuthorize` and the filters now run once.
   - Why: the alternative is to let the proxy decide alone and map its denial. That gives a hidden
     tool -32001 instead of the unknown-name error. Argument binding and schema errors would also
     reach the caller before the denial, and both reveal that the tool exists.
4. **R4. A hidden handler called by name** (old Review Focus 4).
   - The call-start `admits` check still runs before binding, header and schema checks. The caller
     gets the unknown-name error, byte for byte.
   - The proxy never runs for that caller, so it publishes nothing.
5. **R5. Errors and events.**
   - The proxy's `AccessDeniedException` and `AuthorizationDeniedException` map to -32001
     `Forbidden`, with no data, through the existing `AccessDeniedTranslator`. Nothing changes.
   - Refusals at call start are published by clew through `Callers.refused`, as today. Refusals
     inside the call are published by Spring's interceptors, through the app's
     `AuthorizationEventPublisher`.
   - One call is never published twice.
6. **R6. Task threads** (amends 7a Decisions 5 and 7).
   - Every task run installs the rebuilt `Authentication` (7a Decision 6, unchanged) in a fresh
     `SecurityContext` around the invocation. This covers the first run, a resume and a takeover.
   - The proxy therefore checks every run with the rebuilt caller. 7a's "access is decided once,
     at acceptance" no longer holds.
   - A run the proxy refuses fails the task with -32001 `Forbidden` as its error, through the
     translator and `TaskRunner.outcome`.
   - **What users must know:**
     - authorities a task's check needs must come from claims in `clew.oauth2.identity-claims`
       (`scope` for `SCOPE_`);
     - revocation is still not seen, because the claims are a snapshot.
   - Why: clew cannot skip the proxy without also skipping `@Transactional`. The rebuilt caller
     is the same on every node.
7. **R7. `@PreFilter` and `@PostFilter` are allowed.**
   - 9b's startup refusal is lifted: the proxy applies both filters.
   - A handler that carries only filters, `@PostAuthorize` or an argument-dependent
     `@PreAuthorize` stays visible to all.
8. **R8. Task tools.**
   - These startup failures on a `@ClewTask` tool are lifted:
     - `@PostAuthorize`;
     - `@PostFilter`;
     - an argument-dependent `@PreAuthorize`.
   - The proxy applies them on each run.
   - `@PostAuthorize` refusing the final return fails the task with -32001.
   - A tool that hands off before it runs (no `ClewContext`) is first checked on the task thread.
     So a refused caller gets `CreateTaskResult`, then a failed task. Such a tool is listed to
     everyone anyway (7a Decision 2), so nothing leaks.
9. **R9. `@HandleAuthorizationDenied`** (amends 7a Decision 3's "ignored").
   - The proxy honours it, but only for pre/post-authorize: in Spring Security 7.2.1 only
     `PreAuthorizeAuthorizationManager` and `PostAuthorizeAuthorizationManager` implement
     `MethodAuthorizationDeniedHandler`, so a `@Secured` or JSR-250 refusal still throws.
   - For a handler that carries it, on the method or its class, clew skips **only its argument-free
     `@PreAuthorize` check** when it lists the handler and when a call starts. The proxy decides
     that check, and the handler's substitute value reaches the caller. `@Secured` and JSR-250
     still hide the handler, so a handler that also carries one of them stays hidden from a caller
     that check refuses.
   - **Completions never skip.** A completion of a prompt's or template's arguments never calls
     the target, so no proxy runs and nothing substitutes. The target's visibility there
     (`HandlerGate.permitsWithoutCalling`) asks every argument-free check, as before.
   - **Resource matching.** A `@PreAuthorize` + `@HandleAuthorizationDenied` static resource or
     template now matches for every caller, and the proxy substitutes on read. So for a refused
     caller it shadows a lower-precedence template that would once have answered. This is
     accepted, because the developer asked for the substitute.
   - Why: the developer asked for a graceful denial. Hiding the tool would silently override that.
10. **R10. The other refusals.**
    - **`MODE_GLOBAL` stays.** clew still installs a rebuilt `Authentication` on task threads and
      on transports with no principal. A global holder would hand one caller's identity to a
      concurrent request; the attacker is that other caller.
    - **`@AuthorizeReturnObject` stays refused.** The proxy would wrap the result, which clew
      serializes after the call with Jackson. A denied getter would then fail serialization as an
      internal error, not -32001, and records cannot be proxied. After 1.0, as in the 7a
      carry-overs.
    - **Two `JwtAuthenticationConverter` beans** still fail startup.
    - **A manager with no decision** still counts as a refusal in the list check (`UNDECIDED`).
11. **R11. Native.**
    - Spring AOT generates the CGLIB proxy classes at build time, and `Advised` and the pointcuts
      work at run time.
    - `MethodSecurityProbes` joins `ClewRuntimeHints` by name, with its declared methods
      introspected.
    - `clewPrePostAuthorizeHints` is deleted. Spring's `PrePostMethodSecurityConfiguration`
      declares the same `PrePostAuthorizeHintsRegistrar` whenever `prePostEnabled` is on, and R2
      requires that for any pre/post annotation.
    - The hints for supertypes that declare a handler method stay, because clew's own scanners
      read them.
    - Proof: the native smoke app now starts only if every probe works, and its owner,
      `@PostAuthorize` and task scenarios are enforced only by the proxy.
12. **R12. The engine seam narrows.**
    - `GatedCall` is deleted. `HandlerGate.invoke(ClewIdentity caller, boolean taskRun,
      Supplier<Object> proceed)` replaces `invoke(GatedCall, Supplier<Object>)`, because a gate
      no longer sees arguments.
    - `HandlerAccess`, `permits`, `admits` and `visibleToAll` stay.
    - The package stays internal.
13. **R13. In-repo apps declare `@EnableMethodSecurity`,** each with the flags its annotations
    need:
    - `examples/secured`: `securedEnabled = true`;
    - `clew-native-smoke`: `securedEnabled = true, jsr250Enabled = true`;
    - `clew-task-multinode`: the default;
    - `clew-benchmarks`' fixture context: `jsr250Enabled = true` (its fixtures carry no `@Secured`);
    - the autoconfigure test contexts that carry annotations.
14. **R14. Docs and the migration note.**
    - The CHANGELOG `[Unreleased]` entries are edited in place, Added-only, with no Changed entry
      (pre-release rule).
    - The migration note for snapshot users is one admonition at the top of the security guide's
      "Method security" section. It says to add `@EnableMethodSecurity` with the flags startup
      names, that filters and task-tool post-checks now apply, and that task runs are checked
      again with the rebuilt caller.
15. **R15. AspectJ mode is unsupported.**
    - With `@EnableMethodSecurity(mode = AdviceMode.ASPECTJ)` nothing is proxied, so R2 fails
      startup.
    - The message names proxy mode, and the guide says so.
    - There is no escape hatch: one would be a property that switches off a security check.

## Global Constraints

- **Every build passes `./mvnw -Pci verify`.** Never use the install phase. In-reactor dependents
  use `-pl … -am`.
- **Commands:**
  - Iterate: `./mvnw -pl <module> -Dtest=<Class> test`.
  - Module gate: `./mvnw -pl <modules> -am -Pci verify`.
  - Dependents compile: `./mvnw -q -pl <module> -amd -DskipTests test-compile`, whenever a
    signature changes.
  - Examples, from the root (never `-f examples/pom.xml`: that resolves clew from `~/.m2`, which
    holds main): `./mvnw -B -Pci verify -Dexamples.skipITs=false`.
  - JVM smoke: `./mvnw -pl clew-native-smoke -am verify -Dit.test=JvmSmokeIT -Dtest=none
    -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`.
  - Multinode: `./mvnw -pl clew-task-multinode -am verify` (needs Docker).
  - Conformance in a task: `CLEW_CONFORMANCE_PORT=8093 clew-conformance/run-conformance.sh`.
    Port 8091 is used only by the controller's gate (Task 5), never by an agent.
  - Native, locally: `CLEW_CONFORMANCE_PORT=8093 CLEW_SMOKE_PORT=8094 ./native-acceptance.sh`;
    and on hodor: `./native-acceptance.sh --host hodor`, all legs.
  - Agents bind only ports 8093–8095.
- **Code rules:**
  - Spring-native first: clew adds only MCP glue. Every defence names its attacker.
  - Never catch `Error` or `Throwable`. `catch (RuntimeException)` appears only at an edge listed
    in `docs/notes/error-handling.md`.
  - No warning suppression, no star imports, no fully qualified names.
  - Tests use snake_case names, `@Nested` classes, `@DisplayNameGeneration(ReplaceUnderscores)`,
    and no mocks: real Spring contexts and hand-written fakes. One throwing call per
    `assertThatThrownBy` lambda (S5778).
  - Each module covers itself at ≥95% of lines; no aggregation. Sonar shows zero issues.
- **Docs:**
  - CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters,
    edited in place.
  - The docs site is the manual (`docs/guides/security.md`); llms.txt follows it.

## Review Focus

1. **`@Secured` and `@PreAuthorize("#owner == authentication.name")` on one handler, under
   `@EnableMethodSecurity(prePostEnabled = false, securedEnabled = true)`.** This is the case that
   broke 7a's detection. Startup must fail, naming `@PreAuthorize`. Task 1 has
   `an_owner_pre_authorize_beside_secured_fails_naming_pre_authorize`.
2. **A hidden tool called by name.** The caller gets the unknown-name error byte for byte. clew
   publishes its one call-start refusal; the proxy publishes nothing. The engine's
   `denied_call_is_indistinguishable_from_unknown_for_a_tool`, `_for_a_prompt` and
   `_for_a_resource` (`HandlerGatesTest`, fake gate) stay; Task 2 adds
   `a_hidden_tool_called_by_name_never_reaches_the_proxy`.
3. **A takeover whose runner thread holds a stale `SecurityContext`.** The proxy must judge the
   rebuilt owner. Task 1 makes the multinode `secured` tool's expression owner-specific, so a
   proxy that saw the stale `bob` would refuse; Task 4 runs `takeover_runs_with_the_rebuilt_owner`.
4. **A handler bean created before the auto-proxy creator** (injected into a `BeanPostProcessor`).
   It is not proxied, so startup must fail rather than run unenforced. Task 1 has
   `a_handler_bean_created_before_the_proxy_creator_fails_startup`.
5. **An annotation on an interface method, a super-interface, an overridden superclass method, a
   superclass's class level, or a meta-annotation or template.** The proxy must refuse a caller
   for each. Task 1's `every_declared_placement_is_covered_and_enforced_by_the_proxy` runs all
   eight placements.

---

### Task 1: Require a proxy for every annotation

**Files:**
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/security/`:
  - `AdvisorCoverage.java`;
  - `MethodSecurityProbes.java`.
- Modify:
  - `MethodSecurityHandlerAccess.java` (call the check in `gate`);
  - `clew-spring-boot-autoconfigure/pom.xml` (`jakarta.annotation-api` moves from test scope to
    optional compile scope, for the probe's JSR-250 annotations);
  - the poms of `clew-benchmarks`, `clew-task-multinode` and `clew-native-smoke`: add
    `spring-security-config` (compile), which holds `@EnableMethodSecurity`. Today the first two
    lack it and the smoke app has it only at runtime, through `clew-oauth2`.
  - `ClewMethodSecurityAutoConfiguration.java`: delete `clewPrePostAuthorizeHints` and the class
    comment's bullet for it (R11). Once `PolicyConfig`'s context declares `@EnableMethodSecurity`,
    Spring's registrar and clew's both exist, and `pre_post_authorize_hints_are_contributed`'s
    `getBean` fails.
  - the class comments that say no `@EnableMethodSecurity` is needed: `SmokeGuardedTools.java`
    and `examples/secured/.../RangerTools.java`.
- Add `@EnableMethodSecurity` (R13) to:
  - `examples/secured/.../TrailheadSecuredApp.java`;
  - `clew-native-smoke/.../SmokeApp.java`;
  - `clew-task-multinode/.../MultiNodeApp.java`. The `secured` tool's expression becomes
    `@PreAuthorize("authentication.name == 'alice'")`, so a proxy that judged the stale `bob`
    would refuse (Review Focus 3);
  - `clew-benchmarks/.../SpringSecurityFixtures.java`, which now registers `FixtureTools` as a
    bean of its context. `Fixtures.java` builds each guarded tool from that proxied bean, for
    both the invoker and the gate; today `registered` and `gated` use the unproxied static `BEAN`,
    so the benchmarks would measure no enforcement;
  - the contexts in `MethodSecurityHandlerAccessTest`, `ClewMethodSecurityAutoConfigurationTest`
    (`PolicyConfig` included), `MethodSecurityGateTest`, `MethodSecurityIT` and
    `actuate/AuditingObservationHandlerTest` whose handlers carry annotations.
- Delete `MethodSecurityHandlerAccessTest`'s `Every_annotation_is_enforced`. The coverage check
  makes it fail at `gate` (the secured-only owner case, and the `MethodSecurity`/`SecuredOnly`
  params), and `AdvisorCoverageTest` proves its cases.
- Replace `pre_post_authorize_hints_are_contributed` with
  `clew_contributes_no_security_hints_registrar`, on a context with no annotated handler.
- Test: `AdvisorCoverageTest.java` (new).

**Interfaces:**
- Produces:
  - `final class AdvisorCoverage`:
    - `AdvisorCoverage()`, which reads each probe method once;
    - `void require(String handler, Method method, Class<?> userClass, Object bean, Set<String>
      annotationTypes)`. `annotationTypes` holds fully qualified annotation type names. It throws
      `IllegalStateException`.
  - `final class MethodSecurityProbes`, with `static final String NAME`, its class name, for the
    native hint. It has no class-level annotation. Each package-private method carries exactly
    one annotation:
    - `preAuthorize()` carries `@PreAuthorize("true")`;
    - `postAuthorize()` carries `@PostAuthorize("true")`;
    - `preFilter()` carries `@PreFilter("true")`;
    - `postFilter()` carries `@PostFilter("true")`;
    - `secured()` carries `@Secured("probe")`;
    - `rolesAllowed()` carries `@RolesAllowed("probe")`;
    - `permitAll()` carries `@PermitAll`;
    - `denyAll()` carries `@DenyAll`;
    - `none()` carries nothing.
  - `MethodSecurityHandlerAccess` gains the scanners it needs to collect `annotationTypes`. In
    Task 1 the `@PreFilter` and `@PostFilter` scanners are still there for the refusal; Task 3
    reuses them for coverage only.

- [ ] **Step 1: Write the failing tests** in `AdvisorCoverageTest`. Each builds a real
  `AnnotationConfigApplicationContext`, then calls `require` with the handler bean from the
  context.
  - `Without_method_security`:
    - `each_annotation_fails_startup_naming_the_handler_the_annotation_and_the_fix`. A
      `@ParameterizedTest` over the eight annotations. The message contains the handler's
      `HandlerMethod.describe` text, `@<Simple>`, and the fix for its family.
    - `an_unannotated_handler_needs_no_proxy`: `assertThatNoException()` on `require` with an
      empty set.
    - `a_plain_advisor_matching_everything_does_not_count`: a `DefaultPointcutAdvisor` bean.
    - `an_authorization_advisor_matching_everything_does_not_count`: an
      `AuthorizationManagerBeforeMethodInterceptor(Pointcut.TRUE, manager)` bean with
      `ROLE_INFRASTRUCTURE`.
    - `the_message_lists_every_uncovered_annotation_and_one_fix`: a handler with `@PreAuthorize`,
      `@Secured` and `@RolesAllowed`. The message is exactly the copy in Step 3, with `{fix}` =
      `@EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true) (prePostEnabled must stay true)`.
    - `every_probe_carries_the_annotation_it_is_named_for`: each probe method's one annotation is
      its type-name constant.
  - `With_default_enable_method_security`:
    - `pre_and_post_annotations_are_covered` (four cases);
    - `secured_fails_naming_secured_enabled`;
    - `jsr_250_fails_naming_jsr250_enabled` (three cases).
  - `With_secured_only` (`prePostEnabled = false, securedEnabled = true`):
    - `secured_is_covered`;
    - `an_owner_pre_authorize_beside_secured_fails_naming_pre_authorize` (Review Focus 1). The
      message names `@PreAuthorize` and not `@Secured`.
  - `With_jsr_250_only`: `jsr_250_annotations_are_covered`, `pre_authorize_fails`.
  - `With_every_flag`: `every_annotation_is_covered`.
  - `With_method_observations`: `an_observation_registry_bean_changes_nothing`. A covered
    annotation passes (`assertThatNoException()`), and an uncovered one fails with the same
    message as without the registry.
  - `Custom_advisors`: `a_custom_pre_authorize_advisor_bean_counts`. It uses
    `prePostEnabled = false` and an `@Role(ROLE_INFRASTRUCTURE)` bean built with
    `AuthorizationManagerBeforeMethodInterceptor.preAuthorize()`, as Spring's reference guide
    shows.
  - `Placements` (Review Focus 5):
    - `every_declared_placement_is_covered_and_enforced_by_the_proxy`, one `@ParameterizedTest`
      under CGLIB over eight placements: the seven of `SmokeDeclaredGuards` (interface method,
      super-interface method, an interface reached only through an abstract base, overridden
      superclass method, class level, superclass's class level, meta-annotation) and a template
      meta-annotation with an `AnnotationTemplateExpressionDefaults` bean. Under
      `@EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true)`, `require` passes, and
      a direct call through the proxied bean, with a refused `Authentication` in the holder,
      throws `AccessDeniedException`.
    - `the_rule_holds_for_jdk_proxies`: method, class, interface method and interface type with
      `proxyTargetClass = false`. This proves the rule only; clew's scanner refuses JDK proxies.
  - `With_boot_aop_auto_configuration`: `the_rule_holds_under_boot_aop_auto_configuration`
    (CGLIB forced, a foreign `DefaultPointcutAdvisor` present).
  - `Spike_gaps` (cases the spike did not run): `permit_all_and_deny_all_are_covered_with_jsr250`,
    `handle_authorization_denied_does_not_affect_coverage` (`assertThatNoException()` with it
    beside a covered `@PreAuthorize`, and the same failure as without it beside an uncovered one).
  - Start from the spike's `AdvisorCoverageSpikeTest` (worktree
    `/Users/jcarman/IdeaProjects/clew-spike`, deleted after Task 1): reuse its matrix and its
    enforcement assertion (call through the bean as a refused caller; covered must throw, or must
    filter for `@PreFilter`/`@PostFilter`).
  - `Not_proxied`: `a_handler_bean_created_before_the_proxy_creator_fails_startup` (Review Focus
    4). A static `BeanPostProcessor` bean depends on the handler bean.
- [ ] **Step 2: Run the tests and see them fail.** Run
  `./mvnw -pl clew-spring-boot-autoconfigure -Dtest=AdvisorCoverageTest test`. Expected: they do
  not compile, because `AdvisorCoverage` does not exist.
- [ ] **Step 3: Implement.**
  - **The algorithm.** The rule is fixed in R2:

    ```
    advisors = bean is Advised ? its PointcutAdvisors that are, or advise with, an AuthorizationAdvisor : []
    counted  = advisors whose pointcut does not match (probe "none", MethodSecurityProbes)
    for each T in annotationTypes:
        covered(T) = some a in counted: a matches (probe(T), MethodSecurityProbes)
                                        and a matches (method, userClass)
    matches = pointcut.getClassFilter().matches(c) && pointcut.getMethodMatcher().matches(m, c)
    ```

  - **The probes.** Key each probe method by a fixed type-name constant, not by reading its
    annotation: Jakarta Annotations is optional, and without it the JVM silently drops the JSR-250
    annotations. Build the JSR-250 probes only when `MethodSecurityHandlerAccess.ROLES_ALLOWED`
    is present. Report uncovered types in the probe order.
  - **The message** (exact copy; `{fix}` is defined below):

    > `{handler} carries {annotations}, which no Spring Security method-security proxy applies to
    > it, so the check would be skipped. Annotate a @Configuration class with {fix}, in its default
    > proxy mode (not AdviceMode.ASPECTJ).`

    - `{annotations}` is the `@`-prefixed simple names, joined by `, ` with ` and ` before the
      last.
    - `{fix}` is `@EnableMethodSecurity` followed by the needed attributes in parentheses:
      `securedEnabled = true` when `@Secured` is uncovered, and `jsr250Enabled = true` when a
      JSR-250 annotation is.
    - When a pre/post annotation is uncovered, append ` (prePostEnabled must stay true)` to
      `{fix}`.
  - **Where it runs.** In `gate`, call `require` after the annotations are found and before the
    gate is built, only when `annotationTypes` is non-empty. It runs before the early
    `return unannotated`, so a handler whose only annotations are filters (from Task 3) is still
    checked.
- [ ] **Step 4: Update the in-repo apps, poms and test contexts** (R13 and the Files above), so
  that `-Pci verify` passes.
- [ ] **Step 5: Verify.** Run
  `./mvnw -pl clew-spring-boot-autoconfigure,clew-benchmarks,clew-native-smoke,clew-task-multinode -am -Pci verify`
  and the examples command from the Global Constraints. Expected: PASS. During this task clew and
  the proxy both enforce, which is today's behaviour for a proxied app.
- [ ] **Step 6: Commit** as `feat(security): fail startup when no method-security proxy applies an annotation`.

### Task 2: Spring enforces at call time; the seam narrows

**Files:**
- Delete:
  - `clew-engine/.../engine/access/GatedCall.java`;
  - `clew-spring-boot-autoconfigure/.../security/CallChecks.java`.
- Modify in the engine:
  - `HandlerGate.java` (the new `invoke` signature, and javadoc saying a gate no longer checks
    around the call);
  - `handler/HandlerInvoker.java` (the interceptor passes the caller and `taskRun`).
- Modify in autoconfigure:
  - `Callers.java`: `Object runAs(ClewIdentity caller, boolean taskRun, Supplier<Object> body)`.
    `body` no longer receives the `Authentication`.
  - `CallerGate.java`: `invoke` is `callers.runAs(caller, taskRun, proceed)`.
  - `MethodSecurityGate.java`: holds the handler access's `CallerGate` and delegates `invoke` to
    it, so the two gates share one `invoke`. Delete `check`, `require`, `ACCESS_DENIED`, the
    `CallChecks` field and constructor parameter, and the imports they leave unused
    (`MethodInvocationResult`, `SimpleMethodInvocation`, `GatedCall`). Rewrite the class comment's
    `invoke` bullet: the proxy checks around the call.
  - `MethodSecurityHandlerAccess.java`: delete `postAuthorize` and its setup. `argumentFree`
    stays. Its class comment no longer says clew enforces whether or not a proxy wraps the bean.
  - `AccessDeniedTranslator.java` and the security `package-info.java`: their comments name the
    proxy, not clew's own checks, as what throws during a call.
- Update the tests that use the old signature:
  - `RecordingGate` (records `record Call(ClewIdentity caller, boolean taskRun)`), `SubjectGate`,
    `HandlerGateTest`, `HandlerGatesTest`;
  - `ObservedServer`, `ResourceHandlersEdgesTest`, `TaskRunnerTest`;
  - `MethodSecurityHandlerAccessTest`, `ClewMethodSecurityAutoConfigurationTest`.

**Interfaces:**
- Consumes Task 1's test contexts, which declare `@EnableMethodSecurity`.
- Produces:
  - `HandlerGate.invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed)`;
  - `Callers.runAs(ClewIdentity, boolean, Supplier<Object>)`.

- [ ] **Step 1: Write the failing tests.**
  - Engine:
    - `HandlerGateTest`: delete `closed_gate_sees_bound_arguments`. The existing
      `a_task_run_context_marks_the_call_as_a_task_run` and `a_missing_context_is_anonymous`
      assert on `RecordingGate`'s `Call` records instead of `GatedCall`; add no new test.
    - `TaskRunnerTest` asserts `taskRun` through the `Call` records.
  - Autoconfigure, new `@Nested class Spring_enforces` in
    `ClewMethodSecurityAutoConfigurationTest`. It runs through the engine harness, with
    `@EnableMethodSecurity` and a counting `@bean` policy:
    - `an_argument_dependent_check_runs_once_per_call`: the policy count is 1. A wrong `#owner`
      gets -32001 and the body counter stays 0.
    - `an_argument_free_check_runs_at_the_call_start_and_in_the_proxy`: the count is 2 for a
      `tools/call`, and 3 for a `resources/read` (`permits`, `admits`, the proxy). This pins
      R3's documented cost.
    - `post_authorize_is_applied_by_the_proxy`: a refused result gets -32001, and the body counter
      is 1.
    - `a_proxy_refusal_is_published_once`: one `AuthorizationDeniedEvent` for an argument-dependent
      refusal.
    - `a_hidden_tool_called_by_name_never_reaches_the_proxy` (Review Focus 2): the error equals
      that of an absent tool, and the body counter stays 0. Exactly one
      `AuthorizationDeniedEvent` is published, clew's call-start refusal (R5), whose source is
      clew's list invocation (a `SimpleMethodInvocation`); none comes from the proxy.
    - `a_task_run_installs_the_rebuilt_caller_for_the_proxy`: `@PreAuthorize("hasAuthority('X')")`
      on a task tool. The live caller holds `X`, and the rebuilt caller lacks it. The task fails
      with -32001 (R6).
  - Delete these tests, whose behaviour the proxy now owns:
    - in `MethodSecurityHandlerAccessTest`:
      - `Argument_dependent`'s `argument_dependent_handler_is_listed_and_checked_with_arguments`
        (keep only its `permits` assertion, as `an_argument_dependent_handler_is_visible_to_all`);
      - `an_empty_holder_checks_the_arguments_against_the_rebuilt_caller`;
      - `names_from_p_or_unknown_variables_are_checked_at_the_call`;
      - `invoke_of_an_argument_free_gate_leaves_the_decision_to_permits`;
      - `a_call_refused_on_its_arguments_is_published`;
      - `a_result_refused_after_the_call_is_published`;
    - in `MethodSecurityGateTest`: nothing; both of its tests are on `permits` and `admits`.
- [ ] **Step 2: Run the tests and see them fail.** Run
  `./mvnw -pl clew-engine -Dtest='HandlerGateTest,TaskRunnerTest' test` and
  `./mvnw -pl clew-spring-boot-autoconfigure -am -Dtest=ClewMethodSecurityAutoConfigurationTest test -Dsurefire.failIfNoSpecifiedTests=false`.
  Expected: they do not compile against the old signature. Quote the output.
- [ ] **Step 3: Implement** the signatures above. `Callers.runAs` keeps its `try`/`finally`
  restore, with no catch.
- [ ] **Step 4: Verify.**
  - Run `./mvnw -q -pl clew-engine -amd -DskipTests test-compile` (dependents, including the
    benchmarks).
  - Then `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure,clew-benchmarks -am -Pci verify`.
  - Then the JVM smoke and examples commands from the Global Constraints: this task is where clew
    stops checking at call time, so their owner, `@PostAuthorize` and task scenarios must now
    pass through the proxy alone.
  - Then conformance on port 8093.
  - Expected: PASS, and conformance unchanged.
- [ ] **Step 5: Commit** as `refactor(security): Spring's proxy enforces at call time; clew only asks and installs the caller`.

### Task 3: Lift the refusals the proxy now covers

**Files:**
- Modify `MethodSecurityHandlerAccess.java`:
  - delete `requireNoFilter` and `requireTaskCompatible`, and the `@ClewTask` branch;
  - the filter scanners now only feed `annotationTypes`;
  - a handler whose method or user class carries `@HandleAuthorizationDenied` (found with
    `MergedAnnotations`, `TYPE_HIERARCHY`) leaves out only its argument-free `@PreAuthorize`
    manager from `argumentFree`, and its completions still ask every check, as R9 says;
  - its class comment and `gate`'s `@throws` drop the filter and task-tool refusals.
- Modify the comments that say filters fail startup: the security `package-info.java`, and
  `ClewMethodSecurityAutoConfiguration`'s first class-comment bullet.
- Tests: `MethodSecurityHandlerAccessTest`, `ClewMethodSecurityAutoConfigurationTest`,
  `MethodSecurityIT`.

**Interfaces:**
- Consumes Task 2's narrowed gate.
- Produces no new types.

- [ ] **Step 1: Write the failing tests.** All run under `@EnableMethodSecurity`, through the
  engine harness unless noted. Spring's filters clear and refill the collection, so every
  `@PostFilter` tool here returns a new `ArrayList`, never `List.of` or `Stream.toList()`.
  - `Filters`, replacing the five startup-failure tests:
    - `pre_filter_filters_the_bound_argument`: `@PreFilter("filterObject != 'secret'")` on a
      `List<String>` parameter. The tool echoes `["a"]` for `["a","secret"]`.
    - `post_filter_filters_the_result`.
    - `a_filter_only_handler_is_visible_to_all`.
    - `a_filter_only_handler_without_a_proxy_fails_startup`: in `MethodSecurityHandlerAccessTest`,
      with no `@EnableMethodSecurity`, `gate` throws naming `@PreFilter`. This pins that a
      filter-only handler reaches `require` before the `unannotated` return.
  - `Task_tools`, replacing its two startup-failure tests:
    - `post_authorize_on_a_task_tool_fails_the_task_forbidden`;
    - `an_argument_dependent_task_tool_is_listed_and_checked_on_each_run`: the right owner
      completes, and the wrong owner's task fails with -32001;
    - `post_filter_on_a_task_tool_filters_the_task_result`.
  - `Handle_authorization_denied`:
    `a_handler_with_handle_authorization_denied_is_listed_and_returns_its_substitute`. A refused
    caller sees the tool in `tools/list`, and its call returns the handler's value.
  - `MethodSecurityIT`: `a_task_whose_post_authorize_refuses_fails_forbidden`, over HTTP with a
    JWT.
- [ ] **Step 2: Run the tests and see them fail.** Run
  `./mvnw -pl clew-spring-boot-autoconfigure -am -Dtest='MethodSecurityHandlerAccessTest,ClewMethodSecurityAutoConfigurationTest' test -Dsurefire.failIfNoSpecifiedTests=false`,
  then `./mvnw -pl clew-spring-boot-autoconfigure -am verify -Dit.test=MethodSecurityIT -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`
  (a failsafe IT, which `test` never runs). Expected: the filter and task-tool tests fail at
  startup with the old refusals; the `Handle_authorization_denied` test fails because the tool
  is hidden from the refused caller. Quote the output.
- [ ] **Step 3: Implement** the deletions and the R9 rule.
- [ ] **Step 4: Verify.** Run `./mvnw -pl clew-spring-boot-autoconfigure -am -Pci verify`.
  Expected: PASS.
- [ ] **Step 5: Commit** as `feat(security): filters, task-tool post-checks and @HandleAuthorizationDenied through the proxy`.

### Task 4: Native, multinode and the example

**Files:**
- Modify `aot/ClewRuntimeHints.java`. `MethodSecurityProbes` is package-private in `security`,
  so write its name out, as the probes are, in a new `introspectedNames()` list. Register each
  name with `registerType(TypeReference.of(name), MemberCategory.INTROSPECT_DECLARED_METHODS)`.
  `probedNames()` registers bare types with no member category, so the probe class doesn't
  belong there. (`clewPrePostAuthorizeHints` already went in Task 1.)
- Modify the test opener `aot/ProbedNames.java`: add `introspected()`.
- In `clew-native-smoke`:
  - `SmokeGuardedTools.java`: a `@PostFilter("filterObject.startsWith('PERM_')")` tool,
    `my_authorities`, that returns the caller's authority names in a new `ArrayList` (Spring's
    filter clears and refills it, so not `Stream.toList()`);
  - `SmokeScenarios.java`: `assertAPostFilterKeepsOnlyMatchingEntries`, wired into `JvmSmokeIT`
    and `NativeSmokeIT`.
- `examples/secured`: an IT for its new behaviour is not needed. The existing
  `a_hiker_signing_as_the_ranger_is_forbidden` is now proved by the proxy alone.

- [ ] **Step 1: Write the failing tests.**
  - `ClewRuntimeHintsTest`: `every_introspected_name_has_its_declared_methods_introspected`.
    For each name in `introspectedNames()`, it asserts
    `RuntimeHintsPredicates.reflection().onType(TypeReference.of(name)).withMemberCategory(INTROSPECT_DECLARED_METHODS)`.
  - `ClewMethodSecurityAutoConfigurationTest`: `the_method_security_probes_are_introspected_in_an_image`
    asserts that `ProbedNames.introspected()` (a new opener beside `all()`) contains
    `MethodSecurityProbes.NAME`.
  - `assertAPostFilterKeepsOnlyMatchingEntries`.
- [ ] **Step 2: Run the tests and see them fail.** Run the JVM smoke command from the Global
  Constraints. Expected: the new scenario fails.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Verify.**
  - Multinode: `./mvnw -pl clew-task-multinode -am verify`. Expected:
    `takeover_runs_with_the_rebuilt_owner` passes. With Task 1's owner-specific expression, the
    proxy refuses the stale `bob`, so completion proves it judged the rebuilt owner (Review
    Focus 3).
  - Examples, with ITs, by the command in the Global Constraints.
  - Native on the Mac: `CLEW_CONFORMANCE_PORT=8093 CLEW_SMOKE_PORT=8094 ./native-acceptance.sh`.
  - Native on hodor: `./native-acceptance.sh --host hodor`.
  - Expected: every leg passes. If a placement or the proxy fails only in native, log it in the
    carry-over file before working around anything.
- [ ] **Step 5: Commit** as `test(native): method security through Spring's proxy in the image`.

### Task 5: Docs and gate

- [ ] **Docs.**
  - `docs/guides/security.md`, "Method security":
    - `@EnableMethodSecurity` is required, with a flag table: annotation family → flag;
    - the R14 migration admonition;
    - the topic table gains `@PreFilter`/`@PostFilter` and `@HandleAuthorizationDenied`;
    - "What startup refuses" adds R2 and R15, keeps R10, and drops the filter and task-tool
      items;
    - "Double evaluation" is rewritten as R3's cost: twice per tool or prompt call, three times
      per `resources/read`;
    - "Tasks" states R6 and R8.
  - `docs/guides/native-image.md`: "Method security works without `@EnableMethodSecurity`"
    becomes R11.
  - `docs/guides/observability.md` "Denials": R5's split.
  - `llms.txt` lines 87–91.
  - `examples/secured/README.md`: the "no `@EnableMethodSecurity` and no proxy" line (around line
    168) and its task section ("access is decided once") per R6 and R13.
  - Design §11 "Method security (M7a)": rows 2 (the proxy checks at call time), 3, 5 (the proxy
    sees the rebuilt caller), 7 and 8 per R1–R9. Design §9.3 "Takeover runs with identity only":
    the proxy checks each run as the rebuilt owner.
  - Roadmap row 7a: "reworked 2026-12-20, [plan](2026-12-20-clew-method-security-proxy.md)".
  - The 7a plan: one line under Decisions 3 and 7, "Superseded 2026-12-20 by R1/R6–R8 of the
    proxy plan", and one under Decisions 5 and 8, "Amended 2026-12-20 by R6 and R5 of the proxy
    plan".
  - **CHANGELOG `[Unreleased]`, edited in place.** Replace the "Spring method security on
    handlers" entry (around line 874) with this, then check that every line is ≤100 characters
    with `awk 'length > 100' CHANGELOG.md`:

    ```
    - Spring method security on handlers (`clew-spring-boot-autoconfigure`), enforced by the
      application's `@EnableMethodSecurity` proxy: `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`,
      `@PostFilter`, `@Secured`, JSR-250 and `@HandleAuthorizationDenied` on tools, prompts,
      resources, templates and completers. Startup fails, naming the handler and the
      `@EnableMethodSecurity` flag to set, for an annotation no proxy on its bean applies. Lists
      leave out what the caller may not use, and a hidden handler gives the unknown-name error. A
      denial during a call is -32001 `Forbidden` (`ErrorCodes.FORBIDDEN`). Each task run is checked
      as its rebuilt caller. Startup fails for `@AuthorizeReturnObject` on a handler, for
      `SecurityContextHolder` strategy `MODE_GLOBAL`, and for two `JwtAuthenticationConverter` beans.
    ```

    Replace the native entry (around line 912) with:

    ```
    - Method security in a native image: Spring AOT builds the `@EnableMethodSecurity` proxies, and
      clew registers each superclass and interface that declares a handler method, so an
      inherited annotation is found for lists as on the JVM.
    ```

  - Commit as `docs: method security through Spring's proxy`.
- [ ] **Gate** (run by the controller, not an agent).
  - `./mvnw -Pci clean verify` in a detached worktree;
  - javadoc with 0 warnings;
  - examples with ITs, by the command in the Global Constraints;
  - multinode;
  - conformance on port 8091 (the controller's port; agents stay on 8093–8095);
  - native on the Mac and on hodor through `native-acceptance.sh`;
  - coverage ≥95% per module;
  - zero SonarCloud issues on a draft PR;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - then merge to main and push.
