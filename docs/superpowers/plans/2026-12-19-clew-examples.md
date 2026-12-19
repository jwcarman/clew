# Example Apps (8a) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Four runnable, smoke-tested example apps under an unpublished `examples/` aggregator, each
with a README and a `requests.http` file: `http`, `tasks`, `secured` and `stdio`.

**Architecture:**
- `examples/` is a module of the root reactor, so every example compiles against the current
  snapshot on every `./mvnw -Pci clean verify`. Fast smoke tests (no Docker) run there.
- Docker-backed ITs (Redis, PostgreSQL, Keycloak) are skipped in the root build and run by a new
  `examples` workflow that builds the aggregator on its own.
- One shared theme, **Trailhead**: a small hiking-trail guide. Each example adds one concern to it.

**Tech Stack:** Java 25, Spring Boot 4.2.1 (incl. `spring-boot-docker-compose`), Spring Security
7.2.1, Jackson 3, JUnit 5, Testcontainers 2 (`@ServiceConnection`, `testcontainers-keycloak`),
JetBrains HTTP Client `.http` files.

**Spec:**
- Roadmap row 8a in `docs/superpowers/plans/2026-12-17-clew-roadmap.md`.
- APIs come from the plans that ship first:
  - 6c `2026-12-18-clew-schemas-and-forms.md`: Jakarta/Swagger keywords, input validation, `ElicitOptions`, `Choice`;
  - 7a `2026-12-19-clew-method-security.md`: `@PreAuthorize`/`@Secured` on handlers, hidden lists,
    -32001 `Forbidden`, `IdentityAuthentications`;
  - M8 `2026-12-18-clew-m8-stdio.md`: `clew-stdio-spring-boot-starter`, `clew.stdio.*`, the stdout guard.
- Where a name below is not pinned by those plans, it is "as 6c/7a/M8 shipped it — the
  implementer checks the code" and uses the shipped name.

**Prior art:** `~/IdeaProjects/mocapi/examples` (`http`, `tasks`, `tasks-redis`, `stdio`, its
`.http` file). Read freely, never copy verbatim. Domain, prose and requests are original.

**Prerequisites:** 6c, 7, 7a and M8 merged to `main`.

## Decisions (made for James, 2026-12-19, while he was asleep; each is reversible)

1. **In the main reactor; Docker ITs in their own job.** Why: the examples then never rot.
   - The root `<modules>` gains `examples` after `clew-task-multinode`.
   - `examples/pom.xml` (`clew-examples`) aggregates `example-test-support`, `http`, `tasks`,
     `secured` and `stdio`.
   - Fast tests (`*Test`, surefire) run in `-Pci clean verify`: http, in-memory tasks, the
     secured 401/metadata checks, and the stdio subprocess. Together they take well under 30 s.
   - Docker ITs (`*IT`, failsafe) are skipped by `<examples.skipITs>true</examples.skipITs>`. The
     aggregator's failsafe config is `<skipITs>${examples.skipITs}</skipITs>`.
   - `.github/workflows/examples.yml` (job `examples`) has two steps:
     - `./mvnw -B -ntp install -DskipTests -pl examples/example-test-support,examples/http,`
       `examples/tasks,... -am`, an explicit list of every example module. `-pl examples -am`
       installs only the aggregator's parent chain, never its children's clew dependencies, so
       step 2 would fail to resolve the store modules on a clean runner. Task 5 checks that every
       `<module>` in `examples/pom.xml` is in this list;
     - `./mvnw -B -ntp -Pci verify -f examples/pom.xml -Dexamples.skipITs=false`.
   - So `-Pci clean verify` gains no container start, and the ITs stay off the main CI path. The
     gate asks James to make `examples` a required check; this plan does not change repo settings.
