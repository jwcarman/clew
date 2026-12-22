# Per-handler contexts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace `ClewContext` with per-handler context types so each handler kind holds only what works for its request.

**Architecture:** Two shared bases (`ClewRequestContext`, `ClewInteractiveContext`) and four leaf types in `clew-api`; the engine's handler machinery checks that a handler declares its own kind's type and passes the one `HandlerContext` (which implements all four) as that type; autoconfigure's AOT processor, every test, example and guide follow.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Jackson 3, JUnit 5 + AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-21-clew-handler-contexts-design.md`. Read it first.

**Branch:** `skills` (worktree `/Users/jcarman/IdeaProjects/clew-skills`), on top of the 0.3.0 Skills work.

## Global Constraints

- Types, packages and members exactly as the spec's Design block: `org.jwcarman.clew.api.ClewRequestContext`, `ClewInteractiveContext`, `ClewToolContext`, `ClewPromptContext`, `ClewResourceContext`, `ClewCompletionContext`. `step` (4 overloads) and `elicit` (2 overloads) keep `ClewContext`'s signatures and javadoc verbatim apart from the type name.
- `ClewContext` is deleted; no alias, no `@Deprecated`. After the change `git grep -n ClewContext -- ':!CHANGELOG.md' ':!docs/superpowers'` finds nothing (released CHANGELOG sections keep their text).
- Handler kind → type: `@ClewTool` (task tools included) → `ClewToolContext`; `@ClewPrompt` → `ClewPromptContext`; `@ClewResource`, `@ClewResourceTemplate` → `ClewResourceContext`; `@ClewCompletion` → `ClewCompletionContext`.
- Any other context type on a handler (another kind's leaf, `ClewRequestContext`, `ClewInteractiveContext`) fails startup with `IllegalStateException`: `<handler>: parameter <n> is a <Declared>; a <kind> takes a <Expected>` where kind is `tool`, `prompt`, `resource` or `completion`.
- Existing placement rules carry over to the new types unchanged (not an argument, no `@ClewParam`, not wrapped or subtyped, exempt from `@Schema` descriptions, no JSON binding in AOT).
- No behaviour change at run time. Every existing test keeps its assertions; only parameter types change.
- House rules: no warning suppressions, no star imports, no fully qualified names, snake_case `@Nested` JUnit names, no mocks, Awaitility not sleeps, never catch `Error`/`Throwable`. Never install a branch build into `~/.m2` (use `-am`). Ports 8093–8095 or 8098 only.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`, explicit paths.

## Review Focus

- A handler declaring a base type (`ClewInteractiveContext`) is refused, not silently accepted.
- A task tool's context (run later, possibly on another node) is still a `ClewToolContext` with the same identity snapshot.
- A completion handler that used `ctx.elicit` or `ctx.progress` no longer compiles; none remain in tests or examples.
- The AOT processor's "no binding for the context" rule recognises all four leaf types (else a native image registers a binding for a context type).
- Error messages name the expected type exactly as in Global Constraints.

---

### Task 1: API types and engine

**Files:** Create the six interfaces in `clew-api/src/main/java/org/jwcarman/clew/api/`; delete `ClewContext.java`. Modify `clew-engine` handler machinery (`HandlerParameter`, `HandlerMethod`, `HandlerInvoker`, `Invocation`, `ArgumentResolver`, `Descriptions`), `internal/HandlerContext`, and the handler kinds (`tool/ToolHandlers`, `task/TaskWork`, `prompt/PromptHandlers`, `resource/*`, `completion/*`). Update every `clew-api` and `clew-engine` source and test that names `ClewContext` (annotation javadoc in `ClewTool`, `ClewPrompt`, `ClewResource`, `ClewResourceTemplate`, `ClewCompletion`, `ClewTask`, `ElicitForm`, `ClewIdentity`).

**Interfaces:**
- Produces: the six types; `HandlerContext implements ClewToolContext, ClewPromptContext, ClewResourceContext, ClewCompletionContext`; the startup check and message above.

- [ ] Write failing engine tests: per kind, a handler declaring its own type is invoked with the context; one declaring another kind's leaf, `ClewRequestContext` or `ClewInteractiveContext` fails with the exact message; wrapped/subtyped new types still fail as today.
- [ ] Add the interfaces, delete `ClewContext`, make the engine compile and pass.
- [ ] `./mvnw -q -pl clew-api,clew-model,clew-engine -am -Pci verify` exits 0.
- [ ] Commit `feat(api)!: per-handler context types replace ClewContext`.

### Task 2: Autoconfigure, conformance, test apps and examples

**Files:** `clew-spring-boot-autoconfigure` (`ClewHandlerAotProcessor` and its test, `ClewProperties` javadoc, any test handler), `clew-http`, `clew-conformance`, `clew-native-smoke`, `clew-stdio-it`, `clew-task-multinode`, `examples/**` (everything-core, http, observability, secured, stdio, tasks, skills, apps).

**Interfaces:**
- Consumes: Task 1's types.

- [ ] AOT processor: a parameter whose type is any of the four leaf types gets no binding; test it for each.
- [ ] Change every handler parameter to its kind's type.
- [ ] `./mvnw -q -B -Pci verify` (whole reactor) exits 0.
- [ ] `./native-acceptance.sh --leg everything --leg conformance` with `CLEW_EVERYTHING_PORT=8098 CLEW_CONFORMANCE_PORT=8093` passes on the Mac.
- [ ] Commit `refactor: handlers take their own context type`.

### Task 3: Docs

**Files:** every guide and reference page naming `ClewContext` (`docs/**`, 26 pages), `README.md`, `llms.txt`, `CHANGELOG.md` `[Unreleased]`.

- [ ] Replace `ClewContext` with the handler's own type in prose and code samples; `docs/guides/tools.md` (or the page that introduces the context) gets a short table of handler kind → type → methods.
- [ ] `docs/guides/completion.md`: drop the "elicit throws" sentence; say the completion context has the caller's identity only.
- [ ] CHANGELOG: `### Breaking changes` at the top of `[Unreleased]` with one entry (replacement and mapping); update `[Unreleased]` Added entries that name `ClewContext`. Released sections untouched.
- [ ] `uv run --no-project --with mkdocs-material==<version in .github/workflows/docs.yml> mkdocs build --strict -d <scratchpad>/site` gives 0 warnings; the `git grep` in Global Constraints finds nothing.
- [ ] Commit `docs: per-handler context types`.

## Gate

Whole-reactor `-Pci verify`; native all five legs on hodor and the Mac; conformance (`CLEW_CONFORMANCE_PORT=8093 clew-conformance/run-conformance.sh`); Sonar zero on PR #16; mutation scoped to the changed engine handler classes; one final review of the refactor range.
