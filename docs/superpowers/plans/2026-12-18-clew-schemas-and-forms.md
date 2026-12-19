# Schemas and Forms Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** What clew advertises, it enforces:
- tool schemas carry constraints stated in Java, through Jakarta or Swagger annotations;
- every tool call is validated against the schema the client sees;
- elicitation forms get titles, descriptions, defaults, formats, bounds and choices built at
  runtime.

**Architecture:**
- **Schema generation.** `ToolSchemaGenerator` gains the victools Jakarta module, and the Swagger
  module when Swagger annotations are on the classpath, for schema keywords only. No Bean
  Validation provider runs.
- **Input validation.** One compiled JSON Schema validator per tool is built at startup from the
  advertised input schema, whether generated or hand-written. Each call's `arguments` is checked
  before binding, and a failure becomes an `isError` tool result listing the violations.
- **Output validation.** It is opt-in, for tests.
- **Elicitation.** `ElicitationShape` reads the same annotations for form metadata, and
  `ClewContext.elicit` gains an overload taking `ElicitOptions` for choices and defaults built at
  runtime.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Jackson 3, victools jsonschema-generator with its
jakarta-validation and swagger-2 modules, and networknt json-schema-validator 3.x (Jackson 3), confirmed in Task 1.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §7 (the tool parameter model) and §8
  (elicitation).
- MCP 2026-07-28:
  - tool input validation errors are tool execution errors (`isError`) so the model can correct
    itself;
  - the elicitation `requestedSchema` primitives: string with `title`, `description`,
    `minLength`, `maxLength`, `format` (email, uri, date, date-time) and `default`;
    number/integer with `minimum`, `maximum` and `default`; boolean with `default`; single-select
    enum (`enum`, or titled `oneOf` with `const` and `title`); multi-select array.
- The sweep: `docs/superpowers/plans/2026-12-18-mocapi-sweep.md`.

**When:** after 0.1.0 polish; before M7 resumes.

**Prior art:** mocapi may be read, but never copied verbatim:
- `RequestedSchemaBuilder` and ADR-0015 for the form vocabulary;
- mocapi's input validation and its opt-in output check;
- its victools Jakarta and Swagger module setup.

## Decisions (approved by James, 2026-12-18)

1. **Annotations are schema metadata only.**
   - Jakarta constraints map to keywords: `@NotNull`, `@NotBlank`, `@Size`, `@Min`, `@Max`,
     `@DecimalMin`, `@DecimalMax`, `@Pattern`, `@Email`, `@Positive` and so on.
   - Swagger `@Schema` maps the same way: description, title, example, minimum, maximum,
     pattern, allowable values, defaults.
   - Both modules are used only when their annotation jars are on the classpath (optional
     dependencies of `clew-engine`).
   - No Bean Validation provider runs, and none is required. Enforcement is Decision 2.
2. **Input validation for every tool, on by default.**
   - The validator is compiled once per tool at startup. A schema the validator rejects fails
     startup, naming the tool.
   - A failing call returns `isError: true` with one text item listing each violation (JSON
     pointer plus message, at most 20 shown, each cut to 200 characters with client text made
     log-safe). It does not throw -32602, and the tool never runs.
   - `clew.tools.validate-input` (default true) turns it off.
   - Header-mirrored arguments are still checked first (-32020).
3. **Output validation is opt-in.** With `clew.tools.validate-output=true`, a tool whose
   structured result violates its output schema becomes `isError` with "Tool result does not
   match its output schema", and a WARN log naming the tool. It is meant for tests and CI.
4. **Elicitation metadata.**
   - Record components take `@ClewParam(title, description)`; `title` is a new attribute.
   - Jakarta and Swagger annotations add bounds and formats: `@Email` becomes `format: email`,
     `@Size` becomes `minLength`/`maxLength`, `@Min`/`@Max` become `minimum`/`maximum`.
   - The format of `java.net.URI` and `java.time` types is inferred: `LocalDate` is `date` and
     `OffsetDateTime`/`Instant` are `date-time`. These types join the allowed component types.
   - The accepted answer is validated against the same `requestedSchema` before it is read into
     the record. A violation is a protocol error, as today.
