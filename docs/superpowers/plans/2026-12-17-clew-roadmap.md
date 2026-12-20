# clew 1.0 roadmap

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md)

The design covers several subsystems that each work on their own, so 1.0
is built as a sequence of milestone plans.
- Each milestone ends with working, tested software.
- Each gets its own detailed plan, written when the previous milestone
  lands, so it can build on what actually exists.
- Milestones 1 to 9, with 6a to 6c, have detailed plans so far. Order after 6a: the autoconfigure package split, then M7, then 6b and 6c, then 7a (James, 2026-12-18).

| # | Milestone | Ends with | Design § |
|---|---|---|---|
| 1 | **Foundation: tools over HTTP** ([plan](2026-12-17-clew-m1-foundation.md)) | Build on oss-parent and the repo standard; native spike done; model, JSON-RPC core, dispatch, the tool parameter model, `@ClewTool`, `tools/list`, `tools/call`, `server/discover`, streamable HTTP, the starter; conformance passing for tools and discovery on the JVM | 3, 5, 6, 7, 10, 13 (spike) |
| 2 | **Remaining primitives** ([plan](2026-12-18-clew-m2-primitives.md)) | Prompts, resources, resource templates, completions; progress notifications through the SSE path; conformance for those scenarios | 5, 7, 10 |
| 3 | **Journaled replay** ([plan](2026-12-18-clew-m3-replay.md)) | Journal model, `ctx.elicit` (`ElicitResult`), `ctx.step`, execution IDs and `StepKey`, the encrypted `requestState` token with key rotation, size cap, identity binding; conformance for elicitation via `input_required` | 8 |
| 4 | **Tasks, single node** | `@ClewTask` decision rule, `TaskStore` SPI and in-memory store, task runner with leases and heartbeats, takeover (`RESUME`/`FAIL`), cancellation by interrupt, ownership checks, the isolated wire-mapping package; conformance for the tasks scenarios | 9 |
| 5 | **Durable task stores and multi-node** ([plan](2026-12-18-clew-m5-task-stores.md)) | `clew-task-redis`, `clew-task-jdbc` and the `clew-task-tck` contract kit; Testcontainers multi-node tests over Redis and PostgreSQL (takeover resumes at the first unfinished step, cancel seen by the node holding the lease on its heartbeat, exactly-once resume, foreign-principal isolation across nodes); the M4 carry-overs | 9, 14 |
| 6 | **Prompt templates** ([plan](2026-12-18-clew-m6-prompt-templates.md)) | `ClewPromptTemplate` and `ClewPromptTemplates` in `clew-api`; a default engine on Spring's `PropertyPlaceholderHelper` (`${name}`, `${name:default}`, escaping); `${...}` placeholders in annotation metadata resolved by the scanner; Mustache deferred to after 1.0 | 1, 7 |
| 6a | **Tasks hardening** ([plan](2026-12-18-clew-tasks-hardening.md)) | The Fable tasks review's fixes: store-write resilience, runner correctness and lifecycle logs, the clock bound and a pluggable `Clock`, the `TaskStore` SPI reshape (owner and attributes, attempts, lease release), active-task caps, a wider TCK | 9 |
| 6b | **0.1.0 polish** ([plan](2026-12-18-clew-polish.md)) | Required record fields in schemas, server `instructions`, `serverInfo` on every response, tool hints and icons | 7 |
| 6c | **Schemas and forms** ([plan](2026-12-18-clew-schemas-and-forms.md)) | Jakarta and Swagger annotations as schema keywords, every tool call validated against its advertised schema, opt-in output validation, richer elicitation forms with runtime defaults and choices | 7, 8 |
| 7 | **Slim OAuth2** ([plan](2026-12-18-clew-m7-oauth2.md)) | `clew-oauth2`: everything the MCP 2026-07-28 authorization spec requires of a server (the plan maps every server MUST/SHOULD to a task or a reason it is another party's): resource-server token validation, audience binding (RFC 8707), no token passthrough, RFC 9728 metadata, `WWW-Authenticate` on 401 and `insufficient_scope` on 403; identity in `RequestContext` | 11 |
| 7a | **Spring method security** ([plan](2026-12-19-clew-method-security.md)) | Done. Handlers honour Spring Security's own `@PreAuthorize`/`@Secured`, with no clew annotations or guard SPI: clew evaluates each handler's annotation through Spring's `AuthorizationManager` to hide what a caller may not use from `tools/list`, `prompts/list` and `resources/list`, checks before every call, maps `AccessDeniedException` to a JSON-RPC error, and checks tasks at acceptance (any run-time check rebuilds an `Authentication` from the stored `ClewIdentity`). A Who integration stays out of 1.0 (James, 2026-12-19: stay as Spring-native as possible) | 11 |
| — | **MCP Apps and A2UI** (unscheduled) | `clew-apps`: the MCP Apps server half (the `io.modelcontextprotocol/ui` capability, `ui://` resources from inline HTML or a classpath bundle, tool-to-UI links with CSP and sandbox, fail-fast on dangling links). `clew-apps-a2ui`: a built-in, self-contained renderer app on `a2ui-chakra`, tools that return A2UI surfaces as structured content, a Java A2UI builder, actions that round-trip through `@ClewTool` methods, and forms from tool input schemas via `a2ui-schema-form`. Prior art: mocapi `mocapi-apps` (ADRs 0033, 0036), `a2ui-app-spike`, `a2ui-agent`. Wanted on the roadmap; timing undecided (James, 2026-12-18) | — |
| 8 | **stdio transport** ([plan](2026-12-18-clew-m8-stdio.md)) | `clew-stdio`: the MCP 2026-07-28 stdio transport (newline-delimited JSON-RPC on stdin and stdout, logs only on stderr) on the same engine contract as `clew-http`; its own starter; conformance over stdio where the suite supports it | 5, 10 |
| 8a | **Example apps** | An unpublished `examples/` aggregator, built and smoke-tested in CI, each with a README and an `.http` requests file: `http` (tools, prompts, resources, steps, elicitation forms), `tasks` (in-memory, then Redis and JDBC via Docker Compose), `secured` (OAuth2 resource server plus `@PreAuthorize`, Keycloak via Compose) and `stdio`. Added at James's request, 2026-12-19; mocapi's `examples/` is prior art | 18 |
| 9 | **Native and observability** ([plan](2026-12-19-clew-native-observability.md)) | Done. AOT hints (schemas still generated at startup); native images over HTTP and stdio; Micrometer observations and MDC; an Actuator `HealthIndicator` for the task store and an `info` contributor; Spring Boot `AuditApplicationEvent`s for calls and task state changes, with denials as Spring Security's own events; native CI running conformance, a secured smoke app on JDBC and Redis, and the stdio tests against native binaries. The JMH part of this row was delivered in 6b (`clew-benchmarks`, `benchmarks.yml`). Health and audit added for enterprise readiness, James 2026-12-19 | 12, 13 |
| 9b | **Simplification review** | A critical whole-codebase review for overengineering before 0.1.0, the last point where removal is free. A fresh reviewer argues for deletion without reading the rationale ledgers. Every defence must name its attacker, input and trust boundary: keep it if it guards untrusted network input, cut or merge it if it guards against our own code or a misconfiguration that already fails loudly. It also flags one-implementation abstractions and layered mechanisms one would cover. Configuration properties are not bloat: they are startup-only escape hatches and stay, provided each has a sensible default and documented metadata. James, 2026-12-19. Judged for agentic coding: one obvious way to do each thing, explicit over clever, errors that name the exact fix, small focused files, tests as the spec. Measured by lines per feature and public types per module. Output: a ranked cut, simplify or keep list for James to rule on; no edits before his rulings. James, 2026-12-19 | all |
| 9a | **`clew-test`** | Runs after 9b (James, 2026-12-19), so it builds on the trimmed API; its final review is held to 9b's argue-for-deletion bar. A small published test module: a client that runs a tool, prompt or resource through the real binding, validation and replay without HTTP, with scripted elicitation answers and task helpers, so users can unit-test handlers. Added for enterprise readiness, James 2026-12-19 | 7, 8, 9 |
| 10 | **0.1.0, then 1.0** | Docs site with the clew brand kit, README, CHANGELOG (no "coming from mocapi" guide: James, 2026-12-19); startup banner rows for auth and the task store, and a startup warning for tools and prompts with no description (mocapi sweep items 14–15); a docs section on rate limiting with Spring or the gateway (clew adds none); 0.1.0 released via `cutting-oss-release`; 0.1.x releases work out the kinks found in real use; 1.0 follows, with the one-line pointer added to mocapi's README | 18, 19 |

**Brand kit:** done. The square labyrinth mark, lockups and favicon are in `docs/assets/logo/`, and
the docs site already uses them (`mkdocs.yml`).

## After 1.0

Candidates, each added only when users ask for it:

- **More prompt template engines.** Mustache first, as another `ClewPromptTemplates` bean (design §20).
- **More databases for `clew-task-jdbc`.** Each needs a schema file, a new changeset and a
  Testcontainers contract test. `JdbcTaskStore` itself needs no change.
  - **SQL Server:** a case-sensitive binary collation (its defaults ignore case) and `NVARCHAR(MAX)`.
  - **Oracle:** `VARCHAR2`/`CLOB`/`NUMBER(19)`. Oracle stores `''` as NULL, so check that no field
    ever stores an empty string.
  - **CockroachDB and YugabyteDB:** both speak PostgreSQL, so the PostgreSQL schema likely works.
    CockroachDB still needs adding to the changelog's supported-database check, and both need
    testing.
