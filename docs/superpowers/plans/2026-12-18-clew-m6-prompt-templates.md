# Prompt Templates Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A prompt method can render its text from a template, and handler annotations can take
their titles and descriptions from configuration, both with Spring's `${...}` placeholder syntax.

**Architecture:**
- `clew-api` gains two small interfaces: `ClewPromptTemplate` (a compiled template) and
  `ClewPromptTemplates` (compiles text or a classpath resource).
- `clew-spring-boot-autoconfigure` implements them on Spring's `PropertyPlaceholderHelper` and
  registers the result as a replaceable bean, so a Mustache engine can be added after 1.0 without
  an API change.
- Annotation metadata goes through a new engine hook, `AnnotationText`. The scanner backs it with
  the Spring `Environment`, and the engine stays free of Spring.

**Tech Stack:** Java 25, Spring Boot 4.2.1 (Spring Framework 7 `PropertyPlaceholderHelper`,
`Environment`), JUnit 5, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-17-clew-design.md` (§1 goals, §7 handlers) and the
roadmap row for milestone 6 in `docs/superpowers/plans/2026-12-17-clew-roadmap.md`.

## Decisions (James, 2026-12-18)

1. **Own milestone, Spring engine only.** Mustache comes after 1.0, as another
   `ClewPromptTemplates` bean.
2. **Templates see only the values passed to `render`.** They never see the `Environment`, system
   properties or anything else. An argument value is inserted literally: a value containing
   `${...}` is never expanded. Prompt arguments come from the client, so expanding them would let
   a client read configuration.
3. **The syntax** is Spring's:
   - `${name}`;
   - `${name:default}`, where the default may itself be a placeholder;
   - `\${name}` escapes to the literal `${name}`.

   A placeholder whose value is missing (absent or `null`) and that has no default makes `render`
   throw `IllegalArgumentException("Prompt template value 'name' is missing")`. Text that is not
   a well-formed placeholder (an unclosed `${`) is literal.
4. **Annotation placeholders** resolve in these attributes only:
   - `title` and `description` of `@ClewTool`, `@ClewPrompt`, `@ClewResource` and
     `@ClewResourceTemplate`;
   - `description` of `@ClewParam`.

   They do not resolve in names, URIs, URI templates, `inputSchema` or headers: those are a
   handler's identity and routing, and must not change with configuration. They resolve against
   the `Environment` with `resolveRequiredPlaceholders`. An unresolvable one fails startup,
   naming the handler and the attribute.
5. **Values render with `String.valueOf`.** No formatting, no escaping (prompts are plain text).

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- Lean, fast, stable (design §2). Templates are compiled once and rendered per call, with no regex
  or re-parse of the template text per call beyond what `PropertyPlaceholderHelper` does.
- `clew-api` and `clew-model` are the semver contract: every public type has Javadoc.
- `clew-engine` has no Spring dependency, and gains none.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names with `@Nested`
  groups, and no mocks.
- Sonar rules: S6213, S7467, S5778, S1192, S1181, S3077, and at most 7 parameters. Zero SonarCloud
  issues at the gate.
- No coverage aggregation. Each module covers itself, at ≥ 95% of lines.
- CHANGELOG `[Unreleased]` is Added-only, present tense, with no plan vocabulary.
- Never read mocapi or ripcurl source (design §15).

## Review Focus

1. **A prompt argument whose value is `${secret.key}` or `\${x}`** renders literally, exactly as
   sent. Task 1 has `argument_values_are_never_expanded` and
   `argument_values_keep_their_backslashes`.
2. **A template mentioning `${user.home}` or `${JAVA_HOME}`, with no such value given**, throws
   the missing-value error and does not read the system. Task 1 has
   `templates_never_read_the_environment`.
3. **An annotation description with an unresolvable `${...}`** fails startup with clew's message
   naming the handler and attribute, not a bare Spring one. Task 2 has
   `an_unresolvable_description_fails_startup_naming_the_handler`.
4. **A description that legitimately mentions `${HOME}`** can escape it as `\${HOME}` and
   advertises `${HOME}`. Task 2 has `an_escaped_placeholder_is_advertised_literally`.
5. **A template file with non-ASCII text and several lines** renders byte-for-byte, read as UTF-8.
   Task 1 has `a_resource_template_is_read_as_utf8`.

---

### Task 1: The template API and its Spring engine

**Files:**
- Create: `clew-api/src/main/java/org/jwcarman/clew/api/ClewPromptTemplate.java`,
  `ClewPromptTemplates.java`
- Create: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/PlaceholderPromptTemplates.java`
  (package-private)
- Modify: `ClewEngineAutoConfiguration.java`, which registers the bean
- Test: `clew-spring-boot-autoconfigure/src/test/java/.../PlaceholderPromptTemplatesTest.java`,
  plus the bean test in the existing engine auto-configuration test
- Test resources: `prompts/greeting.txt`, holding non-ASCII text over 3 lines

**Interfaces:**
- Produces, in `clew-api`:
  ```java
  public interface ClewPromptTemplate { String render(Map<String, ?> values); }
  public interface ClewPromptTemplates {
    ClewPromptTemplate compile(String text);
    ClewPromptTemplate load(String path); // classpath, from the root, UTF-8
  }
  ```
- A `ClewPromptTemplates` bean with `@ConditionalOnMissingBean`.

- [ ] **Step 1: Write the failing tests** in `PlaceholderPromptTemplatesTest`, using `@Nested`
  groups `Rendering`, `Safety` and `Loading`:
  - `a_placeholder_takes_its_value`:
    `compile("Hello, ${name}!").render(Map.of("name", "Ada"))` is `"Hello, Ada!"`.
  - `a_default_applies_when_the_value_is_absent_or_null`: `${name:friend}` gives `"friend"` for
    an empty map and for a map holding `name → null`.
  - `a_default_may_be_a_placeholder`: `${a:${b}}` with `b=x` gives `"x"`.
  - `an_escaped_placeholder_is_literal`: `\${name}` gives `${name}`.
  - `an_unclosed_placeholder_is_literal`: `"cost ${5"` renders unchanged.
  - `a_missing_value_without_default_fails`: `IllegalArgumentException`, with the message
    `Prompt template value 'name' is missing`.
  - `values_render_with_string_value_of`: `42` gives `"42"`, and an enum gives its name.
  - `argument_values_are_never_expanded`: with `name="${other}"` and `other="boom"`, the result
    holds `${other}`.
  - `argument_values_keep_their_backslashes`: `name="a\\${b}\\c"` renders exactly that text.
  - `templates_never_read_the_environment`: `${user.home}` and `${JAVA_HOME}` with an empty map
    both throw the missing-value error.
  - `a_resource_template_is_read_as_utf8`: `load("prompts/greeting.txt")` renders the expected
    3-line non-ASCII text exactly.
  - `a_missing_resource_fails_naming_the_path`: an `IllegalArgumentException` whose message
    contains `prompts/nope.txt`.
  - `render_is_thread_safe`: 8 threads render one template 1,000 times each with distinct values,
    and every result is correct.
- [ ] **Step 2: Run, and see them fail.** Quote the red run (R3).
- [ ] **Step 3: Implement** the two interfaces, with full Javadoc stating Decisions 2, 3 and 5.
  - `PlaceholderPromptTemplates` builds one `PropertyPlaceholderHelper("${", "}", ":", '\\',
    false)`.
  - The placeholder resolver must stop argument values from being expanded or unescaped. Choose
    the mechanism (for example, re-escaping each value for the helper) and justify it in the
    report.
  - If `PropertyPlaceholderHelper` cannot satisfy both safety tests, stop and report it. Do not
    write your own parser without a ruling.
  - Register `@Bean @ConditionalOnMissingBean ClewPromptTemplates clewPromptTemplates()` in
    `ClewEngineAutoConfiguration`. Add tests that it is present by default, and that a user bean
    wins.
- [ ] **Step 4: Run green.** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`.
- [ ] **Step 5: Commit** as `feat: prompt templates with Spring placeholders`.

### Task 2: Placeholders in annotation metadata

**Files:**
- Create: `clew-engine/src/main/java/org/jwcarman/clew/engine/handler/AnnotationText.java`
- Modify, to apply it to the Decision 4 attributes:
  - `HandlerMethod.of`, for `@ClewParam` descriptions;
  - `ToolSignature.of`, `PromptSignature.of`, `ResourceSignature.of` and
    `ResourceTemplateSignature.of`, each with an overload that takes `AnnotationText`;
  - `CompletionSignature.of`, which passes `AnnotationText` through to `HandlerMethod`.
- Modify: `ClewHandlerScanner`, which gets the `Environment` and passes the resolver; and the
  auto-configuration that builds the scanner.
- Test: `clew-engine/src/test/java/.../handler/AnnotationTextTest.java`, plus a nested group
  `Annotation_placeholders` in the existing scanner or auto-configuration test.

**Interfaces:**
- Produces:
  ```java
  @FunctionalInterface
  public interface AnnotationText {
    AnnotationText VERBATIM = text -> text;
    String resolve(String text);
  }
  ```
  - The existing `of(...)` factories keep their signatures and delegate with `VERBATIM`, so
    current callers and tests are unchanged.
  - `HandlerMethod.of(Method, Class<?>, String, AnnotationText)` is the new overload.
- The scanner's resolver is
  `text -> environment.resolveRequiredPlaceholders(text)`. It wraps
  `IllegalArgumentException` as
  `IllegalStateException("<subject>: its <attribute> has a placeholder that cannot be resolved: <cause message>")`.
  Here `<subject>` is `HandlerMethod.describe`, and `<attribute>` is, for example,
  `@ClewTool description` or `@ClewParam description of parameter 'city'`.

- [ ] **Step 1: Write the failing tests.**
  - **Engine** (`AnnotationTextTest`): `ToolSignature.of(method, type, upperCase)` gives an
    upper-cased title, description and parameter description, but leaves the name unchanged.
    Write one test per signature kind (tool, prompt, resource, resource template, completion
    parameter).
  - **Scanner**, with `clew.test.city=Paris` in the context:
    - `a_tool_description_resolves_from_the_environment`;
    - `a_param_description_resolves`;
    - `prompt_and_resource_titles_resolve`;
    - `names_and_uris_are_not_resolved`: a name of `${x}` fails the existing name validation,
      and a URI containing `${x}` stays literal;
    - `an_unresolvable_description_fails_startup_naming_the_handler`;
    - `an_escaped_placeholder_is_advertised_literally`.
- [ ] **Step 2: Run, and see them fail.** Quote the red run.
- [ ] **Step 3: Implement.** Resolve each attribute once, at startup. Empty stays empty, so the
  `emptyToNull` behaviour is unchanged.
- [ ] **Step 4: Run green.** Run `./mvnw -pl clew-engine,clew-spring-boot-autoconfigure -am verify`.
- [ ] **Step 5: Commit** as `feat: configuration placeholders in handler titles and descriptions`.

### Task 3: Docs and an example

**Files:**
- `README.md` (prompts section)
- `llms.txt`
- `CHANGELOG.md`
- design spec §7: one paragraph on templates and annotation placeholders
- roadmap: link this plan from row 6
- `clew-conformance/.../ConformancePrompts.java`: use a template where a prompt already builds
  text, only if that leaves the conformance output identical

- [ ] **Step 1: README.**
  - A prompt that injects `ClewPromptTemplates`, loads `prompts/greeting.txt` once in its
    constructor, and renders it with its arguments.
  - The syntax table from Decision 3.
  - The safety rule from Decision 2.
  - Annotation placeholders, covering where they apply and where they don't (Decision 4), and the
    `\${` escape.
  - Replacing the engine, by declaring a `ClewPromptTemplates` bean.
- [ ] **Step 2: llms.txt.** The same facts, tersely.
- [ ] **Step 3: CHANGELOG `[Unreleased]` Added.** Cover prompt templates and annotation
  placeholders.
- [ ] **Step 4: Run the conformance check.** If `ConformancePrompts` changed,
  `CLEW_CONFORMANCE_PORT=8091 clew-conformance/run-conformance.sh` exits 0 with its baselines OK.
- [ ] **Step 5: Commit** as `docs: prompt templates`.

### Task 4: Milestone gate

- [ ] `./mvnw -Pci clean verify` in a detached worktree: exit 0, 0 noise lines.
- [ ] `javadoc:javadoc` over the published modules: exit 0.
- [ ] Conformance: exit 0, baselines OK.
- [ ] Per-module JaCoCo from each module's own report: none under 95% of lines.
- [ ] A whole-branch Opus review, then one fix wave and a scoped re-review.
- [ ] Merge to main and push (standing authorization).
- [ ] After CI: SonarCloud `jwcarman_clew` shows 0 open issues.
- [ ] Write `2026-12-18-clew-m6-carryovers.md` if anything is deferred.

## Out of scope for M6

- Mustache or any other engine (after 1.0, as a `ClewPromptTemplates` bean).
- Placeholders in names, URIs, URI templates, `inputSchema` paths and headers (Decision 4).
- Templates producing anything but text: multi-message or role-tagged templates. A prompt method
  can still build `PromptMessage`s itself.
- Localization or locale-specific templates.
