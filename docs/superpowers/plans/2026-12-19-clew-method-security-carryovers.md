# 7a carry-overs

Items left open when 7a (Spring method security) landed on 2026-12-19.

## To M9 (native)

All three are done in M9 (2026-12-19).

- **Done (closed, no cache; M9 Decision 19, Task 9).** **Encoded-bytes cache for guarded lists**
  (Decision 9, deferred). M9 measured 200 guarded tools with the costliest gates at 141.9 µs a
  list, below the 1 ms threshold (`docs/notes/performance-history.md`), so no cache is built.
  - Today a list with any gate assembles an `ArrayNode` of the shared descriptor nodes per call and
    encodes it again. A cache keyed by the visibility mask needs a transport seam for pre-encoded
    results; Jackson `RawValue` nodes would break consumers that inspect the tree.
  - Numbers (JMH, 2 iterations, loaded machine, indicative):

    | Benchmark | µs/op |
    |---|---|
    | 25 simple open tools, no gate | 5.6-5.9 |
    | 50 guarded tools, 25 listed (empty holder, 50 rebuilds) | 26.4-26.5 |
    | same, live caller | 24.0-25.4 |
    | `tools/call` without arguments, no Spring Security | 1.49-1.60 |
    | same with Spring Security (rebuild or live) | 1.53-1.65 |

  - So about 0.4 µs per gated entry and about +0.05 µs per call. Worth caching only for large lists.
- **Done (M9 Task 5).** **SpEL and the authorization managers under AOT.** Spring's managers parse and evaluate SpEL
  reflectively; check hints for `PreAuthorize`, `PostAuthorize`, `Secured`, JSR-250 and
  expression-root types, and for `@bean` references. clew declares Spring Security's own
  `PrePostAuthorizeHintsRegistrar`, so `@bean` references work natively. `authentication.name` with
  a JWT caller needs `JwtAuthenticationToken` registered, a Spring Security gap that the smoke app
  carries (`SmokeSecurityHints`) and the README documents.
- **Done (M9 Tasks 3 and 5).** **Synthetic `Jwt`.** `JwtIdentityAuthentications` builds a `Jwt` and runs the app's
  `JwtAuthenticationConverter`; check the converter and its types under native. The native smoke
  test `a_task_run_rebuilds_the_jwt_caller` passes on both store images.

## Later

Rulings from the M9 plan's "Not in M9".

- Closed, no action (M9). Dropped (2026-12-19): switching to Spring's AOP Alliance interceptors. methodical declined the
  bridge (methodical#35), and carrying an adapter in clew would add three classes and a
  `Throwable` bridge to save one copied `@PreFilter` target lookup. Recheck that lookup against
  Spring's on Spring Security upgrades.
- To 9b. Consider refusing `SecurityContextHolder` `MODE_GLOBAL` at startup instead of documenting it.
- After 1.0 (a feature; startup fails with the fix named today). Apply `@AuthorizeReturnObject`
  instead of failing startup, through Spring's
  `AuthorizationProxyFactory` on the handler's result.

## Deferred from the final review

- **To 9b. M2. One home for the task-tool rule.** Move the argument-dependent check from
  `ToolHandlers.registerWith` (whose message carries Spring vocabulary into the engine) into
  `MethodSecurityHandlerAccess.requireTaskCompatible`; then delete
  `HandlerGate.argumentDependent()`, `MethodSecurityGate`'s field and the `OPEN` override.
- **To 9b. M5. One bad expression fails a whole list.** A runtime SpEL error in one argument-free gate
  (such as a missing `@bean`) makes that caller's whole list an internal error. It fails closed;
  optionally hide the entry and log a WARN naming the handler.
- **To 9b. M7. Inheritable thread-locals on stdio.** Documented as unsupported
  (`MODE_INHERITABLETHREADLOCAL` over stdio). Alternatively build the stdio request threads with
  `.inheritInheritableThreadLocals(false)`.
- **Closed, accepted (M9). M8. A gated `resources/read` evaluates the answering match's gate twice** (`permits`, then
  `admits`), about 0.4 µs. Accepted: the price of never publishing a false denial.
- Ledger minors (T1, T2, T4 M4 and T4 M6 to 9b; T5 done in M9 Task 9):
  - T1: assert `outputSchema`; the `instanceof HandlerContext` comment; formatting.
  - T2: the duplicated lookup in `CompletionRegistry.knows`.
  - T4 M4: no INFO log when the `JwtAuthenticationConverter` falls back to Spring's default.
  - T4 M6: the `BigInteger` time claim.
  - T5: benchmark like-with-like. Done: the guarded and open fixtures share their descriptors, and
    the setup checks that they answer the same bytes.