5. **Defaults and choices built at runtime.**
   - `ElicitOptions` is a new immutable type in `clew-api`, built as
     `ElicitOptions.create().defaultValue("count", 3).choices("city", List.of(Choice.of("cle",
     "Cleveland"), …))`.
   - It is passed to new overloads, `ctx.elicit(name, message, type, options)` and
     `elicitOrThrow(...)`.
   - Choices apply only to `String` components (single-select) and to `List<String>` or
     `Set<String>` (multi-select). Titled choices use `oneOf` with `const` and `title`.
   - An answer outside the choices is rejected like any other schema violation.
   - Static defaults come from Swagger `@Schema(defaultValue)`.
   - Options are not part of the elicit's identity: changing them between rounds is fine, since
     journaled answers stand.
6. **The validator library is networknt `json-schema-validator` 3.x.** Its 3.x line targets
   Java 17+ and Jackson 3 (`tools.jackson`), and it validates Jackson trees directly. Task 1
   confirms these criteria before adopting it:
   - JSON Schema 2020-12 conformance;
   - works on Jackson 3 trees, or converts from them cheaply;
   - Apache-compatible licence;
   - small transitive footprint;
   - no network resolution of `$ref` (remote refs disabled);
   - native-image friendly;
   - maintained.

   If it fails one, fall back to json-sKema or Justify and record why. The choice and its
   reasons are recorded in the design.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- Lean, fast, stable: validation adds no reflection per call, and validators are compiled once.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names with `@Nested`
  and no mocks.
- Sonar: S6213, S7467, S5778, S1192, S1181, S3077, S1141, at most 7 parameters; zero issues at the
  gate.
- Each module covers itself at ≥95% of lines.
- `clew-api` changes are additive.
- Two mappers: arguments are validated as the wire tree, and the application mapper still binds.
- Client text in messages and logs goes through `LogSafe`.
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi source may be read as prior art, never copied verbatim. ripcurl is never opened.
- Native-image concerns are logged as M9 carry-overs.

## Review Focus

1. **A hand-written `inputSchema` with `pattern`, `enum` and `maximum`, and a call violating all
   three.** One `isError` result lists all three violations, and the tool never runs. Task 3 has
   `every_violation_is_listed_and_the_tool_never_runs`.
2. **A schema with a remote `$ref` (`https://evil.example/s.json`).** Startup fails or the ref
   is refused; nothing is ever fetched. Task 3 has `remote_refs_are_never_fetched`.
3. **A 4 MiB argument with a catastrophic `pattern` such as `(a+)+$`.** Validation finishes in
   bounded time, or the regex engine is one that cannot backtrack catastrophically. Task 1 has
   `a_hostile_pattern_cannot_hang_validation` as a selection criterion.
4. **An elicitation answer of `"Cleveland"` when the choices' `const` values are `cle` and
   `cin`.** It is rejected, the handler never sees it, and the client gets the same error as any
   other bad answer. Task 5 has `answers_outside_the_choices_are_rejected`.
5. **A record component with `@Size(max = 10)` used both as a tool parameter and as an elicit
   field.** Both schemas say `maxLength: 10`, and both paths enforce it. Task 4 has
   `one_annotation_drives_tool_and_form_schemas`.

---

### Task 1: Choose the validator (Decision 6)

- [ ] Write a short spike in the scratchpad that runs these checks against networknt 3.x (the
  latest 3.x release), and against a fallback only if it fails one:
  - the 2020-12 keywords clew emits (`$defs`, `$ref`, `oneOf`, `const`, `format`, `pattern`,
    `minimum`, `maxLength`, `required`, `additionalProperties`);
  - remote refs refused;
  - a hostile pattern;
  - footprint (`dependency:tree`);
  - licence;
  - native hints known.
- [ ] Record the choice and its reasons in design §7. Add the dependency, version-managed in the
  root pom.
- [ ] Commit as `docs(design): JSON Schema validator choice`. The spike is never committed.

### Task 2: Jakarta and Swagger keywords in tool schemas (Decision 1)

