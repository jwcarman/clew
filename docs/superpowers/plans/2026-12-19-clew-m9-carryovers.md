# M9 carry-overs

Items left open by M9 (native image and observability).

## To 9b (simplification review)

James, 2026-12-19: M9 merges first, and these become named 9b targets. Each needs a deletion
argument, or a defence that names its attacker.

- **Observations.** There are three conventions plus `ClewRequestObservationContext`, whose
  constructor had 8 parameters before the Sonar fix, plus MDC handling and the I1 wrapper that
  names user task conventions. Is the convention count earned?
  - Residual: a `GlobalObservationConvention` registered directly on the registry without a name
    is still invisible to `management.observations.enable.*`. The Javadoc says so; decide
    whether to keep it that way.
- **The audit path.** `AuditingObservationHandler` infers outcomes from observation contexts.
  Naming the right resource took two engine changes: `MethodHandler.observedTarget` now takes the
  `RequestContext` with a two-argument `withTarget`, and `ResourceMatch` gained a `target` field
  (final review I4 and R1). Look for a simpler seam.
- **`ClewHandlerAotProcessor`'s hierarchy walk.** The fix wave found that Spring already registers
  every bean's interfaces and their super-interfaces. Only the overridden-superclass case
  (`wipe_cache`) needed clew. Is the interface part of the walk redundant? Keep the superclass
  part, and keep the native tests that prove it.
- **`native-acceptance.sh`.** It runs to roughly 150+ lines of bash, with `--host`, `--keep`,
  `--leg` and `--no-mise`. Check each option earns its keep.
- **`getIfUnique`→NOOP when there are two `ObservationRegistry` beans** (Task 7 ruling). Boot's own
  consumers would probably fail first.
- **Record-argument nesting** (logged during M9).
- **Final review Minors left open:**
  - M6: `ClewObservations.currentRequest()` is public but has one caller.
  - M7: a cancelled or disconnected request shows `error.type=none`, the same as a success.
  - M8: `engine.internal.NativeImage` exists only for autoconfigure's prompt hints.
  - M9: `responded` is set before the transport write, so a failed write is audited by its
    outcome, not as `incomplete`.
- **Task 6 Minor 8:** the resource template match runs twice on an observed read.
- **Task 9 Minor M4:** a test helper's name.

- **Surviving PIT mutants from M9 (PR #9 report).** Kill each one with a test, or delete the
  equivalent code it sits in. ClewObservations has 14, plus 2 in its NamedTaskConvention.
  TaskRunner has 13 and ClewEngine 6. ClewRequestObservationContext has 3. TaskJson,
  JdbcTaskTable, ResourceHandlers, ToolHandlers and PromptHandlers have 2 each. The conventions,
  ClewMdc and ClewRuntimeHints have 1 each. The AOT processor and the audit handler were done
  before the merge.

## Upstream reports (James's OK before posting)

- Netty: the shared-arena shutdown hang on GraalVM 25 (netty/netty#17172). Post a comment with
  clew's results: run-time init of `CleanerJava25` is refused, and `-H:+SharedArenaSupport` works
  at -O2 on NIK 25.0.5.1 on macOS and Linux.
- Spring Security: `JwtAuthenticationToken` is not registered for reflection, so
  `authentication.name` in `@PreAuthorize` fails natively.
- graalvm-reachability-metadata: exact-mode crashes on the Tomcat 11.0.23, liquibase-core 5.0.3 and
  HikariCP 7.0.2 entries.