2. **Dependencies exactly as a user writes them; parent stays in the clew chain.** Why: a
   `spring-boot-starter-parent` parent would hardcode a snapshot version that release
   `versions:set` skips. It would also escape spotless, license, enforcer and Sonar.
   - Each example's parent is `clew-examples` → `clew-parent`.
   - Its `<dependencies>` are only what a user declares: `clew-streamable-http-spring-boot-starter`
     (or `clew-stdio-spring-boot-starter`), store modules, Spring Boot starters, all versionless.
   - `clew-bom` is not imported inside the reactor. Maven 3.10.3 cannot import a BOM that is
     built in the same reactor, and `clew-parent` already manages the same versions.
   - Each README opens with the standalone `pom.xml` a user copies: `spring-boot-starter-parent`
     4.2.1 plus a `clew-bom` import and the same dependencies. The gate builds one copy outside
     the repo (Review Focus 1).
   - The servlet stack: the implementer checks whether the clew starter brings Tomcat and MVC.
     If not, the HTTP examples add `spring-boot-starter-webmvc`, and the README says why.
3. **Exclusions,** in the `clew-examples` properties so every example inherits them:
   - `maven.deploy.skip`, `skipPublishing`, `cyclonedx.skip`, `maven.source.skip` and
     `maven.javadoc.skip` all `true`, as in `clew-task-multinode`;
   - `skipPitest=true`;
   - `sonar.coverage.exclusions=**/*`. Coverage only; Sonar still analyzes issues;
   - never listed in `clew-bom`, and no JaCoCo aggregate.
   - `analyze-dependencies`: apps on starters use classes that come transitively by design. The
     aggregator appends, with a comment saying so:
     - `ignoredUnusedDeclaredDependencies` for `org.jwcarman.clew:*-starter` and
       `org.springframework.boot:spring-boot-starter*`;
     - `ignoredUsedUndeclaredDependencies` for the groups `analyze` reports through those starters
       (`org.jwcarman.clew:*`, `org.springframework*:*`, `tools.jackson.core:*`, `jakarta.*:*`),
       nothing wider.
4. **Smoke tests drive real MCP requests.**
   - HTTP examples use `@SpringBootTest(webEnvironment = RANDOM_PORT)` through `McpTestClient`
     (Task 1), over a real socket. Stores and Keycloak come from Testcontainers with
     `@ServiceConnection`, or `@DynamicPropertySource` for Keycloak.
   - stdio starts the example's main class in a subprocess. It uses `ProcessBuilder` with the test
     JVM's `java` and `java.class.path`, like M8's `StdioProcessIT`; an in-process test could not
     see the stdout guard.
   - No mocks and no `Thread.sleep`. Waits use Awaitility with a 30 s ceiling.
5. **Ports for running by hand:** http 8093, tasks 8094, secured 8095. Keycloak (Compose) uses
   8096, Redis 6390 and PostgreSQL 5442, so a local default instance never collides. Conformance
   keeps 8081 and the native smoke 8092. Tests always use random ports.
6. **Theme: Trailhead,** an invented trail guide, shared so the READMEs read as one story.
   - `TrailCatalog` is an immutable in-memory list of four original trails: `fernhollow-loop`,
     `cinder-ridge`, `heron-marsh` and `lantern-gap`, each with name, region, miles and
     `Difficulty` (EASY, MODERATE, HARD).
   - Each example has its own copy, sized to what it needs. Copyability beats DRY here; only test
     plumbing is shared.
