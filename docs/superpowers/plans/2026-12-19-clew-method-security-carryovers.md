# 7a carry-overs

Items left open when 7a (Spring method security) landed on 2026-12-19.

## To M9 (native)

- **Encoded-bytes cache for guarded lists** (Decision 9, deferred).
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
- **SpEL and the authorization managers under AOT.** Spring's managers parse and evaluate SpEL
  reflectively; check hints for `PreAuthorize`, `PostAuthorize`, `Secured`, JSR-250 and
  expression-root types, and for `@bean` references.
- **Synthetic `Jwt`.** `JwtIdentityAuthentications` builds a `Jwt` and runs the app's
  `JwtAuthenticationConverter`; check the converter and its types under native.

## Later

- Switch to Spring's AOP Alliance interceptors (`AuthorizationManagerBeforeMethodInterceptor`,
  `PreFilter`/`PostFilterAuthorizationMethodInterceptor`) once methodical ships an aopalliance
  bridge, which centralizes the `Throwable` policy. Then delete clew's copy of the `@PreFilter`
  target lookup.
- Consider refusing `SecurityContextHolder` `MODE_GLOBAL` at startup instead of documenting it.

## stdio docs

- Every stdio request is anonymous, so only handlers anonymous callers may use are listed. Say so
  in the stdio docs.
