# 0.1.0 Polish Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close four small gaps the mocapi sweep found before 0.1.0:
- record fields are marked required;
- server `instructions`;
- `serverInfo` in every response, with the real version;
- tool hints and icons.

**Architecture:** The changes are local to the engine's tool, schema and discovery code, the
`clew-api` annotations, and `ClewProperties.Server`. No SPI changes.

**Tech Stack:** Java 25, Spring Boot 4.2.1, victools jsonschema-generator, Jackson 3.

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

### Task 5: Docs and gate

- [ ] README, llms.txt, CHANGELOG (Added only) and design §7: required fields, instructions,
  `serverInfo`, hints and icons. Commit as `docs: 0.1.0 polish`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree;
  - javadoc;
  - conformance on port 8091;
  - coverage ≥95%;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - merge, push, and Sonar showing 0 issues.
