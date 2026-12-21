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
successful Maven Central publish, a separate workflow builds both apps as native images with
`spring-boot:build-image` (Paketo) on a linux/amd64 and a linux/arm64 runner (four buildpack
builds), runs the everything ITs against each image in the runner's own Docker, and only then
pushes the per-arch images and joins them into two multi-arch images on ghcr.io. It never blocks the
Maven release, and its failure fails nothing else.

**Tech Stack:** Java 25, Spring Boot 4.2, clew's two starters, Spring Boot's `build-image` goal
with Paketo buildpacks (Liberica NIK 25 inside the builder), GitHub Actions, `docker buildx
imagetools` and `actions/attest-build-provenance`. `native-maven-plugin` with a local Liberica
NIK 25 builds the binaries for the `everything` acceptance leg only.

**Spec:** roadmap row 10a in `docs/superpowers/plans/2026-12-17-clew-roadmap.md` (James,
2026-12-19), and the decisions below.

**When:** before 0.1.0 (James, 2026-12-20), after 9b, so the 0.1.0 tag contains
`examples/everything` and the 0.1.0 release is the image workflow's first real run. 9b may rename or
remove API this plan names. Re-check every API name here against main before Task 1.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Module layout | Three modules (core, stdio, http). The transport is fixed at image build time, so two apps share one handler module. ArtifactIds follow the other examples: `example-everything` (aggregator), `example-everything-core`, `example-everything-http`, `example-everything-stdio`. |
| D2 | The roadmap's "tool hidden by method security" | **Leave it out.** Over stdio and in an unauthenticated container, every caller is `ClewIdentity.ANONYMOUS`, so a hidden tool is simply never seen, and there's nothing to demonstrate. The docs page points to `examples/secured`, which shows it with a real identity provider. |
| D3 | Distribution and testing | **Containers only** (James, 2026-12-19). No downloadable binaries; they can be added later from the same `everything` acceptance leg if anyone asks. Docker covers macOS (Apple silicon and Intel), Windows and Linux. Release runners: `ubuntu-24.04` and `ubuntu-24.04-arm`. **Test what ships** (James, 2026-12-20): the release job runs the everything ITs against each per-arch image in the runner's local Docker (HTTP by URL, stdio by running `docker run -i --rm <image>` as the server command), and pushes only if they pass. No GraalVM and no Node on the release runners. The binary-level `everything` leg stays in `native-acceptance.sh`, run weekly by `native.yml` and locally at milestone gates. The same image ITs run on a Mac against images built there, with one command (Task 4). |
| D4 | Images | Two images, both native, each for linux/amd64 and linux/arm64 (James, 2026-12-19; no JVM variants): `ghcr.io/jwcarman/clew-everything` (HTTP, port 8080) and `ghcr.io/jwcarman/clew-everything-stdio` (run with `docker run -i --rm`). Tags `<version>` and `latest`. Built the way most Spring users build theirs (James, 2026-12-20): `./mvnw -Pnative spring-boot:build-image`, Paketo buildpacks on Paketo's tiny run image, which runs as a non-root user. No Dockerfiles. Provenance from GitHub artifact attestations; no cosign keys. **Workflow** (James, 2026-12-20): a separate workflow triggered by `workflow_run` on "Publish to Maven Central", only on success, plus `workflow_dispatch` for re-runs and dry runs. **Builder settings** (controller ruling, 2026-12-20): builder pinned by tag; native mode by `BP_NATIVE_IMAGE=true` in `<image><env>`; `BP_JVM_VERSION=25`; `BP_OCI_SOURCE` so ghcr links the packages to the repo. After the first real push, James makes both ghcr packages public, once. |
| D5 | JVM vs native | No JVM images. The docs show a JVM-vs-native table (startup time, peak memory) measured by the `everything` leg of `native-acceptance.sh`, which Task 3 extends to run the JVM jar as well (James, 2026-12-19). The published numbers come from hodor, x86_64 Linux, which matches the amd64 image (controller ruling, 2026-12-20). |
| D6 | Theme and names | A small labyrinth domain to match the brand (Ariadne's thread). The tool names are in Task 1. Rename freely; the names are the only thing a user types. |
| D7 | Task store | In-memory. Tasks show progress, cancel and steps, but don't survive a restart. The docs say so and point to `examples/tasks` for durable stores. |

## Global Constraints

- Nothing deprecated: no sampling, no roots, no logging capability.
- `examples/everything/**` inherits `clew-examples` (no deploy, no pitest, no SBOM, ITs skipped
  unless `-Dexamples.skipITs=false`); restate nothing.
- Zero configuration: the binary and the container start with no environment, no file and no
  secret. The replay key is ephemeral by default; don't set one.
- No `@ConditionalOnProperty`, `@Profile` or other condition in `examples/everything/**`; every
  setting is a plain runtime binding. A native image fixes conditions at build time.
- The handler source is the most-read code in the repo. Every handler stays under about 30 lines,
  shows one feature, and carries a one-line Javadoc naming that feature. Nothing clever.
- The image workflow runs on `workflow_run` (of "Publish to Maven Central", completed, success
  only) and `workflow_dispatch` only. It never gates the Maven publish, and a failure in it fails
  nothing else.
- Pin actions by SHA, as the repo's other workflows do. Use `GITHUB_TOKEN` with the least
  permissions each job needs.
- Ports: the everything HTTP app uses 8098 for local and IT runs (`CLEW_EVERYTHING_PORT`), and
  8080 inside the container. Never 8081, 8091 or 8093–8097. On the Mac, the gate runs
  `CLEW_CONFORMANCE_PORT=8091 ./native-acceptance.sh`.
- Never install a branch build into `~/.m2`: local builds use
  `-Dmaven.repo.local=target/native-m2 -Dmaven.repo.local.tail=$HOME/.m2/repository`.
- Follow the repo rules: no suppressions, no star imports, no FQNs, no mocks, snake_case `@Nested`
  JUnit names, and the license header.

## Review Focus

1. **A client config adds `-t` or leaves out `-i`.** With `-t` the terminal mangles the protocol;
   without `-i` stdin is closed and the server exits at once. The docs snippets must be exact and
   say why (Task 5); the image IT runs the stdio image exactly as the snippet does (Task 4).
2. **A client launches the stdio image and then closes stdin or stops it.** The server must
   exit promptly, leaving nothing behind and no task half-written: within
   `clew.stdio.shutdown-grace` on end of input, and at once on SIGTERM (Task 3, and against the
   image in Task 4).
3. **Someone runs the container with no environment, or runs two at once.** Each starts on 8080,
   needs no key, and keeps its own in-memory tasks. A `tasks/get` for an unknown or lost id gets
   a clean error, not a 500 (Task 1).
4. **Someone pulls on an Apple-silicon Mac or an arm64 server.** The multi-arch manifest must
   serve the arm64 image, not run amd64 under emulation. Task 4's join job checks the manifest
   lists both platforms.
5. **A client sends a call that fails validation, such as a negative step count.** The client
   gets a tool error naming the constraint, not a protocol error (Task 1).

---

### Task 1: everything-core handlers and the HTTP app on the JVM

**Files:**
- Create: `examples/everything/pom.xml` (aggregator `example-everything`; parent `clew-examples`;
  register it in `examples/pom.xml`).
- Create: `examples/everything/everything-core/pom.xml`, declaring exactly what it uses:
  `clew-api`, `clew-model`, `io.swagger.core.v3:swagger-annotations`,
  `jakarta.validation:jakarta.validation-api`, `org.springframework:spring-context`, and
  `org.jspecify:jspecify` if a handler uses `@Nullable` (the examples' `dependency:analyze`
  fails on unused declarations).
- Create: `everything-core/src/main/java/org/jwcarman/clew/examples/everything/`:
  - `LabyrinthTools.java`
  - `ExpeditionTools.java`
  - `LabyrinthResources.java`
  - `LabyrinthPrompts.java`
  - `LabyrinthCompletions.java`
  - `Labyrinth.java` (the fixed in-code data)
  - `NativeHints.java`: `@Configuration(proxyBeanMethods = false)`, `@RegisterReflectionForBinding`
    for every elicited, step-result and error-detail type, and `@ImportRuntimeHints` registering
    the PNG (`labyrinth/map.png`). Javadoc: "what a native image needs that AOT cannot see".
- Create: `everything-core/src/main/resources/labyrinth/map.png` (under 4 KB). Core ships no
  `application.properties`; it would shadow the app's.
- Create: `examples/everything/everything-http/pom.xml`,
  `everything-http/src/main/java/org/jwcarman/clew/examples/everything/http/EverythingHttpApp.java`
  and `everything-http/src/main/resources/application.properties`.
- Modify: `.github/workflows/examples.yml`: add
  `examples/everything/everything-http,examples/everything/everything-stdio` to the install `-pl`
  list (the comment in `examples/pom.xml` says to keep them in step).
- Test: `everything-http/src/test/java/org/jwcarman/clew/examples/everything/http/`:
  - `EverythingHttpScenarios.java`: not a test class; constructor `EverythingHttpScenarios(URI baseUri)`,
    one public method per scenario below, driving `example-test-support`'s `McpTestClient`
    (the `SmokeScenarios` pattern in `clew-native-smoke`);
  - `EverythingHttpTest.java`: `@SpringBootTest(webEnvironment = RANDOM_PORT)`, one `@Nested`
    class per handler row, each `@Test` one line delegating to the scenario of the same name.

**Interfaces:**
- Produces: the component classes above, scanned from package
  `org.jwcarman.clew.examples.everything`. Both apps add that package to
  `@SpringBootApplication(scanBasePackages = …)`.
- Produces: `EverythingHttpScenarios(URI baseUri)`, consumed by Task 3's `EverythingHttpRemoteIT`.
- Produces: `clew.server.name=clew-everything`, `clew.server.title=clew everything`, and a
  one-sentence `clew.server.instructions`, in the HTTP app's `application.properties`; Task 2 copies
  the same three into the stdio app's.

The handler set. Each row is one handler and shows the feature named in its last column:

| Kind | Name | Shows |
|---|---|---|
| tool | `measure_thread` | typed arguments and a generated input schema; `@Positive`/`@Max(100)` validation |
| tool | `describe_room` | structured output (a record) with a generated output schema; `readOnly = Hint.TRUE` |
| tool | `show_map` | mixed content: text plus an image (the PNG in `labyrinth/map.png`) |
| tool | `pull_the_thread` | a tool error the model can act on: `throw new ClewToolException(ToolError.of(…).withCode(…))` |
| tool | `walk_the_labyrinth` | `@ClewTask`: `ctx.step` per corridor, `ctx.progress` per step, cancellable, 1 to 20 corridors |
| tool | `plan_expedition` | elicitation: `ctx.elicit` with a record form, Swagger `@Schema(title, description)` on its components, `jakarta.validation` limits, and a run-time choice or default through the `ElicitForm` customizer (`choose`, `defaultValue`) |
| resource | `labyrinth://map` | a static resource |
| resource template | `labyrinth://rooms/{room}` | a template, with completion on `room` |
| prompt | `escape_plan` | prompt arguments: one completed (`room`), one optional (an `Optional<…>` parameter the handler defaults, described with `@Schema(description = "… defaults to …")`) |

`LabyrinthCompletions` has two methods, since `@ClewCompletion` targets one prompt or one template:
- `@ClewCompletion(resourceTemplate = "labyrinth://rooms/{room}", argument = "room")`;
- `@ClewCompletion(prompt = "escape_plan", argument = "room")`.

- [ ] **Step 1: write the failing scenarios and `EverythingHttpTest`,** one `@Nested` class per
  row above. Each scenario calls the handler through `McpTestClient` and asserts the feature:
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
  - `escape_plan_completes_room_names_by_prefix`;
  - `escape_plan_renders_with_and_without_its_optional_argument`.
- [ ] **Step 2:** run it with
  `./mvnw -pl examples/everything/everything-http -am verify -Dtest='Everything*' -Dsurefire.failIfNoSpecifiedTests=false`.
  Expected: it fails, because the handlers don't exist.
- [ ] **Step 3:** implement `Labyrinth.java`, a record catalogue of 8 rooms with ids, names and
  exits, then the five handler classes, one feature per method, and `NativeHints`. Implement
  `EverythingHttpApp` and its `application.properties` (Interfaces).
- [ ] **Step 4:** run the same command. Expected: it passes. Then once
  `./mvnw -Pci -pl examples/everything/everything-core,examples/everything/everything-http -am verify`.
- [ ] **Step 5:** commit as `feat(everything): handlers and the HTTP app`.

### Task 2: the stdio app on the JVM

**Files:**
- Create: `examples/everything/everything-stdio/pom.xml` (depends on everything-core and the
  stdio starter).
- Create: `.../everything/stdio/EverythingStdioApp.java` and
  `everything-stdio/src/main/resources/application.properties` with Task 1's three
  `clew.server.*` values.
- Modify: move `StdioServer` from `examples/stdio/src/test` into `example-test-support` (public,
  no Trailhead names; `env` may be empty), add `assertj-core` to that module, and switch
  `examples/stdio`'s two tests to it. Launch modes:
  - `StdioServer.onClasspath(Class<?> mainClass, Map<String, String> env)`: the JVM app on the
    test classpath;
  - `StdioServer.command(List<String> command, Map<String, String> env)`: any command line, such
    as a binary or `docker run -i --rm <image>`.
- Test: `everything-stdio/src/test/java/.../EverythingStdioIT.java`. With
  `clew.everything.stdio.command` unset it uses `StdioServer.onClasspath(EverythingStdioApp.class, …)`;
  with it set, `StdioServer.command(<the property split on whitespace>, …)`.

**Interfaces:**
- Consumes: everything-core's handlers from Task 1.
- Produces: the `clew.everything.stdio.command` seam and `StdioServer.command(…)`, consumed by
  Task 3 (the binary) and Task 4 (the image).

- [ ] **Step 1:** write the failing tests:
  - `lists_the_same_six_tools_as_http`;
  - `walks_the_labyrinth_as_a_task`;
  - `stdout_carries_only_protocol_messages`;
  - `exits_zero_within_the_shutdown_grace_when_stdin_closes` (Review Focus 2).
- [ ] **Step 2:** run them with
  `./mvnw -pl examples/everything/everything-stdio -am verify -Dexamples.skipITs=false -Dit.test='EverythingStdioIT' -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false`.
  Expected: they fail (without `-Dexamples.skipITs=false` they are skipped, not failed).
- [ ] **Step 3:** implement `EverythingStdioApp`, which needs no web dependency. Run
  `examples/stdio`'s tests against the moved `StdioServer`.
- [ ] **Step 4:** run the Step 2 command. Expected: they pass. Then once
  `./mvnw -Pci -pl examples/everything/everything-stdio,examples/example-test-support,examples/stdio -am verify -Dexamples.skipITs=false`.
- [ ] **Step 5:** commit as `feat(everything): the stdio app`.

### Task 3: native images, and an acceptance leg

**Files:**
- Modify: both app poms. Add a `native` profile modelled on `clew-stdio-it`'s (failsafe binary
  property) rather than `clew-native-smoke`'s per-store one: `process-aot`, and
  `native-maven-plugin` `compile-no-fork`, producing `target/clew-everything-stdio` and
  `target/clew-everything-http`. Shared `native-image` flags go in
  `src/main/resources/META-INF/native-image/org.jwcarman.clew/<artifactId>/native-image.properties`,
  so Task 4's buildpack build uses the same flags.
