# Carry-overs from milestone 2 into the milestone 3 plan

Owner decisions and controller rulings still open after M2. Each one must appear in the M3 plan as a task, a step, or an explicit "not in M3" line.

1. **Draft-suite gaps.** After M2 the draft suite passes 56 and fails 14. M3 owns the 10 `input-required-result-*` scenarios; turn every one green. Four `server-stateless` checks need diagnostic tools. Say which milestone owns each, and name `test_logging_tool` explicitly: no milestone owns logging yet, and James decides.
2. **`ClewContext` grows `step` and `elicit`** (M2 Decision 3: a method parameter, not a ScopedValue). Progress and cancellation stay as they are.
3. **SSE-switch test strength** (cleanup review Minor 1). `ResponseThreadingIT` / `TestEngines` now release their latch when the `text/event-stream` header is written, which is weaker than the old 200 ms settle. If M3 touches the transport, also release on the first body write, or add a bounded settle.
4. **Static `SWITCHED_TO_SSE` latch** (cleanup review Minor 2). It assumes the integration tests run serially. Keep them serial, or make the latch per-test.
5. **Two mappers** (James, 2026-12-18). Journal values (step results, elicitation answers) are user-typed, so the application's JsonMapper serializes them. The token envelope is clew's own wire, written by the protocol mapper.
6. **Strings from the client** that are echoed in error messages pass through `LogSafe.clientString` (M2 final review).
7. **Every gate runs in a detached worktree**: the IDE recompiles stale classes into target/ during builds.
8. **Not M3:** making `conformance` a required check (James's call after a green PR run); the clew-model-tests jar deploying (M10); enabling GitHub Pages for clew, a repository setting for James.

## Carried to milestone 4 (James, 2026-12-18)

- **Task cancellation runs on the heartbeat.** `tasks/cancel` sets `cancelled` in the store. The node holding the lease finds out on its next heartbeat (default 10 s) and interrupts its own execution. There is no cancel pub/sub signal and no per-node map from task to thread. The M4 plan amends design §9.4 to match, and M5 drops the Redis cancel channel.
- **Plain calls have no in-flight tracking.** Task 5a of M3 removes it.

## For milestone 9 (native)

- James (2026-12-18): native is verified in one "nativization" pass at the end, not per milestone.
- Elicitation types named only inside a handler body (`ctx.elicit("x", Answer.class)`) are invisible to Spring AOT, so Jackson binding and schema generation for them need hints. Decide the mechanism in M9: documented `@RegisterReflectionForBinding`, a clew annotation, or a build-time scan. Either way, give a clear error naming the type when hints are missing.

## For milestone 4 (from the M3 final review)

- Cancellation is tasks-only (James, 2026-12-18): `notifications/cancelled` stays accepted and ignored; only `tasks/cancel` cancels. No per-request cancel plumbing.
- No deprecated features (James, 2026-12-18): no sampling, roots or logging, not even no-op conformance tools.
- Record tool arguments: apply ElicitationShape's canonical-creator rule (a record whose binding mapper builds it through a non-canonical `@JsonCreator` must not advertise fields it cannot read), or document the POJO limits.
- ITs: bind `server.address=127.0.0.1` and target `127.0.0.1`, not `localhost`. One gate run saw 12 of 13 ReplayIT requests get 404 within 1.4 s; a rerun was clean.
- `ClewStartupBanner`: `transport.getIfAvailable` throws if a second `BannerTransport` bean exists; revisit when another transport lands.
- `Journal.append` and `checkCap` cost O(n²) per round; revisit when tasks reuse the journal.
- Leftover minors, all cosmetic:
  - Task 3: shared trees and deepCopy.
  - Task 4: test relabel and `List.of` hoist.
  - Task 5: a clearer message for read-view-dropped components, and a creator-properties doc note.
  - Task 6:
    - nested property-level `@JsonIgnoreProperties`;
    - ToolSchemaGenerator PIT survivors (`headerProperty`/`$defs`).
  - Task 8/9: test helper dedupe.
  - Task 11: detection tests for prompt, resource, completion and proxied beans.
