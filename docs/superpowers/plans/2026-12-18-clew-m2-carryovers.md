# Carry-overs from milestone 1 into the milestone 2 plan

Binding owner decisions and controller rulings. Each must appear in the M2 plan as a task or a step of one.

1. **First task: I3 transport hand-off.** Response headers / status are written from the handler virtual thread; move all servlet writes to a single, well-defined hand-off so headers are never written off the container's expectations (Task 1 of the M2 plan carries the detail). Revisit Ruling 9 (GuardedSink binds the request thread; cross-thread notify throws) — progress notifications may need a serialized, thread-safe sink.
2. **Progress notifications through the SSE path** (`notifications/progress`, `progressToken` from `_meta`) — conformance scenario `tools-call-with-progress` is currently an expected failure.
3. **Prompts, resources, resource templates, completions** — expected-failure scenarios to turn green: completion-complete, resources-list, resources-read-text, resources-read-binary, resources-templates-read, prompts-list, prompts-get-simple, prompts-get-with-args, prompts-get-embedded-resource, prompts-get-with-image (clew-conformance/expected-failures.yaml).
4. **User-throwable protocol exception** in clew-api (resources need "resource not found" as a JSON-RPC error; today a tool throwing engine `ClewException` is documented unsupported). `TranslatedError` is sealed with one permit `ToolError`; a JSON-RPC outcome may become a new permit.
5. **Application-mapper seam (James, 2026-12-17):** the protocol wire keeps clew's own mapper; add an opt-in seam to use an application-chosen Jackson mapper/customizer for tool (and prompt/resource) parameter and return binding, with the schema generator honouring the same configuration (naming strategy, modules) so schemas stay accurate.
6. **User-supplied input schema** for a tool (conformance json_schema_2020_12_tool needed a ToolRegistry override).
7. **Draft-suite gaps:** missing `_meta` → suite wants HTTP 400 (today 200/-32602; check the spec text before changing Ruling 10); `_meta` without `clientCapabilities` accepted (validation gap); SEP-2243 `x-mcp-header` custom header validation.
8. **Notifications:** `notifications/cancelled` handling; version-checking on notifications.
9. **Conformance in CI** (M12): run `clew-conformance/run-conformance.sh` (or equivalent) in GitHub Actions as a gate.
10. **HTTP 415** for a wrong `Content-Type` (M10).
11. **`@Nested` cleanup** for remaining flat test classes (M13).
12. **Schema test-jar** (N9): stop reaching into `../clew-model/src/test/resources` from clew-engine and clew-http; dependency:analyze flags a resource-only test-jar, so ship a small `SpecSchema` helper class in the test-jar and use it from the schema tests. No analyzer ignores.
13. **Origin rule duplication:** ClewProperties and ClewHttpSettings each validate allowed origins; add a shared case table (or one rule) so they cannot drift.
14. **Optional-HTTP isolation proof:** add a real run of the engine auto-configuration on a classpath without clew-http and spring-webmvc (e.g. surefire/failsafe execution with classpathDependencyExcludes).
15. **README/Javadoc wording** that promises M2 items must match this plan (soften or deliver).
16. Evaluate **methodical 0.15.0** (ParameterNameResolver seam, core absent-value handling) if released; adopt only if it simplifies ToolSignature.

Not M2 (leave out): elicitation/journaled replay (M3), tasks (M4), Redis (M5), OAuth2 (M6), native + observability (M7), stdio (post-1.0).

## I3 detail (from the M1 final review)

**I3. The handler's virtual thread mutates the servlet response outside Spring's hand-off.**
- Where: `clew-http/.../HttpResponseSink.java:94-95,127-129`, `ClewHttpController.java:128`.
- What: the virtual thread starts before the controller method returns, then calls
  `response.setStatus`, `setContentType` and `setHeader` directly. Spring buffers early
  `emitter.send` calls so they run on the container thread; these direct calls bypass that. For
  fast handlers (`tools/list` and `server/discover` are precomputed) the two threads overlap as a
  rule, not as an exception. Tomcat's response and its header map are not thread-safe. With
  Spring Security present, `HeaderWriterFilter` writes headers on the container thread while the
  filter chain unwinds, which is exactly this window.
- Also: the same calls sit outside `send`'s `try`. If the container recycles the response between
  the `dropped()` check and `setStatus` (timeout or disconnect), the stale facade throws
  `IllegalStateException`, which surfaces as an ERROR log "failed outside the engine" on a plain
  disconnect. That breaks Review Focus 5 ("no ERROR-level log").
- I verified Spring 7.1.0 does not flush on return for a bare emitter, so status and content type
  are honoured today. The concern is the data race, not a lost status in the tests.
- The ledger has this as a Task 9 deferred minor. Seen with M2 (SSE gets real use) and M6
  (Spring Security) ahead, it is Important.
- Fix options: (a) carry status and content type through Spring, for example a `DeferredResult`
  whose value is either a `ResponseEntity<String>` (JSON path) or a `ResponseEntity` wrapping the
  emitter (SSE path), so every header write happens on a container thread; or (b) keep the design
  but move the three header calls inside the guarded write and prove with a test, with Spring
  Security on the classpath, that headers are intact under load.
- When: first task of M2, before progress notifications build on this path. Not a merge blocker.