- Test: `everything-http/src/test/java/.../http/EverythingHttpRemoteIT.java`,
  `@EnabledIfSystemProperty(named = "clew.everything.http.url", matches = ".+")`, running
  `EverythingHttpScenarios` against that URL, `@Nested` as in `EverythingHttpTest`.
- Modify: `EverythingStdioIT`: add `exits_promptly_on_sigterm`.
- Modify: `native-acceptance.sh`:
  - `everything` in `ALL_LEGS`, the `--leg` validation `case`, the usage text and `run_leg`'s `case`;
  - `MODULES` adds `examples/everything/everything-http,examples/everything/everything-stdio`;
  - the leg builds each app with `-Pnative` (no `-am`), passes `-Dexamples.skipITs=false`, sums
    both modules' test counts, fails if either module's count is 0, and reports both binaries'
    sizes;
  - the HTTP binary runs as `target/clew-everything-http --server.port=${CLEW_EVERYTHING_PORT:-8098} --server.address=127.0.0.1`;
    the leg waits for a 200 on `server/discover`, runs `EverythingHttpRemoteIT` with
    `-Dclew.everything.http.url=http://127.0.0.1:8098/mcp`, and stops the binary (as
    `native-smoke.sh` does);
  - the stdio IT runs with `-Dclew.everything.stdio.command=<abs path>/target/clew-everything-stdio`;
  - `npx` is required only when the conformance leg runs.
