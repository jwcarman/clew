# clew-everything Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development
> (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use
> checkbox (`- [ ]`) syntax for tracking.

**Goal:** a showcase MCP server that someone can try with one `docker run` line, with no JDK or
Maven: clew as a native image, over stdio (launched by an MCP client) or over Streamable HTTP.

**Architecture:** three unpublished Maven modules under `examples/everything/`:
- `everything-core`: the handlers, transport-agnostic;
- `everything-stdio`: a stdio app;
- `everything-http`: a Streamable HTTP app.

Each app is a native image, because the transport is fixed when the image is built. After each
GitHub release, a workflow builds both apps natively for linux/amd64 and linux/arm64 (four native
builds) and pushes two multi-arch images to ghcr.io. It never blocks the Maven release.

**Tech Stack:** Java 25, Spring Boot 4.2, clew's two starters, GraalVM Liberica NIK 25 through
`native-maven-plugin`, Spring Boot's `build-image` goal with Paketo buildpacks, GitHub Actions,
`docker buildx imagetools` and `actions/attest-build-provenance`.

**Spec:** roadmap row 10a in `docs/superpowers/plans/2026-12-17-clew-roadmap.md` (James,
2026-12-19), and the decisions below.

**When:** after 0.1.0 ships, since the images are published per release, and after 9b. 9b may rename
or remove API this plan names. Re-check every API name here against main before Task 1.

## Decisions for James (recommended answers; edit before execution)

| # | Question | Recommendation |
|---|---|---|
| D1 | Module layout | Three modules (core, stdio, http). The transport is fixed at image build time, so two apps share one handler module. |
| D2 | The roadmap's "tool hidden by method security" | **Leave it out.** Over stdio and in an unauthenticated container, every caller is `ClewIdentity.ANONYMOUS`, so a hidden tool is simply never seen, and there's nothing to demonstrate. The docs page points to `examples/secured`, which shows it with a real identity provider. |
| D3 | Distribution | **Containers only** (James, 2026-12-19). No downloadable binaries; they can be added later from the same `everything` acceptance leg if anyone asks. Docker covers macOS (Apple silicon and Intel), Windows and Linux. Runners: `ubuntu-24.04` and `ubuntu-24.04-arm`. |
| D4 | Images | Two images, both native, each for linux/amd64 and linux/arm64 (James, 2026-12-19; no JVM variants): `ghcr.io/jwcarman/clew-everything` (HTTP, port 8080) and `ghcr.io/jwcarman/clew-everything-stdio` (run with `docker run -i --rm`). Tags `<version>` and `latest`. Built the way most Spring users build theirs (James, 2026-12-20): `./mvnw -Pnative spring-boot:build-image`, Paketo buildpacks (Liberica NIK inside the builder) on Paketo's tiny run image, which runs as a non-root user. No Dockerfiles. Provenance from GitHub artifact attestations; no cosign keys. |
| D5 | JVM vs native | No JVM images. The docs show a JVM-vs-native table (startup time, memory) measured by `native-acceptance.sh`, which already builds both (James, 2026-12-19). |
| D6 | Theme and names | A small labyrinth domain to match the brand (Ariadne's thread). The tool names are in Task 1. Rename freely; the names are the only thing a user types. |
| D7 | Task store | In-memory. Tasks show progress, cancel and steps, but don't survive a restart. The docs say so and point to `examples/tasks` for durable stores. |

## Global Constraints

- Nothing deprecated: no sampling, no roots, no logging capability.
- `examples/everything/**` isn't published: `maven.deploy.skip` and `skipPitest`, as the other
  examples do.
- Zero configuration: the binary and the container start with no environment, no file and no
  secret. The replay key is ephemeral by default; don't set one.
- The handler source is the most-read code in the repo. Every handler stays under about 30 lines,
  shows one feature, and carries a one-line Javadoc naming that feature. Nothing clever.
- The release workflow runs on `release: published` and `workflow_dispatch` only. It never gates
  the Maven publish, and a failure in it never fails the release.
- Pin actions by SHA, as the repo's other workflows do. Use `GITHUB_TOKEN` with the least
  permissions each job needs.
- Follow the repo rules: no suppressions, no star imports, no FQNs, no mocks, snake_case `@Nested`
  JUnit names, and the license header.

## Review Focus

1. **A client config adds `-t` or leaves out `-i`.** With `-t` the terminal mangles the protocol;
   without `-i` stdin is closed and the server exits at once. The docs snippets must be exact and
   say why (Task 5); the stdio IT runs the image exactly as the snippet does (Task 4).
2. **A client launches the stdio image and then closes stdin or stops it.** The server must
   exit promptly, leaving nothing behind and no task half-written: within
   `clew.stdio.shutdown-grace` on end of input, and at once on SIGTERM (Task 3's native leg).
3. **Someone runs the container with no environment, or runs two at once.** Each starts on 8080,
   needs no key, and keeps its own in-memory tasks. A `tasks/get` for an unknown or lost id gets
   a clean error, not a 500 (Task 1).
4. **Someone pulls on an Apple-silicon Mac or an arm64 server.** The multi-arch manifest must
   serve the arm64 image, not run amd64 under emulation. Task 4 checks the manifest lists both
   platforms.
5. **A client sends a call that fails validation, such as a negative step count.** The client
   gets a tool error naming the constraint, not a protocol error (Task 1).

---

### Task 1: everything-core handlers and the HTTP app on the JVM

**Files:**
- Create: `examples/everything/pom.xml` (aggregator; parent `clew-examples`; register it in
  `examples/pom.xml`).
- Create: `examples/everything/everything-core/pom.xml` (depends on `clew-api` only, plus
  `jakarta.validation-api`).
- Create: `everything-core/src/main/java/org/jwcarman/clew/examples/everything/`:
  - `LabyrinthTools.java`
  - `ExpeditionTools.java`
  - `LabyrinthResources.java`
  - `LabyrinthPrompts.java`
  - `LabyrinthCompletions.java`
  - `Labyrinth.java` (the fixed in-code data)
- Create: `examples/everything/everything-http/pom.xml` and
  `everything-http/src/main/java/org/jwcarman/clew/examples/everything/http/EverythingHttpApp.java`.
- Test: `everything-http/src/test/java/org/jwcarman/clew/examples/everything/http/EverythingHttpTest.java`,
  using `example-test-support`'s `McpTestClient`.

**Interfaces:**
- Produces: the component classes above, scanned from package
  `org.jwcarman.clew.examples.everything`. Both apps add that package to
  `@SpringBootApplication(scanBasePackages = …)`.

The handler set. Each row is one handler and shows the feature named in its last column:

| Kind | Name | Shows |
|---|---|---|
| tool | `measure_thread` | typed arguments and a generated input schema; `@Positive`/`@Max(100)` validation |
| tool | `describe_room` | structured output (a record) with a generated output schema; `readOnly = Hint.TRUE` |
| tool | `show_map` | mixed content: text plus an image (a PNG under 4 KB held in `src/main/resources`) |
| tool | `pull_the_thread` | a tool error (`ToolError`) the model can read and act on |
| tool | `walk_the_labyrinth` | `@ClewTask`: `ctx.step` per corridor, `ctx.progress` per step, cancellable, 1 to 20 corridors |
| tool | `plan_expedition` | elicitation: `ctx.elicit` with a record form, `@ClewParam` titles and `jakarta.validation` limits |
| resource | `labyrinth://map` | a static resource |
| resource template | `labyrinth://rooms/{room}` | a template, with completion on `room` |
| prompt | `escape_plan` | prompt arguments, one completed (`room`), one with a default |

- [ ] **Step 1: write the failing test `EverythingHttpTest`,** with one `@Nested` class per row
  above. Each test calls the handler through `McpTestClient` and asserts the feature:
  - `tools_list_names_all_six_tools_with_input_schemas`;
  - `measure_thread_rejects_zero_with_a_tool_error_naming_the_limit` (Review Focus 5);
  - `describe_room_returns_structured_content_matching_its_output_schema`;
  - `show_map_returns_text_and_an_image`;
  - `pull_the_thread_returns_is_error_with_its_message`;
  - `walk_the_labyrinth_returns_a_task_that_completes_with_one_step_per_corridor`;
  - `walk_the_labyrinth_can_be_cancelled`;
  - `an_unknown_task_id_gets_a_clean_error` (Review Focus 3);
  - `plan_expedition_asks_with_a_form_then_answers_on_retry`;
  - `the_room_template_completes_room_names_by_prefix`;
  - `escape_plan_renders_with_and_without_its_default`.
- [ ] **Step 2:** run it with `./mvnw -pl examples/everything/everything-http -am verify`. Expected:
  it fails, because the handlers don't exist.
- [ ] **Step 3:** implement `Labyrinth.java`, a record catalogue of 8 rooms with ids, names and
  exits, then the five handler classes, one feature per method. Implement `EverythingHttpApp`
  with `clew.server.name=clew-everything`, `clew.server.title=clew everything`, and
  `clew.server.instructions` set to one sentence telling a model what the server demonstrates.
- [ ] **Step 4:** run the same command. Expected: it passes.
- [ ] **Step 5:** commit as `feat(everything): handlers and the HTTP app`.

### Task 2: the stdio app on the JVM

**Files:**
- Create: `examples/everything/everything-stdio/pom.xml` (depends on everything-core and the
  stdio starter).
- Create: `.../everything/stdio/EverythingStdioApp.java`.
- Test: `everything-stdio/src/test/java/.../EverythingStdioIT.java`, launching the jar with
  `example-test-support`'s `StdioServer`.

**Interfaces:**
- Consumes: everything-core's handlers from Task 1.

- [ ] **Step 1:** write the failing tests:
  - `lists_the_same_six_tools_as_http`;
  - `walks_the_labyrinth_as_a_task`;
  - `stdout_carries_only_protocol_messages`;
  - `exits_zero_within_the_shutdown_grace_when_stdin_closes` (Review Focus 2).
- [ ] **Step 2:** run them with `./mvnw -pl examples/everything/everything-stdio -am verify`.
  Expected: they fail.
- [ ] **Step 3:** implement `EverythingStdioApp`, which needs no web dependency.
- [ ] **Step 4:** run the same command. Expected: they pass.
- [ ] **Step 5:** commit as `feat(everything): the stdio app`.

### Task 3: native images, and an acceptance leg

**Files:**
- Modify: both app poms. Add a `native` profile like `clew-native-smoke`'s, producing
  `target/clew-everything-stdio` and `target/clew-everything-http`.
- Modify: `native-acceptance.sh`. Add an `everything` leg that builds both images and runs Task 1's
  and Task 2's scenarios against the binaries. That means `EverythingHttpTest` gets a
  `clew.everything.http.binary` system property seam, as `NativeSmokeIT` has, and
  `EverythingStdioIT` gets a `clew.everything.stdio.binary` seam.
- Modify: `.github/workflows/native.yml`. Add the `everything` leg to the weekly run.

- [ ] **Step 1:** add the seams. With the property set, a test launches the binary instead of
  the JVM app. Prove it by running the stdio IT against the JVM jar path through the seam.
- [ ] **Step 2:** add the native profiles. Then run `./native-acceptance.sh --leg everything` on
  the Mac. Expected: PASS, with the test count equal to the JVM count.
- [ ] **Step 3:** add a test, `exits_promptly_on_sigterm`, to the binary run: start the stdio
  binary, send SIGTERM, and require the process to exit within 2 s (Review Focus 2).
- [ ] **Step 4:** measure JVM against native in the `everything` leg: startup to the first
  response (stdio: time from launch to the `server/discover` reply; HTTP: launch to the first 200)
  and peak RSS, three runs each, median reported. Add the four numbers per app to the script's
  summary table.
- [ ] **Step 5:** run `./native-acceptance.sh --leg everything --host hodor`. Expected: PASS, and
  the summary shows the JVM and native numbers.
- [ ] **Step 6:** commit as `build(everything): native images, an acceptance leg and JVM-vs-native numbers`.

### Task 4: the release workflow

**Files:**
- Create: `.github/workflows/everything.yml`.
- Modify: `examples/everything/everything-http/pom.xml` and
  `examples/everything/everything-stdio/pom.xml`: `spring-boot-maven-plugin`'s `image` settings
  (name, and `BP_NATIVE_IMAGE` through the native profile) so `spring-boot:build-image` builds the
  native image. No Dockerfiles (D4). Any property a `@Conditional` reads goes in the AOT step's
  JVM arguments, since native images fix conditions at build time.

**Interfaces:**
- Images `ghcr.io/jwcarman/clew-everything` and `ghcr.io/jwcarman/clew-everything-stdio`, tags
  `<version>` and `latest`, platforms linux/amd64 and linux/arm64.

- [ ] **Step 1:** write the workflow:
  - triggers: `release: published`, and `workflow_dispatch` with a `dry-run` boolean input that
    builds and tests everything and pushes nothing;
  - a matrix job per D3 runner tests both apps with
    `./native-acceptance.sh --no-mise --leg everything`, then builds the two per-arch images with
    `./mvnw -Pnative spring-boot:build-image` (`build-image` builds for the runner's own
    architecture) and pushes them;
  - a final job joins each image's two architectures with `docker buildx imagetools create` and
    attests both with `actions/attest-build-provenance`;
  - permissions: `contents: read`, `packages: write`, `id-token: write`, `attestations: write`,
    on the jobs that need them only.
- [ ] **Step 2:** add a smoke step after the join: `docker run -i --rm` the stdio image, exactly as
  the docs snippet does, piping one `server/discover` request; and `docker run -d -p` the HTTP
  image and send one request. Check `docker buildx imagetools inspect` lists both platforms
  (Review Focus 1 and 4).
- [ ] **Step 3:** run `actionlint`. Expected: clean.
- [ ] **Step 4:** dispatch with `dry-run=true` on the branch. Expected: every job green, and
  nothing pushed.
- [ ] **Step 5:** commit as `ci(everything): release container images`.

### Task 5: "Try clew in a minute" docs

**Files:**
- Create: `docs/try-clew.md` (add it to the `mkdocs.yml` nav, right after the home page).
- Create: `examples/everything/README.md`.
- Modify: the README's opening section gets one line linking `docs/try-clew.md`, and `llms.txt`
  gets one line.

- [ ] **Step 1:** write `docs/try-clew.md`:
  - stdio client config snippets that run `docker run -i --rm ghcr.io/jwcarman/clew-everything-stdio`,
    for Claude Desktop (`claude_desktop_config.json`), Claude Code (`claude mcp add`) and VS Code
    (`.vscode/mcp.json`), with one line on why `-i` and never `-t` (Review Focus 1);
  - HTTP: `docker run -p 8080:8080 ghcr.io/jwcarman/clew-everything`, plus the MCP Inspector URL;
  - the JVM-vs-native table from Task 3's numbers, with the machine they were measured on;
  - "what to try", one line per handler from Task 1's table;
  - "how much code is this?", the handler line count with a link to `everything-core`;
  - D7's note that tasks don't survive a restart.
- [ ] **Step 2:** run `mkdocs build --strict`, using mkdocs-material at `docs.yml`'s version.
  Expected: clean.
- [ ] **Step 3:** follow the page by hand on the Mac with the dry-run images (loaded locally),
  using Claude Desktop or Claude Code. Every "what to try" line must work.
- [ ] **Step 4:** commit as `docs: try clew in a minute`.

### Gate

`./mvnw -Pci clean verify` must pass, and `./native-acceptance.sh` must pass on the Mac and with
`--host hodor`. The final whole-branch review is held to 9b's argue-for-deletion bar. Sonar must
show 0 issues on the PR. The first real run comes with the next release, and James approves that
publish.
