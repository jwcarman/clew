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
3. runs the suite against `http://localhost:8081/mcp`:
   ```bash
   npx @modelcontextprotocol/conformance@0.2.0-alpha.10 server \
     --url http://localhost:8081/mcp \
     --spec-version 2026-07-28 \
     --expected-failures clew-conformance/expected-failures.yaml
   ```
4. stops the app, however the run ends, and exits with the suite's status.

The suite version is pinned to **0.2.0-alpha.10**. Changing it is a deliberate step: new suite
versions add and change scenarios.

To run the app on its own, for example to point one scenario at it:

```bash
./mvnw -q -pl clew-conformance -am package -DskipTests
java -jar clew-conformance/target/clew-conformance-0.1.0-SNAPSHOT.jar
npx @modelcontextprotocol/conformance@0.2.0-alpha.10 server \
  --url http://localhost:8081/mcp --spec-version 2026-07-28 --scenario tools-list
```

`npx @modelcontextprotocol/conformance@0.2.0-alpha.10 list --server --spec-version 2026-07-28`
lists every server scenario.

## The app

`ConformanceApp` registers the tools the suite's tools scenarios call, under the names the
suite expects (`test_simple_text`, `test_image_content`, `test_audio_content`,
`test_embedded_resource`, `test_multiple_content_types`, `test_error_handling`,
`test_tool_with_progress`), as ordinary `@ClewTool` methods. `test_header_param` mirrors its
`region` argument into the `Mcp-Param-Region` header with `@ClewParam(header = "Region")`, for
the draft `http-custom-header-server-validation` scenario (SEP-2243). clew checks such headers by the
advertised schema type, and rejects an `Mcp-Param-*` header sent more than once on any message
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

## Expected failures

`expected-failures.yaml` lists the scenarios of the active suite that fail because clew does not
implement them yet, each with the roadmap milestone that will
(`docs/superpowers/plans/2026-12-17-clew-roadmap.md`). Milestone 2 implemented every active
scenario, so the list is empty (`server: []`) and the suite fails on any failing scenario. Were an
entry added later, the suite would fail only on *unexpected* failures.

The list must only shrink. When a milestone lands, delete its entries: the suite also fails when
a listed scenario starts passing, so a stale entry cannot linger. Discovery, tools, header,
error and transport scenarios belong to milestone 1 and are never listed.

## The other suites

Without `--suite`, the suite runs its *active* scenarios, which is the gate above. The *pending*
and *draft* suites (`--suite pending`, `--suite draft`) hold scenarios the suite itself does not
yet treat as settled, and are not part of the gate.

### Known draft-suite gaps

Found by running `--suite draft` and `--suite pending` against this app at the end of milestone 2
(suite 0.2.0-alpha.10):

- `--suite pending`: all three scenarios pass (`json-schema-2020-12` 7/7,
  `http-header-validation` 13/13, `http-custom-header-server-validation` 9/9).
- `--suite draft` (56 passed, 14 failed): `caching`, `http-header-validation`,
  `http-custom-header-server-validation` and `sep-2164-resource-not-found` pass. What still fails:
  - `server-stateless` (21 passed, 4 failed): the 4 checks are "not testable" because the app lists
    none of the suite's diagnostic tools (`test_missing_capability`, `test_streaming_elicitation`,
    `test_logging_tool`). The missing-capability and elicitation ones belong to milestone 3
    (elicitation); no milestone owns logging yet.
  - `input-required-result-*` (basic-elicitation, basic-sampling, basic-list-roots,
    request-state, multiple-input-requests, multi-round, non-tool-request, result-type,
    tampered-state, capability-check): elicitation through `input_required` results and
    `requestState`, milestone 3. The scenarios `missing-input-response`, `ignore-extra-params`,
    `validate-input` and `unsupported-methods` pass.