- Modify: `docs/guides/native-image.md` (the legs and options; "four legs" becomes five) and
  `.github/workflows/native.yml` (the comment, the `everything` leg in the weekly run, and a
  `timeout-minutes` that fits two more images plus the JVM-vs-native runs).

**Interfaces:**
- Consumes: `EverythingHttpScenarios(URI)` (Task 1), `clew.everything.stdio.command` (Task 2).
- Produces: the `clew.everything.http.url` seam (`EverythingHttpRemoteIT`) and the `native` profile
  (`process-aot`, `compile-no-fork`), both consumed by Task 4; the JVM-vs-native numbers, consumed
  by Task 5.

- [ ] **Step 1:** add `EverythingHttpRemoteIT`, and prove the stdio command seam with
  `-Dclew.everything.stdio.command='java -jar <abs path>/target/example-everything-stdio-<version>.jar'`.
  Prove the URL seam against the JVM app started with `java -jar … --server.port=8098`.
- [ ] **Step 2:** add `exits_promptly_on_sigterm`: start the server through `StdioServer`, send
  SIGTERM to the launched process, and require it to exit within 2 s (Review Focus 2). It runs in
  every mode: JVM, binary, and (Task 4) `docker run -i --rm`, where the `docker` client proxies the
  signal.
- [ ] **Step 3:** add the native profiles and the leg. Then run
  `CLEW_CONFORMANCE_PORT=8091 ./native-acceptance.sh --leg everything` on the Mac. Expected:
  PASS, with the summed test count equal to the JVM count (Task 1 plus Task 2).