7. **Compose, the Spring-native way.**
   - `tasks` uses `spring-boot-docker-compose`, runtime and optional. `application.properties`
     sets `spring.docker.compose.enabled=false`.
   - `application-redis.properties` and `application-jdbc.properties` enable it with
     `spring.docker.compose.profiles.active=<store>`. Boot then starts the service and wires
     the connection itself.
   - `secured` uses `spring-boot-docker-compose` too (James, 2026-12-19: every dependency an
     example needs starts through Boot's Compose support, never by hand). `mvn spring-boot:run`
     starts Keycloak from `compose.yaml` and stops it on exit. Boot has no Keycloak service
     connection, so the issuer stays a fixed `http://localhost:8096/realms/trailhead`
     (`KC_HOSTNAME`), and the Compose service carries a healthcheck so Boot waits until the realm
     answers before the app starts.
   - Tests keep `spring.docker.compose.enabled=false` and use Testcontainers, as today.
8. **Docs:** a README per example; `docs/examples.md` in the mkdocs nav; an "Examples" section in
   the root README (after "Durable tasks") and an `examples/` row in its Modules table; one
   CHANGELOG `[Unreleased]` Added line; one llms.txt line.
9. **Native (M9), note only.**
   - `clew-native-smoke` could later be replaced by `examples/tasks` plus `examples/secured`:
     their `@SpringBootTest` scenarios mirror its `SmokeScenarios`.
   - `examples/stdio` is the natural native stdio binary, since a CLI launch is where startup
     time matters most.
   - M9 keeps its own plan. Record this as an M9 consideration, not a change made here.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify`, with 0 noise lines.
- No warning suppression, no star imports, no FQNs.
- Tests: snake_case names with `@Nested` and `ReplaceUnderscores`, no mocks, no `Thread.sleep`.
- Examples show idiomatic Spring-native usage:
  - constructor injection, `@Bean` or `@Component`;
  - Boot properties and profiles;
  - Spring Security's own annotations, with no custom guard code;
  - no clew internals (`clew-engine`, `clew-http` and `autoconfigure` types are never imported).
- CHANGELOG `[Unreleased]`: Added only, present tense, lines ≤100 characters.
- mocapi is prior art only; ripcurl is never opened.
- SonarCloud: zero issues on the PR, so example code must be as clean as library code.
- Dev-only secrets (Keycloak client secrets) live only in the realm file, `compose.yaml`,
  `http-client.env.json` and `SecuredExampleIT` (which needs them for its token requests), each
  with a comment saying they are local-only values.

## Review Focus

1. **A user copies an example out of the repo.** Its parent no longer resolves. The README's
   standalone `pom.xml` must build on its own. Task 5 Step 3 builds a copy of `examples/http`
   with that pom in a temp dir, against the installed snapshot.
2. **Both store modules on the classpath and no profile.** `tasks` must start on the memory store,
   not fail. Task 2 has `default_profile_runs_on_the_memory_store`.
3. **A hidden tool called by name with a lesser token.** The answer must be the same as for an
   unknown tool (7a Decision 4), and its body never runs. Task 3 has
   `a_hiker_calling_close_trail_gets_unknown_tool`.
4. **A task tool for a scoped caller.** `SCOPE_` authorities exist in the task only when `scope` is
   in `clew.oauth2.identity-claims` (7a Decision 6). Task 3 has `a_ranger_survey_task_completes`.
5. **Anything printed in the stdio example.** It must reach stderr, never stdout. Task 4 has
   `stdout_carries_only_protocol_lines`.

---

### Task 1: Aggregator, test support and the `http` example

**Files:**
- Modify `pom.xml`: add `<module>examples</module>`.
- Create `examples/pom.xml`: `clew-examples`, packaging `pom`, with Decisions 1 and 3.
- Create `examples/example-test-support/`, a test-only jar (`src/main/java`) used at test scope:
  - `org/jwcarman/clew/examples/support/McpTestClient.java`;
  - `org/jwcarman/clew/examples/support/McpResponse.java`.
- Create `examples/http/`:
  - `pom.xml`;
  - `src/main/java/org/jwcarman/clew/examples/http/`: `TrailheadApp.java`, `TrailCatalog.java`,
    `Trail.java`, `Difficulty.java`, `TrailQuery.java`, `TrailTools.java`, `PermitRequest.java`,
    `TrailResources.java`, `TrailPrompts.java`;
  - `src/main/resources/application.properties`: `server.port=8093`,
    `spring.application.name=trailhead`, `clew.server.instructions=…`;
  - `src/main/resources/prompts/briefing.txt`;
  - `src/test/java/.../http/HttpExampleTest.java`;
  - `README.md`, `requests.http` and `http-client.env.json` (`{"dev": {"port": 8093}}`).

**Interfaces:**
- Produces `McpTestClient`:
  - `McpTestClient(URI endpoint)` and `McpTestClient withBearer(String token)`;
  - `McpResponse send(String method, String name, ObjectNode params)` sets `MCP-Protocol-Version`,
    `Mcp-Method` and `Mcp-Name`. It adds `_meta` client info and capabilities (elicitation plus
    the tasks extension), shaped as `MultiNodeIT.request` builds them;
  - `McpResponse callTool(String tool, Map<String, Object> arguments)`;
  - `JsonNode awaitTask(String taskId)` polls `tasks/get` until a terminal status.
- Produces `McpResponse(int status, HttpHeaders headers, JsonNode body)`, with `JsonNode result()`
  and `JsonNode error()`. When the reply is `text/event-stream`, `body` is the last `data:` event.
- Handlers in `TrailTools`:
  - `find_trails(TrailQuery query)`. `TrailQuery(@Size(max = 40) String region,
    @Positive @Max(30) Integer maxMiles, Difficulty difficulty)` gives Jakarta keywords (6c).
    It returns `List<Trail>` as structured content.
  - `plan_hike(String trailId, ClewContext ctx)` runs two journaled steps, `forecast` and
    `route`, and reports `Progress` between them.
  - `request_permit(ClewContext ctx)` elicits a `PermitRequest(String trailhead,
    @Min(1) @Max(12) int partySize, LocalDate date)`. It passes
    `ElicitOptions.create().choices("trailhead", <one Choice.of(id, name) per trail>)
    .defaultValue("partySize", 2)`. A decline returns "No permit requested."
- `TrailResources`: `@ClewResource(uri = "trails://index")` (a markdown list) and
  `@ClewResourceTemplate(uriTemplate = "trails://{id}")`.
- `TrailPrompts`: the `hike_briefing(String trailId, Optional<String> pace)` prompt, rendered
  from `prompts/briefing.txt` through `ClewPromptTemplates`.

- [ ] **Step 1: Write `HttpExampleTest`.** `@SpringBootTest(RANDOM_PORT)`, with `@Nested` classes
  `Tools`, `Resources`, `Prompts` and `Elicitation`:
  - `server_discover_names_trailhead`: `result.serverInfo.name` is `"trailhead"`, and
    `instructions` is present.
  - `find_trails_filters_by_difficulty`: `{difficulty: "EASY"}` returns exactly `heron-marsh` and
    `fernhollow-loop`.
  - `an_out_of_range_argument_is_a_tool_error`: `{maxMiles: 99}` gives `isError: true`, and the
    text names `maxMiles` (6c validation).
  - `plan_hike_runs_both_steps`: the text contains the trail name and a forecast.
  - `the_index_and_a_trail_resource_read`: `trails://index` lists four trails, and
    `trails://cinder-ridge` contains "Cinder Ridge".
  - `hike_briefing_defaults_the_pace`: with no `pace`, the message contains the template's
    default.
  - `request_permit_offers_trailheads_with_a_default`: the first call returns `input_required`.
    `requestedSchema.properties.trailhead.oneOf` has 4 entries, and `partySize.default` is 2.
  - `request_permit_completes_with_an_answer`: resending with `requestState` and
    `{trailhead: "lantern-gap", partySize: 3, date: "2027-05-01"}` returns text containing
    "Lantern Gap" and "3".
- [ ] **Step 2:** Run `./mvnw -pl examples/http -am verify`. Expected: FAIL, since the app does
  not exist yet.
- [ ] **Step 3:** Implement the support module, the handlers and the app. The README covers:
  - run with `../../mvnw spring-boot:run`;
  - the standalone pom;
  - what each handler shows;
  - how to use `requests.http` in IntelliJ, or the same requests with curl.

  `requests.http` has one request per test above, plus the elicitation round trip. Its
  `requestState` is carried with a response handler (`client.global.set`).
- [ ] **Step 4:** Run `./mvnw -Pci -pl examples/http -am verify`. Expected: PASS with 0 noise lines.
- [ ] **Step 5:** Commit as `feat(examples): examples aggregator and the http example`.

### Task 2: The `tasks` example and the examples workflow

**Files:**
- Create `examples/tasks/`:
  - `pom.xml`: the starter, `clew-task-redis`, `clew-task-jdbc`, `spring-boot-starter-data-redis`,
    `spring-boot-starter-jdbc` and `postgresql` (runtime), plus `spring-boot-docker-compose`
    (runtime, optional);
  - `compose.yaml`: `redis:7` on 6390 and `postgres:17` on 5442, each under a Compose
    `profiles:` entry of the same name;
  - `src/main/java/org/jwcarman/clew/examples/tasks/`: `TrailheadTasksApp.java` and
    `SurveyTools.java`;
  - `src/main/resources/`: `application.properties` (`server.port=8094`,
    `clew.tasks.store=memory`, `spring.docker.compose.enabled=false`),
    `application-redis.properties` and `application-jdbc.properties` (Decision 7, each setting
    `clew.tasks.store`);
  - `src/test/java/.../tasks/`: `MemoryTasksTest.java`, `RedisTasksIT.java`, `JdbcTasksIT.java`
    and `TaskScenarios.java`, the shared assertions taking an `McpTestClient`;
  - `README.md`, `requests.http` and `http-client.env.json`.
- Create `.github/workflows/examples.yml` with the license header, job `examples`, the same pinned
  checkout and setup-java SHAs as `conformance.yml`, `timeout-minutes: 30`, and Decision 1's two
  steps.

**Interfaces:**
- Consumes `McpTestClient` and `McpResponse` (Task 1).
- `SurveyTools`:
  - `survey_trail(String trailId, @Positive @Max(10) int checkpoints, ClewContext ctx)` is a
    `@ClewTask` tool. It runs one `ctx.step("checkpoint-" + n, …)` per checkpoint, each
    reporting `Progress`, and returns a `SurveyReport(String trailId, int checkpoints,
    List<String> notes)`.
  - `trail_status(String trailId)` is synchronous: a plain tool next to the task tool.

- [ ] **Step 1: Write the tests:**
  - `TaskScenarios`:
    - `survey_is_accepted_as_a_task`: the result carries a task id, and the status is `working`
      or `completed`;
    - `survey_completes_with_a_report`: `awaitTask` gives `completed`, and the structured
      `checkpoints` is 3;
    - `trail_status_answers_synchronously`.
  - `MemoryTasksTest` (`@Nested Scenarios`) runs them, and adds
    `default_profile_runs_on_the_memory_store`: the `TaskStore` bean's class simple name is the
    in-memory store's.
  - `RedisTasksIT` and `JdbcTasksIT`:
    - `@ActiveProfiles("redis")` or `("jdbc")`, with `spring.docker.compose.enabled=false` in
      test properties;
    - a `@Container @ServiceConnection` Redis (`com.redis:testcontainers-redis`) or
      `PostgreSQLContainer`;
    - the same scenarios, and `the_store_is_<redis|jdbc>`.
- [ ] **Step 2:** Run `./mvnw -pl examples/tasks -am verify`. Expected: FAIL. Then
  `./mvnw -Pci verify -f examples/pom.xml -Dexamples.skipITs=false` after an install, also red.
- [ ] **Step 3:** Implement. The README shows the three runs:
  - plain;
  - `--spring.profiles.active=redis`;
  - `jdbc`;
  - what survives a restart on each store.
- [ ] **Step 4:** Run `./mvnw -Pci -pl examples/tasks -am verify`. Expected: PASS, with the ITs
  skipped. Then the workflow's two commands locally. Expected: PASS with both ITs run.
- [ ] **Step 5:** Commit as `feat(examples): the tasks example over memory, Redis and JDBC`, then
  `ci: build the examples and run their container ITs`.

### Task 3: The `secured` example (OAuth2 resource server and `@PreAuthorize`)

**Files:**
- Create `examples/secured/`:
  - `pom.xml`: the starter, `clew-oauth2`, `spring-boot-starter-oauth2-resource-server`, and at
    test scope `testcontainers-keycloak` plus `nimbus-jose-jwt` if 7a/M7 tests need it (check);
  - `keycloak/trailhead-realm.json`. It is original content and keeps the `basic` client scope.
    It has client scopes `trails:read` and `trails:write`, and an audience mapper to
    `http://localhost:8095/mcp`. Its two client-credentials clients are `trailhead-hiker`
    (`trails:read`) and `trailhead-ranger` (both scopes). `keycloak/` is added as a
    `<testResource>`;
  - `compose.yaml`: Keycloak `26.8.3` (the `KeycloakIT` image) on 8096 with `--import-realm` and
    `KC_HOSTNAME=http://localhost:8096`;
  - `src/main/java/org/jwcarman/clew/examples/secured/`: `TrailheadSecuredApp.java` and
    `RangerTools.java`;
  - `src/main/resources/application.properties`:
    - `server.port=8095`;
    - `spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8096/realms/trailhead`;
    - `clew.oauth2.resource=http://localhost:8095/mcp`;
    - `clew.oauth2.scopes=trails:read,trails:write`;
    - `clew.oauth2.identity-claims=scope,azp`;
  - `src/test/java/.../secured/`: `SecuredExampleTest.java` (no Docker) and `SecuredExampleIT.java`;
  - `README.md`, `requests.http`, and `http-client.env.json` with the dev secrets commented as
    local-only.

**Interfaces:**
- Consumes `McpTestClient.withBearer` (Task 1).
- `RangerTools`:
  - `trail_report(String trailId, ClewContext ctx)` is
    `@PreAuthorize("hasAuthority('SCOPE_trails:read')")`. It returns the report signed with
    `ctx.identity().claims().get("azp")`.
  - `close_trail(String trailId, String reason)` is
    `@PreAuthorize("hasAuthority('SCOPE_trails:write')")`.
  - `survey_trail(String trailId, ClewContext ctx)` is `@ClewTask` with
    `@PreAuthorize("hasAuthority('SCOPE_trails:write')")`, checked at acceptance (7a Decision 7),
    with one step.
- No `SecurityFilterChain` of the example's own: clew's default chain is the idiomatic minimum,
  and the README links to "Your own filter chain".

- [ ] **Step 1: Write the tests:**
  - `SecuredExampleTest` (the issuer is never contacted, because Boot's issuer decoder is lazy;
    the implementer confirms):
    - `an_anonymous_call_is_challenged`: 401, and `WWW-Authenticate` contains
      `resource_metadata=`;
    - `the_protected_resource_metadata_names_the_scopes`:
      `GET /.well-known/oauth-protected-resource/mcp` lists `trails:read` and `trails:write`.
  - `SecuredExampleIT`: a `KeycloakContainer` with `trailhead-realm.json`. The issuer comes in
    through `@DynamicPropertySource`, and tokens are fetched by client credentials. Its `@Nested`
    classes are `Hiker` and `Ranger`:
    - `a_hiker_sees_only_trail_report`: `tools/list` names are exactly `[trail_report]`;
    - `a_hiker_calling_close_trail_gets_unknown_tool`: the error equals the error for
      `no_such_tool` (code -32602), with only the tool name differing in the message;
    - `a_ranger_sees_all_three_tools`;
    - `a_ranger_closes_a_trail`;
    - `a_ranger_survey_task_completes`: `awaitTask` gives `completed`;
    - `trail_report_is_signed_by_the_client`: the text contains `trailhead-ranger`.
- [ ] **Step 2:** Run both, red.
- [ ] **Step 3:** Implement. The README covers:
  - `mvn spring-boot:run` (Boot's Compose support starts Keycloak; no `docker compose up`);
  - getting a token, with the requests in `requests.http` (token requests store `{{token}}`);
  - what each caller sees;
  - why `scope` is in `identity-claims`;
  - stopping the app stops Keycloak (`spring.docker.compose.lifecycle-management`).
- [ ] **Step 4:** Run `./mvnw -Pci -pl examples/secured -am verify`, then the examples workflow
  commands. Expected: PASS.
- [ ] **Step 5:** Commit as `feat(examples): the secured example with Keycloak and @PreAuthorize`.

### Task 4: The `stdio` example

**Files:**
- Create `examples/stdio/`:
  - `pom.xml`: `clew-stdio-spring-boot-starter` (artifact name as M8 shipped it) and
    `spring-boot-maven-plugin` `repackage`;
  - `src/main/java/org/jwcarman/clew/examples/stdio/`: `TrailheadStdioApp.java` and
    `TrailTools.java`. The latter has `find_trails` and `request_permit` (elicitation without
    `ElicitOptions`), and one `log.info` per call to show logs reaching stderr;
  - `src/main/resources/application.properties`: `spring.main.banner-mode=off` stays unset, to
    show the guard;
  - `src/test/java/.../stdio/StdioExampleTest.java`;
  - `README.md` with the Claude Desktop / Claude Code `mcpServers` JSON for `java -jar …`, and
    `requests.jsonl` (one JSON-RPC line per request, for `cat requests.jsonl | java -jar …`). It
    replaces `requests.http`, since stdio has no HTTP. The README says so.

**Interfaces:**
- No test-support dependency. The test reads lines with plain JDK streams and parses them with
  `JsonMapper`.

- [ ] **Step 1: Write `StdioExampleTest`.** It starts the app as a subprocess (Decision 4), with
  stdout and stderr read on separate threads:
  - `server_discover_answers`;
  - `find_trails_returns_trails`;
  - `request_permit_round_trips_with_request_state`;
  - `stdout_carries_only_protocol_lines`: every stdout line parses as JSON-RPC 2.0, and the
    `log.info` text appears on stderr;
  - `closing_stdin_ends_the_process_with_code_0` (Awaitility up to 30 s).
- [ ] **Step 2:** Run it, red.
- [ ] **Step 3:** Implement. Then run `cat requests.jsonl | java -jar target/*.jar` once, and see
  one response line per request.
- [ ] **Step 4:** Run `./mvnw -Pci -pl examples/stdio -am verify`. Expected: PASS.
- [ ] **Step 5:** Commit as `feat(examples): the stdio example`.

### Task 5: Docs and the gate

**Files:**
- Create `docs/examples.md`: one section per example (what it shows, how to run it, a link to its
  README on GitHub) and the port table.
- Modify `mkdocs.yml`: in the nav, `- Examples: examples.md` after Home.
- Modify `README.md`:
  - an "Examples" section after "Durable tasks", with a four-row table;
  - a Modules row: `examples/` | Runnable example apps (not published).
- Modify `CHANGELOG.md` `[Unreleased]` Added: "Example apps under `examples/`: http, tasks,
  secured and stdio, each with a README and requests." (≤100 chars per line).
- Modify `llms.txt`: one line pointing at `examples/`.

- [ ] **Step 1:** Write the docs. Run `mkdocs build --strict` (with the venv from
  `docs/requirements.txt`). Expected: no warnings.
- [ ] **Step 2:** Commit as `docs(examples): examples page, README section and changelog`.
- [ ] **Step 3: Gate, verify.**
  - In a detached worktree of the branch head: `./mvnw -Pci clean verify`. Expected: BUILD
    SUCCESS, 0 noise lines.
  - Check that every `<module>` in `examples/pom.xml` appears in `examples.yml`'s step 1 list.
  - Then the two `examples.yml` commands. Expected: all ITs pass.
  - Copy `examples/http` to a temp dir with its README's standalone pom and run `mvn -q verify`
    against the installed snapshot. Expected: PASS (Review Focus 1).
- [ ] **Step 4: Gate, by hand.** Run each example once and send every request in its `.http` or
  `.jsonl` file:
  - http on 8093;
  - tasks on 8094: memory, then `redis`, then `jdbc`;
  - secured on 8095 (`spring-boot:run` starts Keycloak through Compose);
  - stdio over a pipe.

  Check each response against the README. Stop only the processes and containers you started
  (by PID; Boot's Compose support stops the containers it started). Never touch other ports or containers.
- [ ] **Step 5: Review.**
  - One Opus whole-branch review, given the diff and this plan, not a verdict.
  - One fix wave for its findings, then an Opus re-review of the fixes.
- [ ] **Step 6: Sonar.** Open a draft PR. Wait for SonarCloud. Expected: 0 issues on new code
  (secrets, duplication and test smells included); fix and push until it is 0.
- [ ] **Step 7:** Merge to `main` and push (standing OK). Tell James:
  - to add `examples` as a required check;
  - Decision 9's M9 note.
