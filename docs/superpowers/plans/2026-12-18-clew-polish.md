# 0.1.0 Polish Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close four small gaps the mocapi sweep found before 0.1.0:
- record fields are marked required;
- server `instructions`;
- `serverInfo` in every response, with the real version;
- tool hints and icons;
- a JMH baseline for the request path, before guards (7a) and observability (M9) add to it.

**Architecture:** The changes are local to the engine's tool, schema and discovery code, the
`clew-api` annotations, and `ClewProperties.Server`. No SPI changes.

**Tech Stack:** Java 25, Spring Boot 4.2.1, victools jsonschema-generator, Jackson 3, JMH.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md` (§5 and §7).
- MCP 2026-07-28: `Tool.annotations`, `icons`, `InitializeResult.instructions` as carried by
  `server/discover`, and the `_meta` `io.modelcontextprotocol/serverInfo` key.
- The sweep that motivates this plan: `docs/superpowers/plans/2026-12-18-mocapi-sweep.md`.

**When:** after tasks hardening merges and the autoconfigure package split; before schemas and
forms; before M7 resumes.

**Prior art:** mocapi may be read, but never copied verbatim:
- `DefaultMethodSchemaGenerator` for the required check;
- ADR-0026 for `serverInfo` in response `_meta`;
- `mocapi.instructions`.

## Decisions (approved by James, 2026-12-18)

1. **Required record fields.** A record component, or a bean property the binding mapper reads,
   is `required` unless it is any of these:
   - an `Optional`;
   - annotated `@Nullable` (JSpecify, Jakarta or Spring);
   - `@JsonProperty(required = false)` explicitly.

   This applies at every depth of input and output schemas, which matches how top-level
   parameters already behave.
2. **Instructions.** `clew.server.instructions` (default none) is sent in `server/discover`.
3. **`serverInfo` everywhere.**
   - Every response (results and errors, plain JSON and SSE) carries
     `_meta["io.modelcontextprotocol/serverInfo"]`.
   - `clew.server.include-server-info` (default true) turns it off.
   - The version comes from `clew.server.version` if set, else Boot's `BuildProperties`
     (`build-info`) if present, else `0.0.0`.
4. **Tool hints.**
   - `@ClewTool` gains `readOnly`, `destructive`, `idempotent` and `openWorld`, typed as an enum
     `Hint { DEFAULT, TRUE, FALSE }`, so that "not stated" stays distinct.
   - Only stated hints are sent. With none stated, `annotations` is omitted.
   - `title` keeps coming from `@ClewTool(title)`.
5. **Icons.**
   - A repeatable `@ClewIcon(src, mimeType, sizes, theme)` is allowed on tool, prompt, resource and
     resource-template methods.
   - `clew.server.icons[n].*` sets the server's icons.
   - A `src` must be an `https:` or `data:` URI; anything else fails startup.

6. **Benchmarks (James, 2026-12-19).**
   - A `clew-benchmarks` module that is never published: it skips deploy, SBOM and publishing
     like `clew-conformance`, and is left out of coverage and the BOM.
   - JMH benchmarks drive `ClewEngine.handle(request, context, sink)` in process, below HTTP, so
     they measure clew rather than Tomcat:
     - `tools_call_no_arguments`: a tool that returns a constant string;
     - `tools_call_record_argument`: a tool taking a nested record, so binding (and 6c's schema
       validation) is on the path;
     - `tools_list_fifty_tools`: listing 50 tools, the path 7a's filtering will add to.
   - Throughput and average time, a few forks, results as JMH JSON.
   - CI: a `benchmarks.yml` workflow runs them on pushes to `main` and by hand, keeps the history
     on a `benchmarks` branch with `benchmark-action/github-action-benchmark` (pinned by SHA),
     and comments plus fails when a benchmark is more than 20% slower than the last run on
     `main`. Shared runners are noisy, so the budget catches large regressions, not drift.
   - The README's Building section says how to run them locally.

   A local end-to-end run on 2026-12-19 (M5 Max, JDK 25.0.5, conformance app over HTTP, `ab`):
   about 10.7k calls/s and 0.09 ms per call from one client, about 36k calls/s from 16 to 64
   clients, no failures. That is the HTTP-level reference point; the JMH numbers are the gate.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names with `@Nested`
  and no mocks.
- Sonar: S6213, S7467, S5778, S1192, S1181, S3077, S1141, at most 7 parameters; zero issues at the
  gate.
- Each module covers itself at ≥95% of lines.
- `clew-api` is the semver contract: new annotation attributes have defaults, so existing code
  compiles unchanged.
- Two mappers: wire types go through the clew wire mapper.
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi source may be read as prior art, never copied verbatim. ripcurl is never opened.

## Review Focus

1. **A record with a nested record, a `List` of records and an `Optional` field, used as a tool
   parameter and as a return type.** Required sets appear at every level; `Optional` and
   `@Nullable` fields are absent from them. Task 1 has `required_applies_at_every_depth`.
2. **A record with a `@JsonIgnore`d or renamed component.** `required` names the wire name and
   never an ignored property. Task 1 has `required_follows_the_binding_mapper`.
3. **A response that switches to SSE after progress.** The final response still carries
   `serverInfo`, and notifications do not. Task 3 has
   `server_info_rides_on_sse_final_responses_only`.
4. **An app with no build-info and no version set.** The version is `0.0.0` and nothing fails;
   with build-info present, its version is used. Task 3 has `version_falls_back_in_order`.
5. **`@ClewIcon(src = "http://…")` or `"javascript:…"`.** Startup fails, naming the handler. Task
   4 has `an_unsafe_icon_src_fails_startup`.

---

### Task 1: Required record fields (Decision 1)

**Files:** `clew-engine/.../tool/ToolSchemaGenerator.java`, via victools
`config.forFields().withRequiredCheck(...)` plus the same for getters if bean properties are
generated; tests in the engine's schema tests.

- [ ] **Step 1: Write the failing tests:**
  - `required_applies_at_every_depth`;
  - `optional_and_nullable_fields_are_not_required`, covering JSpecify, Jakarta and Spring
    `@Nullable`;
  - `json_property_required_false_is_honoured`;
  - `required_follows_the_binding_mapper`;
  - `output_schemas_mark_required_fields`.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and see it pass. Also run the
  conformance suite, since output schemas are validated against results.
- [ ] **Step 5:** Commit as `fix(schema): record fields are required unless optional or nullable`.

### Task 2: Server instructions (Decision 2)

**Files:** `ClewProperties.Server` (`instructions`), the autoconfigure wiring, and
`DiscoverHandler`; tests.

- [ ] Tests: `instructions_are_sent_in_discover` and `no_instructions_by_default`. Then
  implement, run verify, and commit as `feat: server instructions`.

### Task 3: `serverInfo` on every response (Decision 3)

**Files:**
- `ClewProperties.Server`: `includeServerInfo` (default true).
- The version resolution in autoconfigure: an `ObjectProvider<BuildProperties>`.
- The engine's response path: the one place final responses are built. Add `_meta` there,
  merging with any existing `_meta`, never replacing it.
- `ClewHttpController`/`HttpResponseSink` and the stdio sink, if stdio has merged by then,
  inherit it from the engine.

- [ ] Tests:
  - `every_result_carries_server_info`;
  - `errors_carry_server_info`;
  - `server_info_rides_on_sse_final_responses_only`;
  - `include_server_info_false_omits_it`;
  - `version_falls_back_in_order`;
  - `existing_result_meta_is_kept`.
- [ ] Implement, run verify and conformance, and commit as
  `feat: serverInfo on every response, versioned from build-info`.

### Task 4: Tool hints and icons (Decisions 4–5)

**Files:**
- In `clew-api`: `Hint`, `ClewIcon` and `ClewIcons` (the container for repeats), plus the
  `ClewTool` attributes.
- In the engine: the descriptor builders for tools, prompts, resources and templates; the
  startup validation of icon `src`.
- `ClewProperties.Server.icons`.
- Tests.

- [ ] Tests:
  - `stated_hints_are_sent`;
  - `no_hints_omits_annotations`;
  - `icons_are_sent_on_every_primitive`;
  - `server_icons_are_sent_in_discover`;
  - `an_unsafe_icon_src_fails_startup`;
  - `data_and_https_icons_are_accepted`.
- [ ] Implement, run verify, and commit as `feat: tool hints and icons`.

### Task 5: Benchmarks (Decision 6)

**Files:**
- `clew-benchmarks/pom.xml` (JMH core and its annotation processor; deploy, publishing, SBOM and
  coverage off), its `<module>` in the root pom after `clew-conformance`.
- `clew-benchmarks/src/main/java/org/jwcarman/clew/benchmarks/`: `ToolCallBenchmark`,
  `ToolListBenchmark`, and the fixture tools they register.
- `.github/workflows/benchmarks.yml`.

- [ ] Write the benchmarks; each `@Setup` asserts its first call returns a result (not an error),
  so a broken fixture fails the run instead of timing an error path.
- [ ] Run them locally with short settings (`-f 1 -wi 1 -i 2`) and record the numbers in the
  task report.
- [ ] Add the workflow (permissions least-privilege; `contents: write` only where it pushes the
  `benchmarks` branch; actions pinned by SHA). It must not run on pull requests from forks.
- [ ] `./mvnw -Pci verify` stays green and does not run the benchmarks.
- [ ] Commit as `build: JMH benchmarks of the request path`.

### Task 6: Docs and gate

- [ ] README, llms.txt, CHANGELOG (Added only) and design §7: required fields, instructions,
  `serverInfo`, hints and icons; README Building: running the benchmarks. Commit as
  `docs: 0.1.0 polish`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree;
  - javadoc;
  - conformance on port 8091;
  - coverage ≥95%;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - Sonar showing 0 issues on a draft PR before the merge, then merge and push.