**Files:**
- `clew-engine/pom.xml`: the victools `jsonschema-module-jakarta-validation` and
  `jsonschema-module-swagger-2` as dependencies, with the annotation jars optional.
- `ToolSchemaGenerator`: modules registered only when their annotation classes load.
- Tests.

- [ ] Tests:
  - `jakarta_constraints_become_keywords`, one per mapped annotation;
  - `swagger_schema_annotations_become_keywords`;
  - `without_the_annotation_jars_nothing_changes`, run in a separate surefire execution with
    the jars excluded, like the autoconfigure no-web run;
  - `annotations_on_record_components_and_methods_both_count`.
- [ ] Implement, run verify, and commit as `feat(schema): Jakarta and Swagger annotations shape
  tool schemas`.

### Task 3: Input and output validation (Decisions 2–3)

**Files:**
- In the engine:
  - `ToolInputValidator`, package-private, compiled per tool at registration;
  - the `ToolHandlers.call` path, which validates after the header check and before binding;
  - output validation in `ToolResultMapper` behind the flag.
- `ClewProperties.Tools`: `validateInput` (default true) and `validateOutput` (default false).
- Tests.

- [ ] Tests:
  - `every_violation_is_listed_and_the_tool_never_runs`;
  - `violations_are_capped_and_log_safe`;
  - `remote_refs_are_never_fetched`;
  - `an_invalid_schema_fails_startup_naming_the_tool`;
  - `validate_input_false_skips_validation`;
  - `generated_schemas_accept_what_the_binding_mapper_accepts`: round-trip a corpus of valid
    arguments for every type the parameter model supports, so validation never rejects a call
    that binding would take;
  - `output_validation_flags_a_mismatched_result`;
  - `output_validation_is_off_by_default`.
- [ ] Implement, run verify and conformance (the suite calls tools with valid and invalid
  arguments), and commit as `feat(tools): validate arguments against the advertised schema`.

### Task 4: Form metadata for elicitation (Decision 4)

**Files:**
- `ClewParam.title`.
- `ElicitationShape`, which reads title, description, Jakarta, Swagger and `java.time`/`URI`
  formats into `requestedSchema`, and validates the answer with the Task 3 validator.
- Tests.

- [ ] Tests:
  - `titles_and_descriptions_reach_the_form`;
  - `bounds_and_formats_reach_the_form`;
  - `dates_and_uris_are_allowed_and_formatted`;
  - `one_annotation_drives_tool_and_form_schemas`;
  - `an_answer_violating_a_bound_is_rejected`.
- [ ] Implement, run verify, and commit as `feat(elicit): form titles, descriptions, bounds and
  formats`.

### Task 5: Defaults and choices built at runtime (Decision 5)

**Files:**
- In `clew-api`: `ElicitOptions`, `Choice`, and the new `ClewContext` overloads.
- In the engine: the replay engine's elicit path, and the shape merged with the options per
  call.
- Tests.

- [ ] Tests:
  - `choices_become_one_of_with_titles`;
  - `multi_select_choices_become_an_array_of_any_of`;
  - `answers_outside_the_choices_are_rejected`;
  - `defaults_are_sent`;
  - `choices_on_a_non_string_component_fail_fast`;
  - `options_may_change_between_rounds`;
  - `the_existing_overloads_are_unchanged`.
- [ ] Implement, run verify, and commit as `feat(elicit): runtime defaults and choices`.

### Task 6: Docs and gate

- [ ] README: a "Schemas" section (annotations, validation, flags) and a "Forms" section with an
  example using `ElicitOptions`. Also llms.txt, the CHANGELOG (Added only), design §7–8, and the
  M9 carry-overs (the validator's native hints, and the optional modules under AOT). Commit as
  `docs: schemas and forms`.
- [ ] Gate:
  - `./mvnw -Pci clean verify` in a detached worktree;
  - javadoc;
  - conformance on port 8091;
  - coverage ≥95%;
  - a whole-branch review on Opus, one fix wave, and a re-review;
  - merge, push, and Sonar showing 0 issues.
