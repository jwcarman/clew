# clew-conformance

A small Spring Boot app built on the clew starter, and a script that runs the official
[MCP conformance suite](https://github.com/modelcontextprotocol/conformance) against it on the
JVM. The module is never published.

## Running it

From the repository root (or anywhere: the script finds the root itself):

```bash
clew-conformance/run-conformance.sh
```

CI runs the same script on every pull request and on every push to `main`
(`.github/workflows/conformance.yml`, job `conformance`), uploading the app log when it fails.

You need a JDK, Node.js with `npx`, `curl`, network access the first time (to fetch the suite),
and port 8081 free. The script:

1. builds the app (`./mvnw -q -pl clew-conformance -am package -DskipTests`);
2. starts it with `java -jar` on port 8081, logging to
   `clew-conformance/target/conformance-app.log`, and waits up to 60 seconds for it to answer;
3. runs the suite against `http://127.0.0.1:8081/mcp`:
   ```bash
   npx @modelcontextprotocol/conformance@0.2.0 server \
     --url http://127.0.0.1:8081/mcp \
     --spec-version 2026-07-28 \
     --expected-failures clew-conformance/expected-failures.yaml
   ```
4. runs the draft suite against the same server (`--suite draft --expected-failures
   clew-conformance/expected-failures-draft.yaml`);
5. runs the ten scenarios of the tasks extension (`io.modelcontextprotocol/tasks`, SEP-2663)
   against the same server, one `--scenario` at a time and without `--spec-version`, each with
   `--expected-failures clew-conformance/expected-failures-tasks.yaml`;
6. runs the three scenarios of the Skills extension (`io.modelcontextprotocol/skills`, SEP-2640),
   `sep-2640-skills-enumeration`, `sep-2640-skills-manifest` and `sep-2640-skills-directory`, the
   same way, each with `--expected-failures clew-conformance/expected-failures-skills.yaml`;
7. stops the app, however the run ends, and exits non-zero if any pass failed, reporting all four
   statuses and naming any tasks or Skills scenario that failed.

The app seals its `requestState` tokens with `clew.encryption.active-key`. The script
generates a fresh key for each run (`openssl rand -base64 32`) and passes it as
`CLEW_ENCRYPTION_ACTIVE_KEY`, which Spring's relaxed binding maps to that property; set the
variable first to use your own. No key is committed.

The suite version is pinned to **0.2.0**. Changing it is a deliberate step: new suite
versions add and change scenarios.

To run the app on its own, for example to point one scenario at it:

```bash
./mvnw -q -pl clew-conformance -am package -DskipTests
CLEW_ENCRYPTION_ACTIVE_KEY=$(openssl rand -base64 32) \
  java -jar clew-conformance/target/clew-conformance-*.jar
npx @modelcontextprotocol/conformance@0.2.0 server \
  --url http://127.0.0.1:8081/mcp --spec-version 2026-07-28 --scenario tools-list
```

`npx @modelcontextprotocol/conformance@0.2.0 list --server --spec-version 2026-07-28`
lists every server scenario.

## The app

`ConformanceApp` registers the tools the suite's tools scenarios call, under the names the
suite expects (`test_simple_text`, `test_image_content`, `test_audio_content`,
`test_embedded_resource`, `test_multiple_content_types`, `test_error_handling`,
`test_tool_with_progress`), as ordinary `@ClewTool` methods. `test_header_param` mirrors its
`region` argument into the `Mcp-Param-Region` header with `@ClewParam(header = "Region")`, for
the `http-custom-header-server-validation` scenario (SEP-2243). clew checks such headers by
the advertised schema type, and rejects an `Mcp-Param-*` header sent more than once on any message
(request or notification), which is stricter than the spec.

`JsonSchemaTool` holds `json_schema_2020_12_tool`, whose input schema uses keywords no Java
signature produces (`allOf`, `if`/`then`/`else`, `$anchor`). It is an ordinary bean too: its
`@ClewTool(inputSchema = ...)` names the JSON resource
`org/jwcarman/clew/conformance/json-schema-2020-12-tool.json`, which clew advertises unchanged.

`ConformancePrompts` holds the prompts the suite's prompts scenarios get, as ordinary
`@ClewPrompt` methods (`test_simple_prompt`, `test_prompt_with_arguments`,
`test_prompt_with_embedded_resource`, `test_prompt_with_image`), returning the messages the
scenario texts give.

`ConformanceResources` holds the resources the suite's resources scenarios read, as ordinary
`@ClewResource` methods: `test://static-text` (`text/plain`, the scenario's text) and
`test://static-binary` (`image/png`, the 1x1 PNG of `ConformanceTools`, returned as bytes),
and the `@ClewResourceTemplate` `test://template/{id}/data` (`application/json`, the scenario's
JSON with the `id` substituted).

`ConformanceCompletions` holds the one `@ClewCompletion` the `completion-complete` scenario
asks for: argument `arg1` of `test_prompt_with_arguments`, answering with those of the scenario
text's values (`paris`, `park`, `party`) that start with the partial value.

`ConformanceElicitation` holds the tools and prompt of the `input-required-result-*` scenarios and
`server-stateless`'s streaming check, which ask the user through `ClewToolContext.elicit` and take the
accepted value with `orElseThrow()`:
`test_input_required_result_elicitation`, `..._request_state`, `..._multi_round`,
`..._tampered_state`, `test_streaming_elicitation` and the prompt
`test_input_required_result_prompt`.
Its answers are plain records, bound through the application's mapper.

`src/main/resources/skills/conformance-fixture/` is the skill the `sep-2640-*` scenarios read,
served from the default `clew.skills.locations` (`classpath*:skills/`). Its frontmatter carries
every optional field (`license`, `compatibility`, `allowed-tools`, and `metadata` with
`author`, `version` and `build`), so the suite's own YAML parser has more than two strings to
compare, and its `reference/` subfolder is what `sep-2640-skills-directory` descends into.

`ConformanceTasks` holds the tools of the `tasks-*` scenarios. `greet` is an ordinary tool. The
others are `@ClewTask` tools, which become tasks at their first `ClewToolContext.step`:

- `slow_compute` works inside its `compute` step for `seconds` seconds (none for `0`); a
  `tasks/cancel` while it runs settles the task `cancelled`, and the sleep ends when the execution
  is interrupted;
- `failing_job` (`required = true`) works for about a second, then throws `ClewToolException`, so
  its task completes with `isError: true`;
- `protocol_error_job` throws `ClewProtocolException` (code -32000) inside a step, so its task
  fails with that error;
- `confirm_delete` looks its file up in a step, then asks for confirmation, so the task waits in
  `input_required` until `tasks/update` answers;
- `multi_input` takes a step, then asks two questions one after the other;
- `test_tool_with_task` (`required = true`) asks for `user_name` in an ordinary
  `input_required` round, then steps, so its second round creates the task, whose result greets
  the name.

## Expected failures

`expected-failures.yaml` lists the scenarios of the active suite that fail, each with its reason,
either as a whole scenario or, as `scenario:check-id`, as one check, so that the other checks of
that scenario stay gated. The suite fails on any failure not listed.

The list must only shrink: the suite also fails when a listed scenario starts passing, so a stale
entry cannot linger. Discovery, tools, header, error and transport scenarios are never listed.

`expected-failures-draft.yaml` does the same for the draft pass. Suite 0.2.0's draft suite is
empty, so the file is `server: []`.

`expected-failures-tasks.yaml` does the same for the tasks pass, listing checks as
`scenario:check-id`.

`expected-failures-skills.yaml` does the same for the Skills pass, listing the checks that fail
or warn as `scenario:check-id`.

### Known gaps (suite 0.2.0)

All 37 active scenarios run; 105 checks pass and 7 fail, every one of them listed:

- `input-required-result-basic-sampling`, `-basic-list-roots`, `-multiple-input-requests` and
  `-capability-check`: they need Sampling or Roots, deprecated under SEP-2577. Deprecated
  features are not implemented.
- `server-stateless`, three checks: `sep-2575-server-rejects-undeclared-capability` and
  `sep-2575-missing-capability-http-400` need sampling (deprecated, as above), and
  `sep-2575-server-no-log-without-loglevel` needs logging, also deprecated under SEP-2577 and
  not implemented.

The tasks pass runs all ten `tasks-*` scenarios; 43 checks pass and 1 fails, listed:

- `tasks-mrtr-input:tasks-mrtr-partial-fulfillment`: it needs two input requests pending at once.
  clew asks for one input at a time, so a task waits on one pending request per round.

`tasks-status-notifications` has no checks: `notifications/tasks` is optional and clew does not
send it.

The Skills pass runs all three `sep-2640-*` scenarios; 43 checks pass and 2 warn, listed:

- `sep-2640-skills-manifest:sep-2640-skillmd-metadata-name` and
  `sep-2640-skills-manifest:sep-2640-skillmd-metadata-description`: Skill files are not in
  `resources/list`: ext-skills v0.1.0 gives `resources/list` no role for skills, and the host's
  verified skill-loading path should be the only way skills are found. The suite can only see a
  SKILL.md's Resource name and description there, so these two SHOULD checks warn. clew sets both
  name and description; a directory read shows them. Listed until
  [modelcontextprotocol/conformance#645](https://github.com/modelcontextprotocol/conformance/issues/645).

## The other suites

Without `--suite`, the suite runs its *active* scenarios, which is the first pass above. The
*pending* suite (`--suite pending`) holds scenarios the suite itself does not yet treat as
settled, and is not part of the gate. The *draft* suite (`--suite draft`) holds requirements
newer than 2026-07-28; it is the second pass of the script, gated by
`expected-failures-draft.yaml`.

Extension scenarios are not on the spec timeline, so the suite skips them at
`--spec-version 2026-07-28`. The script's third pass runs the tasks extension's scenarios by name,
gated by `expected-failures-tasks.yaml`, and its fourth the Skills extension's, gated by
`expected-failures-skills.yaml`.