- [ ] **Step 4:** measure JVM against native in the `everything` leg: it runs the JVM jar
  (`java -jar`, with the `-Xlog` flags the stdio README gives) and the binary, three runs each;
  startup is launch to the first `server/discover` reply (stdio) or the first 200 (HTTP, port 8098);
  peak RSS from `/usr/bin/time -l` on macOS and `/proc/<pid>/status` `VmHWM` on Linux. Medians go
  in a second summary table: four numbers per app.
- [ ] **Step 5:** run `./native-acceptance.sh --leg everything --host hodor`. Expected: PASS, and
  the summary shows the JVM and native numbers. These hodor numbers are the ones Task 5 publishes
  (D5).
- [ ] **Step 6:** commit as `build(everything): native images, an acceptance leg and JVM-vs-native numbers`.

### Task 4: the image ITs and the release workflow

**Files:**
- Modify: both app poms' `native` profile, mirroring what `spring-boot-starter-parent` 4.2.1's
  does for `build-image` (clew's poms don't inherit it):
  - a `native-maven-plugin` `add-reachability-metadata` execution, so the GraalVM reachability
    metadata is inside the jar the builder sees (clew ships no hints for library internals);
  - `spring-boot-maven-plugin` `<image>` settings:
    - `<name>` `ghcr.io/jwcarman/clew-everything` (HTTP) or `ghcr.io/jwcarman/clew-everything-stdio`,
      tag from `${everything.image.tag}` (default `local`);
    - `<builder>paketobuildpacks/ubuntu-resolute-builder:0.1.90</builder>`: the newest tag on
      2026-12-19 (`latest` is Boot 4.2.1's default). **Confirm in Step 1**: still current, and
      builds natively on linux/arm64;
    - `<runImage>paketobuildpacks/ubuntu-resolute-run-tiny</runImage>`, Boot's default, stated
      because a custom builder may otherwise bring its own run image. **Confirm in Step 1** with
      `docker inspect` that the image runs as non-root;
    - `<env>`: `BP_NATIVE_IMAGE=true`, `BP_JVM_VERSION=25`,
      `BP_OCI_SOURCE=https://github.com/jwcarman/clew`, and `BP_OCI_DESCRIPTION` (one line per
      image).
  - Run build-image with `-DskipNativeBuild=true`, so it doesn't redo Task 3's `compile-no-fork`
    build (which would need GraalVM on the host), and never with `-am`, which would run the goal in
    every library module.
- Create: `examples/everything/test-images.sh`: the one command that builds and tests the images,
  used by the workflow and on the Mac. Options: `--tag <tag>` (default `local`),
  `--skip-build` (test images already loaded). It:
  1. installs the reactor modules for the two apps into `target/native-m2` (tail `~/.m2`) with
     `-DskipTests`;
  2. per app: `./mvnw -B -Dmaven.repo.local=target/native-m2 -Dmaven.repo.local.tail=$HOME/.m2/repository -Pnative -pl <app> spring-boot:build-image -DskipTests -DskipNativeBuild=true -Deverything.image.tag=<tag>`;
  3. `docker run -d --rm --name clew-everything-it -p ${CLEW_EVERYTHING_PORT:-8098}:8080 ghcr.io/jwcarman/clew-everything:<tag>`,
     waits for a 200 on `server/discover`, runs `EverythingHttpRemoteIT` with
     `-Dclew.everything.http.url=http://127.0.0.1:8098/mcp`, and stops the container (also on
     failure);
  4. runs `EverythingStdioIT` with
     `-Dclew.everything.stdio.command='docker run -i --rm ghcr.io/jwcarman/clew-everything-stdio:<tag>'`,
     exactly the docs snippet's flags (Review Focus 1);
  5. both IT runs pass `-Dexamples.skipITs=false -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false`,
     and the script fails if either count is 0.
  No GraalVM and no Node: only a JDK 25 and Docker.
- Create: `.github/workflows/everything.yml`.
- Modify: `docs/guides/native-image.md`: a short "Container images" section with the Mac command
  `examples/everything/test-images.sh` and the Docker Desktop memory it needs (**unverified**:
  measure in Step 2, likely 8 GB or more).

**Interfaces:**
- Consumes: the `native` profile (Task 3), `EverythingHttpRemoteIT` with
  `clew.everything.http.url` (Task 3), `EverythingStdioIT` with `clew.everything.stdio.command`
  (Task 2).
- Produces: images `ghcr.io/jwcarman/clew-everything` and `ghcr.io/jwcarman/clew-everything-stdio`,
  tags `<version>` and `latest` (multi-arch, linux/amd64 and linux/arm64), plus per-arch tags
  `<version>-amd64` and `<version>-arm64`; and `examples/everything/test-images.sh`, consumed by
  Task 5 Step 3 and the Gate.

- [ ] **Step 1:** add the `add-reachability-metadata` execution and the `<image>` settings. Confirm
  the builder tag and the run image (above). Build the HTTP image on the Mac with the install and
  `build-image` commands that `test-images.sh` will run (its items 1 and 2), and check it starts: `docker run --rm -p 8098:8080 ghcr.io/jwcarman/clew-everything:local`.
- [ ] **Step 2:** write `test-images.sh` and run it on the Mac. Expected: both image ITs pass
  against the arm64 images, with the same counts as the JVM runs.
- [ ] **Step 3:** write the workflow:
  - triggers:
    - `workflow_run` with `workflows: ["Publish to Maven Central"]`, `types: [completed]`.
      `workflow_run` always runs the default branch's copy of `everything.yml`; say so in a
      comment;
    - `workflow_dispatch` with inputs `tag` (string, optional) and `push` (boolean, default
      `false`), for re-runs and dry runs;
  - a `resolve` job on `ubuntu-24.04`, `if: github.event_name == 'workflow_dispatch' || github.event.workflow_run.conclusion == 'success'`.
    Outputs `sha`, `version`, `push`:
    - from `workflow_run`: `sha` is `github.event.workflow_run.head_sha`; the tag is the one bare
      `MAJOR.MINOR.PATCH` tag that `git tag --points-at "$SHA"` lists (fail on none or several);
      `push` is `true`;
    - from a dispatch with `tag`: `sha` is that tag's commit; `push` is the input;
    - from a dispatch without `tag`: only with `push=false` (fail otherwise); `sha` is main's head
      and `version` the pom version without `-SNAPSHOT`. This is the dry run before 0.1.0 has a tag;
    - every value goes through `env`, never inlined into `run:`; the tag is validated as
      `^[0-9]+\.[0-9]+\.[0-9]+$` and its commit must be on main (`git merge-base --is-ancestor`), as
      the shared publish workflow does;
  - an `image` matrix job, `needs: resolve`, on `ubuntu-24.04` (amd64) and `ubuntu-24.04-arm`
    (arm64): checks out `needs.resolve.outputs.sha`; sets up Liberica JDK 25 with
    `actions/setup-java` (a JDK, not NIK; no Node); runs `docker info`; runs
    `./mvnw -B versions:set -DnewVersion="$VERSION" -DgenerateBackupPoms=false`; runs
    `examples/everything/test-images.sh --tag "$VERSION-$ARCH"`; then, only if `push` is `true`,
    logs in to ghcr.io with `GITHUB_TOKEN` and pushes both per-arch tags. Permissions
    `contents: read`, `packages: write`. A timeout that fits two buildpack native builds;
  - a `publish` job, `needs: [resolve, image]`, `if: needs.resolve.outputs.push == 'true'`: per
    image, `docker buildx imagetools create` tagging `<version>` and `latest` from the two per-arch
    tags; `docker buildx imagetools inspect` must list linux/amd64 and linux/arm64 (Review Focus
    4); `actions/attest-build-provenance` with `subject-name: ghcr.io/jwcarman/<image>`,
    `subject-digest` the index digest `imagetools create` reports, and `push-to-registry: true`.
    Permissions `contents: read`, `packages: write`, `id-token: write`, `attestations: write`.
- [ ] **Step 4:** run `actionlint`. Expected: clean.
- [ ] **Step 5:** commit as `ci(everything): test and publish the container images`.

GitHub dispatches only workflows that are on main, so there is no dry run on the branch. The first
real proof of `everything.yml` is after merge: dispatch it on main with no `tag` and `push=false`.
That run is green on both architectures, and it is the first evidence for arm64 on the hosted
runner (Paketo's native buildpack and Docker on `ubuntu-24.04-arm` are **unverified** until then).
It is a precondition for tagging 0.1.0 (Gate).

### Task 5: "Try clew in a minute" docs

**Files:**
- Create: `docs/try-clew.md` (add it to the `mkdocs.yml` nav, right after the home page).
- Create: `examples/everything/README.md`.
- Modify: the README's opening section gets one line linking `docs/try-clew.md`.
- Modify: `llms.txt` (line 125: "six runnable apps", adding everything, and one line linking
  `docs/try-clew.md`).
- Modify: `docs/examples.md` (six apps; an everything row: "every feature, as a container", port
  8080 in the container, needs Docker).

- [ ] **Step 0:** for each client (Claude Desktop, Claude Code, VS Code, MCP Inspector), confirm it
  speaks MCP 2026-07-28 against the JVM `everything-stdio` and `everything-http`. clew supports only
  that version. Record which work. If none of the first three does, the page leads with the
  Inspector; tell James.
- [ ] **Step 1:** write `docs/try-clew.md`:
  - the protocol version, MCP 2026-07-28, and that the images are published from 0.1.0;
  - stdio client config snippets that run `docker run -i --rm ghcr.io/jwcarman/clew-everything-stdio`,
    only for the clients Step 0 confirmed (from Claude Desktop's `claude_desktop_config.json`,
    Claude Code's `claude mcp add`, VS Code's `.vscode/mcp.json`), with one line on why `-i` and
    never `-t` (Review Focus 1). The rest are listed as "once they support 2026-07-28";
  - HTTP: `docker run -p 8080:8080 ghcr.io/jwcarman/clew-everything`, plus the MCP Inspector URL
    if Step 0 confirmed it; and "On another host, set
    `-e CLEW_HTTP_ALLOWEDORIGINS=https://your.origin`";
  - the JVM-vs-native table from Task 3's hodor numbers, naming the machine (x86_64 Linux);
  - "what to try", one line per handler from Task 1's table;
  - "how much code is this?", the handler line count with a link to `everything-core`;
  - D7's note that tasks don't survive a restart.
- [ ] **Step 2:** run `pip install -r docs/requirements.txt && mkdocs build --strict`. Expected:
  clean.
- [ ] **Step 3:** build the images on the Mac with `examples/everything/test-images.sh` (Task 4),
  then follow the page by hand with a client Step 0 confirmed. Run the HTTP image as
  `docker run --rm -p 8098:8080 ghcr.io/jwcarman/clew-everything:local` (the page keeps
  `-p 8080:8080`). Every "what to try" line must work.
- [ ] **Step 4:** commit as `docs: try clew in a minute`.

### Gate

`./mvnw -Pci clean verify` must pass. `CLEW_CONFORMANCE_PORT=8091 ./native-acceptance.sh` must pass
on the Mac, and `./native-acceptance.sh --host hodor` must pass. `examples/everything/test-images.sh`
must pass on the Mac. The final whole-branch review is held to 9b's argue-for-deletion bar. Sonar
must show 0 issues on the PR.

After merge, and before the 0.1.0 tag: dispatch `everything.yml` on main with no `tag` and
`push=false`; both architectures must be green (Task 4).

The first real run is the 0.1.0 release. Add to the 0.1.0 release checklist:
- the `everything.yml` run triggered by the Maven Central publish is green;
- after that first push, James makes both ghcr packages (`clew-everything`,
  `clew-everything-stdio`) public, once, and checks they are linked to the repo;
- `docker run` of both images works from the docs page on the Mac;
- James approves that publish.
