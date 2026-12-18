# clew milestone 2: remaining primitives — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A clew server offers prompts, resources, resource templates and completions alongside
tools, reports progress over the SSE path, and passes every active conformance scenario on the
JVM, checked in CI, with `expected-failures.yaml` holding no milestone 2 entry.

**Architecture:**
- **Transport first.** Every servlet header and status write moves to the container thread through
  a `DeferredResult<ResponseEntity<ResponseBodyEmitter>>` hand-off (final review I3), before
  progress builds on the SSE path.
- **One handler model.** `ToolSignature`'s parameter derivation, `ToolInvoker` and
  `ToolArgumentResolver` become a shared `HandlerMethod` / `HandlerInvoker` in
  `org.jwcarman.clew.engine.handler`. Tools, prompts, resources, templates and completions all bind
  through it, and receive a `ClewContext` parameter for progress and cancellation.
- **One package per primitive**, shaped like `engine.tool`: a signature, a registered entry, a
  registry, a result mapper and a handlers class that registers its JSON-RPC methods with the
  `MethodRegistry`. The autoconfigure scanner finds all five annotations in one pass.
- **Protocol errors are user API.** `ProtocolError` (a new `TranslatedError` permit) and
  `ClewProtocolException` in `clew-api` replace the unsupported "throw the engine's
  `ClewException`".

**Tech Stack:** unchanged from M1: Java 25, Spring Boot 4.2.1 (BOM), Jackson 3, oss-parent 1.2.0,
methodical 0.14.0 (0.15.0 if released and simpler, Task 4), Specular 0.6.0, victools 5.0.0,
networknt json-schema-validator 3.0.9 (tests), `@modelcontextprotocol/conformance` 0.2.0-alpha.10.

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md).
Read §2, §5, §6, §7, §9.4, §9.5, §10 and §15 before starting.
**Roadmap:** [`2026-12-17-clew-roadmap.md`](2026-12-17-clew-roadmap.md) (row 2).
**Binding inputs:** [`2026-12-18-clew-m2-carryovers.md`](2026-12-18-clew-m2-carryovers.md) (every item
maps to a task below; see the carry-over table) (its last section holds the I3 detail from the M1 final review).
**Protocol authority:** `clew-model/src/test/resources/mcp/schema.json` (MCP 2026-07-28, tag commit
in `SOURCE.md`) and the conformance suite's scenario texts.

## Decisions (accepted by James, 2026-12-18)

The design leaves these open. James accepted every recommendation below on 2026-12-18; the tasks are
written to them. Decision 7 still depends on the spec-text check at the start of Task 6.

1. **Annotation names and attributes** (design §5, §7 name the annotations only):
   `@ClewPrompt(name, title, description)`; `@ClewResource(uri, name, title, description, mimeType)`;
   `@ClewResourceTemplate(uriTemplate, name, title, description, mimeType)`;
   `@ClewCompletion(prompt | resourceTemplate, argument)`. `@ClewParam` is reused for prompt
   arguments, template variables and completion context. Empty `name` means the method name in
   kebab-case, as for tools. New attributes on existing annotations: `@ClewTool(inputSchema = "<classpath
   resource>")` (carry-over 6) and `@ClewParam(header = "<Name>")` for SEP-2243 (carry-over 7).
2. **User-throwable protocol error** (carry-over 4): `record ProtocolError(int code, String message,
   Object data) implements TranslatedError` with `of(code, message)`, `invalidParams(message)`,
   `resourceNotFound(uri)` and `withData(data)`, plus `ClewProtocolException(ProtocolError)`. Codes
   clew owns are rejected at construction: -32700, -32600, -32601, -32603, -32020, -32021, -32022.
   A translator may now return either permit. Outside tools (prompts, resources, completions) a
   `ToolError` or `ClewToolException` means nothing, so it is treated as any other exception:
   -32603 "Internal error" plus a WARN that says to throw `ClewProtocolException`.
3. **`ClewContext` is a method parameter** (not a `ScopedValue`): any handler may declare one;
   it is never an argument and never in a schema. It has `progress(Progress)` and `isCancelled()`
   now; `step` and `elicit` arrive in M3.
4. **Progress shape** obeys the house rule (no adjacent same-typed parameters with one optional):
   `ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"))`. Without a
   `progressToken` in the request, `progress` does nothing. A value not greater than the previous
   one is dropped with one WARN per request (the spec says progress increases); it never fails the
   handler.
5. **Ruling 9 stays** (carry-over 1 asks to revisit): `progress` works only on the handler's own
   thread and throws `IllegalStateException` elsewhere. A thread-safe sink would need a lock on the
   request path. Revisit in M4, where task progress goes through the store instead.
6. **I3 approach:** option (a) of the final review, always as
   `DeferredResult<ResponseEntity<ResponseBodyEmitter>>`, so one generic type serves the JSON and
   SSE shapes and Spring routes it to the emitter handler.
7. **`_meta` validation** (carry-over 7): a request without `_meta`, without
   `io.modelcontextprotocol/protocolVersion` or without `io.modelcontextprotocol/clientCapabilities`
   (an object) gets -32602 with **HTTP 400**, rejected before dispatch. This reverses Ruling 10's
   HTTP 200, as the draft `server-stateless` scenario asks; Task 6 step 1 checks the 2026-07-28
   spec text first and stops for you if the text disagrees.
8. **`notifications/cancelled`** (carry-over 8): honoured only when the caller is authenticated
   (the servlet `Principal`'s name, until M6 brings issuer and subject) and the request id was
   issued by the same principal on this node. Anonymous cancels are ignored at DEBUG, since request
   ids are small integers any client could guess. A cancelled exchange ends with **HTTP 204** on
   the JSON path, or with the end of the stream on the SSE path, and no JSON-RPC response. The
   in-flight map this needs is the one documented exception to the statelessness constraint.
9. **String-sourced parameters** (prompt arguments, template variables, completion values;
   amended by James, 2026-12-18): converted from the string by a `StringConverter` seam in
   clew-engine — `boolean canConvert(Type target)`, `Object convert(String value, Type target)`.
   The engine's default handles the "normal" types: `String`, primitives and wrappers, enums,
   `UUID`, `URI`, `BigInteger`, `BigDecimal`, the `java.time` value types, and `Optional` of any of
   them. Autoconfigure supplies a Spring implementation backed by Boot's
   `ApplicationConversionService` with every `Converter`, `GenericConverter` and `Formatter` bean
   added (as Boot does for MVC), so app converters work like `@PathVariable`. The bean is a seam
   (`@ConditionalOnMissingBean`). Startup fails naming the parameter when `canConvert` is false;
   a value that fails to convert gets -32602 naming the argument or variable. Tool arguments stay
   JSON, bound by the application's Jackson mapper (Decision 14), as `@RequestBody` is in MVC.
10. **Return types.** Prompt: `String`, any `ContentBlock`, `PromptMessage`, `List<PromptMessage>`,
    `GetPromptResult`. Resource and template: `String`, `byte[]`, any `ResourceContents`,
    `List<? extends ResourceContents>`, `ReadResourceResult`. Completion: `List<String>`,
    `CompleteResult`. Anything else fails startup. A resource or template returning `null` means
    "not found" (-32602, `data.uri`, per SEP-2164); a prompt or completion returning `null` is a
    handler failure.
11. **URI templates** (amended by James, 2026-12-18): RFC 6570 simple variables (`{name}`) plus
    reserved expansion (`{+name}`); any other operator, modifier or list fails startup. `{name}`
    matches one or more characters other than `/`, `?` and `#`; `{+name}` also matches `/` (so it
    can capture a multi-segment path) but never `?` or `#`. Every value is percent-decoded. A read
    tries the static resources first, then templates by most literal characters, then fewer
    `{+name}` variables, then registration order. Two templates that differ only in variable names
    fail startup. Spring's `UriTemplate` (7.1.1) was checked first: it treats `{+path}` as a
    variable named `+path` that stops at `/` and does not decode, and `PathPattern` covers HTTP
    paths only, so clew keeps its own matcher.
12. **Capability means handlers:** a primitive's JSON-RPC methods are registered only when it has
    an entry, and the discover capability is advertised exactly then. This now applies to tools too:
    `tools/list` on a server with no tools becomes -32601 (it is 200 with an empty list in M1).
13. **Cursors:** clew never issues one, so any `cursor` on a `*/list` request gets -32602 "Invalid
    cursor" (tools included).
14. **The application mapper binds** (carry-over 5; amended by James, 2026-12-18): there is no
    `clew.binding.mapper` property. Argument binding, structured results, error details,
    `ProtocolError.data` and the schema generator always use the application's `JsonMapper` bean
    (Boot's auto-configured one); with no such bean, a plain default `JsonMapper`. The schema
    generator is built from that mapper (its naming strategy, annotations introspection and
    modules), so the advertised schema matches what binding accepts. The JSON-RPC wire always keeps
    clew's own mapper. A custom serializer the generator cannot see is documented: annotate the
    type or supply `@ClewTool(inputSchema)`.
15. **Completions:** more than 100 values are cut to 100 with `hasMore: true` and `total` set; a
    known argument without a completer gets an empty list; an unknown prompt, template or argument
    gets -32602.
16. **HTTP 415** (carry-over 10): a missing or non-JSON `Content-Type` (parameters such as
    `charset` allowed) is rejected after the Accept and Origin checks.
17. **Origin rule, one source** (carry-over 13): `ClewHttpSettings` keeps the only check.
    `ClewProperties` stops validating origins, and `ClewHttpAutoConfiguration.toSettings` rethrows
    the settings' message prefixed with `clew.http.allowed-origins`.

## Global Constraints

Carried from M1 (verbatim where possible):
- **Clean authorship (design §15).** Never open any file under `~/IdeaProjects/mocapi` or
  `~/IdeaProjects/ripcurl`, or their GitHub repos. Inputs: the MCP 2026-07-28 spec
  (`schema.json`/`schema.ts` at the `2026-07-28` tag), the conformance suite, the design doc and
  this plan. Reading methodical and Specular sources as dependencies is allowed.
- **Protocol:** `2026-07-28` only. Reject any other version, implement nothing deprecated (Roots,
  Sampling, Logging), handle no sessions. Resource subscriptions are not implemented.
- **Build:** groupId `org.jwcarman.clew`, packages `org.jwcarman.clew.*`; license header owner
  `James Carman`, Apache 2.0; parent `org.jwcarman:oss-parent:1.2.0`, `java.release` 25;
  `spring-boot-dependencies` 4.2.1 imported.
- **Every build must pass `./mvnw -Pci verify`** (`-Xlint:all -Werror`, Spotless, license headers,
  `dependency:analyze` with no warnings). No new `dependency:analyze` ignore of any kind.
- **Never suppress a warning** (no `@SuppressWarnings`, no `-Xlint:-x`). **No star imports**
  (regular, static or build-config). **No fully-qualified class names in code**; import instead.
  Zero SonarCloud issues.
- **Tests:** snake_case method names, `@DisplayNameGeneration(ReplaceUnderscores.class)`, grouped
  with `@Nested`; JUnit 5 and AssertJ; no mocking frameworks; a lambda passed to
  `assertThatThrownBy` makes exactly one throwing call.
- **TDD:** each behaviour gets a failing test first (superpowers:test-driven-development); a
  refactor keeps the suite green at each step.
- **Pristine test output:** no WARN, ERROR or stack trace in a test run unless the test captures
  it with a logback `ListAppender` and asserts it; restore logger levels.
- **Commits:** the message ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
  Commit only when the task says so; never push unless James asks.
- **Public API (design §2):** `clew-api` and `clew-model` are the semver contract; every other
  package says "Internal" in its `package-info.java`. A new public factory is `of(required fields
  only)` plus copy-returning `withX(...)` withers; message-first unless a required non-String code comes first (as in `ProtocolError.of(code, message)`); no two adjacent parameters of the
  same type where one is optional. New engine packages get a `package-info.java` with the M1
  internal wording; supported override points are named in their class Javadoc.
- **Seams:** `@ConditionalOnMissingBean` only on the named seams (`ToolRegistry`,
  `ExceptionTranslators`, `ClewHttpSettings`). New beans (registries, handlers) have none.
- **Lean, fast:** no reflection, schema generation or template parsing on the request path; no
  locks on the request path.
- **Statelessness:** no engine or transport bean field holds per-request or per-client state,
  except the in-flight request map of Task 7 (it only points at running threads; losing it loses
  nothing but a cancel).
- **Two mappers:** clew's own `JsonMapper` writes the JSON-RPC wire and the `clew-model` records,
  always. The binding mapper (the application's `JsonMapper`, Task 15) binds arguments, serializes user
  values (structured results, error details, `ProtocolError.data`) and drives the schema generator.
- **Spec-defined values:** every wire name and code comes from `schema.json` or the conformance
  scenario text. Never invent one.

## Review Focus

Inputs a user will hit that no feature test naturally covers. Each line's test is added to the
owning task.

1. **The SSE switch must not look like a disconnect.** After I3, Spring completes the
   `DeferredResult` as soon as the sink hands it the emitter; if that completion callback closes the
   request, every streaming handler is interrupted mid-call. Expect a handler that notifies, sleeps
   and notifies again to finish uninterrupted. *Tasks 1 and 8.*
2. **Progress without a token, or out of order.** A tool that calls `progress` when the request has
   no `progressToken` must still answer plain `application/json`; a repeated or decreasing value
   must not fail the tool. *Task 8.*
3. **Awkward resource URIs.** `test://template/a%2Fb/data` binds `a/b`; `test://template//data`
   matches nothing and is "Resource not found" (-32602 with `data.uri`); a URI that is both a static
   resource and a template match returns the static one; a URI with a malformed `%` escape is not
   found, never a 500. *Task 12.*
4. **A non-clew exception from a prompt, resource or completer.** Expect -32603 "Internal error"
   with no exception text on the wire and one WARN naming the handler; a `ClewToolException` thrown
   from a prompt gets the same plus a hint to throw `ClewProtocolException`. *Tasks 5 and 10.*
5. **A cancel for someone else's request.** A `notifications/cancelled` from another principal, or
   an anonymous one, for a request id in flight must not interrupt it. *Task 7.*

## Carry-over map

| Carry-over (m2-carryovers.md) | Task |
|---|---|
| 1 I3 transport hand-off; Ruling 9 | 1 (Decisions 5, 6) |
| 2 Progress through SSE | 8 |
| 3 Prompts, resources, templates, completions | 9–13 |
| 4 User-throwable protocol exception | 5 |
| 5 Application-mapper seam | 15 |
| 6 User-supplied input schema | 14 |
| 7 Draft-suite gaps (`_meta` 400, `clientCapabilities`, SEP-2243) | 6, 14 |
| 8 `notifications/cancelled`; notification version check | 7, 6 |
| 9 Conformance in CI | 3 |
| 10 HTTP 415 | 6 |
| 11 `@Nested` cleanup | 2 |
| 12 Schema test-jar (`SpecSchema`) | 2 |
| 13 Origin rule duplication | 16 |
| 14 Optional-HTTP isolation proof | 16 |
| 15 README/Javadoc promises | 5, 8, 14, 17 |
| 16 methodical 0.15.0 | 4 |

---

## File structure

New and changed files only. Paths under `src/main/java/org/jwcarman/clew/` unless noted.

```
clew-api/        api/ClewContext, Progress, ProtocolError, ClewProtocolException,
                     ClewPrompt, ClewResource, ClewResourceTemplate, ClewCompletion   (new)
                     TranslatedError (+permit), ClewTool (+inputSchema), ClewParam (+header)
clew-model/      model/Prompt, PromptArgument, PromptMessage, GetPromptResult, ListPromptsResult,
                     Resource, ResourceTemplate, ListResourcesResult,
                     ListResourceTemplatesResult, ReadResourceResult, CompleteResult,
                     ProgressNotificationParams                                       (new)
                     ResourceLink (+factory, withers)
                 src/test/java/.../model/SpecSchema  (in the test-jar)
clew-engine/     engine/RequestMeta, ProtocolVersions                                 (new)
                     RequestContext, ClewEngine, ResponseSink (+cancelled)            (changed)
                 engine/handler/      HandlerMethod, HandlerParameter, HandlerInvoker,
                                      ArgumentException, HeaderSafe, ScalarTypes,
                                      HandlerFailures, Pagination                     (new)
                 engine/handler/internal/ ArgumentResolver, HandlerContext            (new)
                 engine/internal/     InFlightRequests, ParamHeaders                  (new)
                 engine/tool/         ToolSignature, RegisteredTool, ToolHandlers,
                                      ToolSchemaGenerator                             (changed)
                                      ToolParameter, ToolInvoker, ToolArgumentException,
                                      internal/ToolArgumentResolver                   (deleted)
                 engine/prompt/       PromptSignature, RegisteredPrompt, PromptRegistry,
                                      PromptResultMapper, PromptHandlers              (new)
                 engine/resource/     ResourceSignature, RegisteredResource,
                                      ResourceTemplateSignature,
                                      RegisteredResourceTemplate, ResourceRegistry,
                                      ResourceResultMapper, ResourceHandlers          (new)
                 engine/resource/internal/ UriTemplate                                (new)
                 engine/completion/   CompletionRef, CompletionSignature,
                                      RegisteredCompletion, CompletionRegistry,
                                      CompletionResultMapper, CompletionHandlers      (new)
                 engine/discover/     DiscoverHandler (capabilitiesFor grows)         (changed)
clew-http/       http/ClewHttpController, HttpResponseSink, RequestLifecycle,
                      HeaderValidator, ErrorStatus                                    (changed)
clew-spring-boot-autoconfigure/
                 autoconfigure/ClewHandlerScanner (renamed from ClewToolScanner),
                      ClewEngineAutoConfiguration, ClewHttpAutoConfiguration,
                      ClewProperties (-origin check)                 (changed)
                 resources/META-INF/spring-configuration-metadata.json                (changed)
clew-conformance/ ConformancePrompts, ConformanceResources, ConformanceCompletions    (new)
                 ConformanceApp, ConformanceTools, JsonSchemaTool                     (changed)
                 expected-failures.yaml, README.md, run-conformance.sh                (changed)
.github/workflows/conformance.yml                                                     (new)
README.md, llms.txt, CHANGELOG.md                                                     (changed)
```

---

### Task 1: Transport hand-off on the container thread (I3)

The handler's virtual thread must never call `HttpServletResponse` status or header methods. All
of them move into a `ResponseEntity` that Spring applies on a container thread; the virtual thread
only sends body bytes through the emitter, which is Spring's supported cross-thread path.

**Files:**
- Modify: `clew-http/.../http/ClewHttpController.java`, `HttpResponseSink.java`,
  `RequestLifecycle.java` (only if a callback needs it), `clew-engine/.../engine/ResponseSink.java`
  (Javadoc: Ruling 9 restated, Decision 5).
- Test: `clew-http/src/test/java/org/jwcarman/clew/http/HttpResponseSinkTest.java`,
  `ClewHttpControllerTest.java`; create `ResponseThreadingIT.java`.

**Interfaces:**
- Produces:
  - `public DeferredResult<ResponseEntity<ResponseBodyEmitter>> post(HttpHeaders, HttpServletRequest, HttpServletResponse)`.
    Pre-dispatch rejections (406, 403, 413, 400) still write on the servlet thread and return
    `null`; a notification still sets 202 on the servlet thread and returns `null`.
  - `HttpResponseSink(DeferredResult<ResponseEntity<ResponseBodyEmitter>> result, JsonRpcCodec codec, RequestLifecycle lifecycle, long deadlineNanos)`.
    - First call `respond`: `result.setResult(ResponseEntity.status(ErrorStatus.httpStatus(..) or 200).contentType(APPLICATION_JSON).body(emitter))`, then `emitter.send(json, APPLICATION_JSON)`.
    - First call `notify`: `result.setResult(ResponseEntity.ok().contentType(text/event-stream;charset=UTF-8).header("Cache-Control", "no-cache").header("X-Accel-Buffering", "no").body(emitter))`, then one `event: message` per notification and the response as the last event.
    - The emitter is created at that moment with the time left until `deadlineNanos` (0 when the
      request timeout is 0, meaning none).
    - `responded()`, `complete()`, `abort(JsonNode id)` keep their M1 meaning.
- **Callbacks (the trap, Review Focus 1):** `DeferredResult.onTimeout` and `onError` close the
  lifecycle. `DeferredResult.onCompletion` must **not**: it fires when the sink hands over the
  emitter. The emitter's own completion, timeout and error callbacks close the lifecycle, as in M1.
  A timeout with no result keeps Spring's 503 (M1 ruling, pinned by `ClewHttpTimeoutIT`).

- [ ] **Step 1:** Write `ResponseThreadingIT` (`@SpringBootTest(webEnvironment = RANDOM_PORT)`, Java
  `HttpClient`, `TestEngines` tools). Register a servlet `Filter` that wraps the response in an
  `HttpServletResponseWrapper` recording the calling thread of `setStatus`, `sendError`,
  `setContentType`, `setCharacterEncoding`, `setHeader`, `addHeader`, `setIntHeader`,
  `setDateHeader`. Tests, each asserting the recorder saw no virtual thread:
  - `json_result_sets_headers_on_a_container_thread` (200, `application/json`);
  - `unknown_method_sets_404_on_a_container_thread`;
  - `sse_response_sets_event_stream_headers_on_a_container_thread` (content type, `Cache-Control: no-cache`, `X-Accel-Buffering: no`);
  - `abort_after_unexpected_failure_sets_headers_on_a_container_thread`.
- [ ] **Step 2:** In the same IT: `deferred_completion_does_not_interrupt_a_streaming_handler`. A
  test tool notifies, sleeps 200 ms, notifies, returns; assert two events then the result, and the
  tool saw no interrupt (Review Focus 1).
- [ ] **Step 3:** Add `wire_body_is_byte_identical_to_the_codec_output` to `ClewHttpControllerTest`
  (final review M4: pins the default converter path for the JSON and SSE bodies).
- [ ] **Step 4:** Run `./mvnw -pl clew-http -am verify`. Expected: FAIL (headers set on
  `clew-request-N`).
- [ ] **Step 5:** Implement. Update `HttpResponseSinkTest` to drive a `DeferredResult` and assert
  the `ResponseEntity` it receives; keep every M1 controller, disconnect and timeout test passing
  unchanged in intent.
- [ ] **Step 6:** Run `./mvnw -pl clew-http -am -Pci verify` and
  `clew-conformance/run-conformance.sh`. Expected: BUILD SUCCESS; suite exit 0.
- [ ] **Step 7:** Commit `fix(http): write status and headers only on the container thread`.

### Task 2: Test infrastructure: `SpecSchema` test-jar and `@Nested`

**Files:**
- Create: `clew-model/src/test/java/org/jwcarman/clew/model/SpecSchema.java`.
- Modify: `clew-model/pom.xml` (maven-jar-plugin `test-jar` goal); `clew-engine/pom.xml`,
  `clew-http/pom.xml` (add `clew-model` `<type>test-jar</type><scope>test</scope>`; delete the
  `testResources` entry for `../clew-model/src/test/resources`).
- Modify tests using `schema.json`: `SchemaConformanceTest`, `FactoriesTest`,
  `DiscoverHandlerTest`, `ToolHandlersTest`, `ClewHttpControllerTest`.
- Restructure with `@Nested` (no behaviour change): `CancellationTest`, `RegisteredToolTest`,
  `ToolRegistryTest`, `ClewHttpSettingsTest`, `ErrorStatusTest`, `HttpResponseSinkTest`,
  `RequestLifecycleTest`, `ClewHttpDisconnectIT`, `ClewHttpTimeoutIT`,
  `ClewConfigurationMetadataTest`, `ClewPropertiesTest`, `ClewToolScannerLinkageTest`,
  `StarterCustomPathIT`, `StarterSmokeIT`.

**Interfaces:**
- Produces: `public final class SpecSchema` with `public static Schema definition(String name)`,
  returning networknt's `Schema` for `classpath:mcp/schema.json#/$defs/<name>`. Callers validate
  with networknt directly, so each module really uses the validator it declares, and
  `dependency:analyze` stays clean with no ignore.

- [ ] **Step 1:** Write `SpecSchema` and switch `SchemaConformanceTest` to it; run
  `./mvnw -pl clew-model -Pci verify`. Expected: PASS.
- [ ] **Step 2:** Switch the engine and http tests to `SpecSchema.definition(...)`, change the
  poms, and run `./mvnw -pl clew-engine,clew-http -am -Pci verify`. Expected: PASS, and
  `grep -rn "clew-model/src/test" --include=pom.xml .` prints nothing.
- [ ] **Step 3:** Restructure the listed classes with `@Nested`, one nested class per behaviour
  group; test count per class unchanged (compare surefire reports before and after).
- [ ] **Step 4:** Run `./mvnw -Pci verify`. Expected: BUILD SUCCESS, same test count.
- [ ] **Step 5:** Commit `test: share the MCP schema through a test-jar; group flat tests`.

### Task 3: Conformance in CI

**Files:**
- Create: `.github/workflows/conformance.yml`.
- Modify: `clew-conformance/README.md` (say CI runs it), `README.md` (badge row: add the
  conformance workflow badge after CI).

**Interfaces:**
- Produces: a workflow named `Conformance`, job `conformance`, on `push` to `main` and
  `pull_request` to `main`, `permissions: contents: read`. Steps: checkout, setup-java (JDK 25,
  Maven cache), setup-node (LTS), `clew-conformance/run-conformance.sh`, and on failure upload
  `clew-conformance/target/conformance-app.log`. Every action pinned by full commit SHA with the
  version in a trailing comment, as the repo's other workflows are (look the SHAs up; never invent
  one). The job has a 20-minute timeout.

- [ ] **Step 1:** Write the workflow. Validate it with `actionlint` if installed, else
  `python3 -c "import yaml,sys; yaml.safe_load(open(sys.argv[1]))" .github/workflows/conformance.yml`.
- [ ] **Step 2:** Run `clew-conformance/run-conformance.sh` locally. Expected: exit 0.
- [ ] **Step 3:** Commit `ci: run the MCP conformance suite on every pull request`. The remote
  gate (the job green on the PR) is checked at the next push James makes; add "make
  `Conformance / conformance` a required check" to the task report for James.

### Task 4: One handler model for every primitive

A refactor: behaviour does not change. Prompts, resources and completions will bind through the
same model as tools (design §7, "one parameter model").

**Files:**
- Create in `clew-engine/.../engine/handler/`: `HandlerParameter`, `HandlerMethod`,
  `HandlerInvoker`, `ArgumentException`, `HeaderSafe`, `package-info.java`; in
  `handler/internal/`: `ArgumentResolver`, `package-info.java`.
- Delete: `tool/ToolParameter`, `tool/ToolInvoker`, `tool/ToolArgumentException`,
  `tool/internal/ToolArgumentResolver` (and `tool/internal/package-info.java` if empty).
- Modify: `tool/ToolSignature`, `tool/RegisteredTool`, `tool/ToolHandlers`,
  `tool/ToolSchemaGenerator`, `clew-http/src/test/.../TestEngines.java`,
  `clew-conformance/.../JsonSchemaTool.java`.
- Test: move `ToolInvokerTest` to `handler/HandlerInvokerTest`; move the parameter, callable and
  result-type tests of `ToolSignatureTest` to `handler/HandlerMethodTest`; keep the naming tests in
  `ToolSignatureTest`.

**Interfaces:**
- Produces:
  - `record HandlerParameter(String name, TypeRef<?> type, boolean required, String description)`.
  - `record HandlerMethod(Method method, Class<?> beanClass, List<HandlerParameter> parameters, TypeRef<?> resultType)`
    with `static final TypeRef<Void> VOID`, `boolean returnsVoid()`, and
    `static HandlerMethod of(Method method, Class<?> beanClass)`, which carries every M1 check of
    `ToolSignature.of` except naming: public instance method, `-parameters` or `@ClewParam` name,
    duplicate names, unresolved type variables, and the result-type rejections (`Optional`,
    futures, publishers, bare wildcard).
  - `static Optional<String> HeaderSafe.problem(String value)`: why a value cannot travel in an
    HTTP header (control, non-ASCII, or surrounding whitespace), or empty.
  - `record ToolSignature(String name, String title, String description, HandlerMethod handler)`
    with delegating `method()`, `beanClass()`, `parameters()`, `resultType()`, `returnsVoid()`
    and `static ToolSignature of(Method, Class<?>)`.
  - `final class HandlerInvoker`: `HandlerInvoker(HandlerMethod handler, Object bean, ObjectMapper mapper)`;
    `Object invoke(JsonNode arguments)` (Task 8 adds the context).
  - `final class ArgumentException extends RuntimeException` with `String parameterName()` (the
    old `ToolArgumentException`, same constructors).
  - `record RegisteredTool(ToolSignature signature, ObjectNode inputSchema, ObjectNode outputSchema, HandlerInvoker invoker)`.

- [ ] **Step 1:** Check Maven Central for `org.jwcarman.methodical:methodical-core:0.15.0`. If it
  is released, try its `ParameterNameResolver` and absent-value handling against `HandlerMethod`
  and `ArgumentResolver`; adopt it only if both get shorter with every test still green, and
  record the outcome in the commit message either way (carry-over 16).
- [ ] **Step 2:** Move the code and tests as listed. Run `./mvnw -pl clew-engine -am test` after
  each move. Expected: PASS throughout, same engine test count.
- [ ] **Step 3:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0.
- [ ] **Step 4:** Commit `refactor(engine): one handler method model for every primitive`.

### Task 5: User-throwable protocol errors

**Files:**
- Create: `clew-api/.../api/ProtocolError.java`, `ClewProtocolException.java`;
  `clew-engine/.../engine/handler/HandlerFailures.java`.
- Modify: `clew-api/.../api/TranslatedError.java` (`permits ToolError, ProtocolError`),
  `ClewTool.java` (Javadoc: replace the "planned for a later milestone" paragraph with the
  `ClewProtocolException` rule), `ClewExceptionTranslator.java` (Javadoc: either outcome);
  `tool/ToolHandlers.java`; `CHANGELOG.md`.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/handler/HandlerFailuresTest.java`,
  `ProtocolErrorTypesTest.java` (next to `ToolErrorTypesTest`), `tool/ToolHandlersTest.java`.

**Interfaces:**
- Produces:
  - `public record ProtocolError(int code, String message, Object data) implements TranslatedError`:
    the constructor rejects a null or blank message and the reserved codes of Decision 2 with an
    `IllegalArgumentException` naming the code; `of(int code, String message)`;
    `invalidParams(String message)` (-32602); `resourceNotFound(String uri)` (-32602, message
    `Resource not found`, data `{"uri": uri}` as a `Map`); `withData(Object data)`.
  - `public class ClewProtocolException extends RuntimeException`: `(ProtocolError error)`,
    `(ProtocolError error, Throwable cause)`; `ProtocolError protocolError()`. The cause is logged,
    never sent.
  - `final class HandlerFailures`, `HandlerFailures(ExceptionTranslators translators, ObjectMapper binding)`:
    - `ClewException fromProtocolError(ProtocolError error)`: `ClewException.ProtocolError(code, message, data as JsonNode)`;
      data that will not serialize gives `ClewException.InternalError` and a WARN.
    - `ClewException toProtocolFailure(String handlerLabel, RuntimeException thrown)`, the policy
      for prompts, resources and completions, in order: cancellation (`Cancellation.isCancellation`)
      and `ClewException` are rethrown; `ArgumentException` → `ClewException.InvalidParams` with its
      message; a `MethodInvocationException` is unwrapped once; an `Error` cause is rethrown; a
      translator's `ProtocolError` → `fromProtocolError`; `ClewProtocolException` →
      `fromProtocolError`; a translator's `ToolError`, a `ClewToolException` or anything else →
      `ClewException.InternalError("Internal error")` with one WARN naming the handler and the
      exception (stack included) and, for the two tool types, the hint "Throw
      ClewProtocolException to send a protocol error".
  - `ToolHandlers`: a `ClewProtocolException` from a tool, or a translator returning a
    `ProtocolError`, becomes that JSON-RPC error (via `HandlerFailures.fromProtocolError`), checked
    in the M1 order position of the translator and of `ClewToolException` respectively.

- [ ] **Step 1:** Write `ProtocolErrorTypesTest`: `of_rejects_each_reserved_code` (parameterized
  over the seven codes), `rejects_blank_message`, `resource_not_found_carries_the_uri_as_data`,
  `with_data_returns_a_copy`, `exception_exposes_its_protocol_error`.
- [ ] **Step 2:** Write `HandlerFailuresTest` (`@Nested` per outcome): argument →
  `-32602` naming it; `ClewProtocolException` → its code, message and data; translator
  `ProtocolError` wins over the exception's own type; `RuntimeException("secret")` → `-32603`
  `Internal error` whose message and data do not contain `secret`, one WARN captured (Review Focus
  4); `ClewToolException` → `-32603` with the hint in the WARN; an `Error` cause is rethrown;
  cancellation is rethrown.
- [ ] **Step 3:** Add to `ToolHandlersTest`: `protocol_exception_from_a_tool_is_a_json_rpc_error`,
  `translator_protocol_error_is_a_json_rpc_error`.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am test`. Expected: FAIL.
- [ ] **Step 5:** Implement; add the CHANGELOG `[Unreleased]` line.
- [ ] **Step 6:** Run `./mvnw -Pci verify`. Expected: BUILD SUCCESS.
- [ ] **Step 7:** Commit `feat(api): ProtocolError and ClewProtocolException`.

### Task 6: Request envelope: `_meta`, notification version, 415

**Files:**
- Create: `clew-engine/.../engine/RequestMeta.java`, `ProtocolVersions.java`.
- Modify: `RequestContext.java`, `ClewEngine.java`; `clew-http/.../ClewHttpController.java`;
  every `new RequestContext(` caller (engine, http and autoconfigure tests, `ClewHttpController`);
  `clew-conformance/README.md` (drop the two fixed draft gaps); `CHANGELOG.md`.
- Test: `RequestMetaTest`, `ClewEngineTest`, `ClewHttpControllerTest`.

**Interfaces:**
- Produces:
  - `public record RequestMeta(String protocolVersion, ObjectNode clientCapabilities, JsonNode progressToken)`:
    - `static RequestMeta parse(JsonNode params)` throws `ClewException.InvalidParams` with
      `Missing _meta`, `Missing protocol version`, `Missing client capabilities` (absent or not an
      object), or `progressToken must be a string or an integer`;
    - `static RequestMeta notification(String protocolVersion)`: version only, for notifications.
  - `public record RequestContext(RequestMeta meta, String principal, Map<String, String> paramHeaders, Map<String, Object> attributes)`
    with `static RequestContext of(RequestMeta meta)`, `withPrincipal(String)`,
    `withParamHeaders(Map<String, String>)`, and `String protocolVersion()`. Null maps become empty
    and both are copied. `principal` is null when unauthenticated (used in Task 7;
    `paramHeaders` in Task 14).
  - `public final class ProtocolVersions` with `static void requireSupported(String version)`,
    throwing `ClewException.ProtocolError(-32022, "Unsupported protocol version: <v>", {"requested", "supported": ["2026-07-28"]})`;
    `ClewEngine` uses it in place of its private `unsupportedVersion`.
  - `ClewEngine`: a request whose `ctx.meta()` is null gets `-32602 Missing _meta` (other
    transports); `handleNotification` ignores, at DEBUG, a notification whose version is not
    supported.
  - **Controller order:** Accept (406) → Origin (403) → `Content-Type` (415, Decision 16) → body
    size (413) → parse (400) → headers (400, -32020) → for a request `RequestMeta.parse` (400,
    -32602, request id echoed) → for a notification `ProtocolVersions.requireSupported` on the
    `MCP-Protocol-Version` header (400, -32022, no id) → dispatch. Every rejection before dispatch
    is HTTP 400 whatever its code; `writeError` takes the status as a parameter.

- [ ] **Step 1:** Read the 2026-07-28 spec text on per-request `_meta` and on HTTP status for
  invalid requests (`docs/specification/2026-07-28/basic/` at the spec repo's `2026-07-28` tag).
  If it does not call for HTTP 400, stop and report to James (Decision 7) before going on. Quote
  the sentence in the commit message.
- [ ] **Step 2:** Write `RequestMetaTest`: one test per failure message above; `parses_a_string_token`;
  `parses_an_integer_token`; `client_info_is_not_required`.
- [ ] **Step 3:** Add to `ClewHttpControllerTest`: `missing_meta_is_400_invalid_params`,
  `missing_client_capabilities_is_400_invalid_params`, `missing_protocol_version_in_meta_is_400`,
  `notification_with_unsupported_version_header_is_400_unsupported_version`,
  `non_json_content_type_is_415`, `missing_content_type_is_415`,
  `json_content_type_with_charset_is_accepted`.
- [ ] **Step 4:** Run `./mvnw -pl clew-http -am test`. Expected: FAIL.
- [ ] **Step 5:** Implement; update every `RequestContext` caller; update the CHANGELOG.
- [ ] **Step 6:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0.
- [ ] **Step 7:** Commit `feat: validate request _meta before dispatch; 415 for non-JSON bodies`.

### Task 7: `notifications/cancelled`

**Files:**
- Create: `clew-engine/.../engine/internal/InFlightRequests.java`.
- Modify: `ResponseSink.java` (+`cancelled()`), `internal/GuardedSink.java`, `ClewEngine.java`;
  `clew-http/.../HttpResponseSink.java`, `ClewHttpController.java` (principal into the context);
  `clew-engine/src/test/.../RecordingSink.java`; design-facing Javadoc on `ClewEngine`; `CHANGELOG.md`.
- Test: `InFlightRequestsTest`, `ClewEngineTest`, `ClewHttpControllerTest`, `ClewHttpCancelIT`.

**Interfaces:**
- Produces:
  - `ResponseSink.cancelled()`: "the client cancelled this request; no response follows". Called
    by the engine at most once, instead of `respond`, on the request thread. `GuardedSink` enforces
    "nothing after `respond` or `cancelled`".
  - `final class InFlightRequests`: `Registration register(String principal, JsonNode id)`
    (records the current thread; a null principal registers nothing cancellable);
    `boolean cancel(String principal, JsonNode id)` (interrupts and marks, true if found);
    `Registration` is `AutoCloseable` with `boolean cancelRequested()`. Keys compare the id's JSON
    text, so `1` and `"1"` differ. A `ConcurrentHashMap`: no locks.
  - `ClewEngine` owns one `InFlightRequests`. `handleRequest` registers around dispatch. When a
    request ends as a cancellation and its registration was cancelled, the engine calls
    `sink.cancelled()`; any other cancellation keeps the M1 behaviour (no response).
    `handleNotification` routes `notifications/cancelled` (`params.requestId`) to `cancel` when
    `ctx.principal()` is non-null and ignores it at DEBUG otherwise (Decision 8); the `reason` is
    logged through `LogSafe`.
  - `HttpResponseSink.cancelled()`: JSON path → `ResponseEntity.noContent()` with a completed
    emitter; SSE path → complete the stream. No WARN, no abort. `ClewHttpController.run` checks it
    before the "ended without a response" branch.
  - The controller sets `withPrincipal(request.getUserPrincipal() == null ? null : name)` for
    requests and notifications.

- [ ] **Step 1:** Write `InFlightRequestsTest`: `cancel_interrupts_the_registered_thread`,
  `cancel_by_another_principal_finds_nothing`, `null_principal_is_never_cancellable`,
  `closed_registration_is_not_cancelled`, `numeric_and_string_ids_are_distinct`.
- [ ] **Step 2:** Add to `ClewEngineTest`: `cancel_from_the_same_principal_ends_with_cancelled_and_no_response`,
  `cancel_from_another_principal_is_ignored` (Review Focus 5), `anonymous_cancel_is_ignored`,
  `stray_interrupt_still_sends_no_response_and_no_cancelled` (M1 behaviour kept).
- [ ] **Step 3:** Write `ClewHttpCancelIT` (real port; a test filter wraps the request with a
  `Principal` from a test header): `cancelled_json_request_ends_with_204`,
  `cancelled_streaming_request_ends_the_stream`, `cancel_from_another_principal_leaves_the_request_running`.
- [ ] **Step 4:** Run `./mvnw -pl clew-http -am verify`. Expected: FAIL.
- [ ] **Step 5:** Implement; CHANGELOG line.
- [ ] **Step 6:** Run `./mvnw -Pci verify`. Expected: BUILD SUCCESS.
- [ ] **Step 7:** Commit `feat(engine): honour notifications/cancelled from the request's own principal`.

### Task 8: `ClewContext` and progress notifications

**Files:**
- Create: `clew-api/.../api/ClewContext.java`, `Progress.java`;
  `clew-model/.../model/ProgressNotificationParams.java`;
  `clew-engine/.../engine/handler/internal/HandlerContext.java`.
- Modify: `handler/HandlerParameter.java` (+`isContext()`), `handler/HandlerInvoker.java`,
  `handler/internal/ArgumentResolver.java`, `tool/ToolSchemaGenerator.java` (skip context
  parameters), `tool/ToolHandlers.java`; `clew-conformance/.../ConformanceTools.java`,
  `expected-failures.yaml` (delete `tools-call-with-progress`); `SchemaConformanceTest` samples;
  `CHANGELOG.md`, `llms.txt` (one rule line on progress).
- Test: `HandlerContextTest`, `HandlerInvokerTest`, `ToolSchemaGeneratorTest`, `ToolHandlersTest`,
  `ClewHttpControllerTest`.

**Interfaces:**
- Produces:
  - `public interface ClewContext { void progress(Progress progress); boolean isCancelled(); }`.
    Javadoc: clew implements it; users receive it as a handler parameter and must not implement it
    (methods are added in M3).
  - `public record Progress(double progress, Double total, String message)`; `of(double progress)`,
    `withTotal(double total)`, `withMessage(String message)`; non-finite values and a total `<= 0`
    are `IllegalArgumentException`.
  - `@JsonInclude(NON_NULL) public record ProgressNotificationParams(@JsonProperty("_meta") Map<String, Object> meta, Object progressToken, double progress, Double total, String message)`.
  - `HandlerParameter.isContext()`: true when the type's erasure is `ClewContext`; such a parameter
    is never required, never in a schema, never a prompt argument.
  - `HandlerInvoker.invoke(JsonNode arguments, ClewContext context)` replaces `invoke(JsonNode)`;
    the resolver binds context parameters from the second value (methodical argument type becomes
    a small internal record of both).
  - `HandlerContext(JsonNode progressToken, ResponseSink sink, String handlerLabel)` implements
    `ClewContext`: no token → `progress` returns; otherwise it sends `notifications/progress` built
    from `ProgressNotificationParams` through the guarded sink; a value `<=` the last one sent is
    dropped with one WARN per request (Decision 4); a call from any thread but the creating one
    throws `IllegalStateException("ClewContext.progress must be called on the handler's own thread")`;
    `isCancelled()` reads the creating thread's interrupt flag.

- [ ] **Step 1:** Write `HandlerContextTest`: `no_token_sends_nothing`,
  `token_sends_a_progress_notification_with_total_and_message`,
  `notification_params_validate_against_ProgressNotificationParams` (via `SpecSchema`),
  `integer_token_is_echoed_as_an_integer`, `non_increasing_value_is_dropped_with_one_warning`
  (Review Focus 2), `progress_from_another_thread_throws`,
  `is_cancelled_reflects_the_handler_thread_interrupt`.
- [ ] **Step 2:** Add `context_parameter_is_injected_and_not_bound_from_arguments` to
  `HandlerInvokerTest`, `context_parameter_is_absent_from_the_input_schema` to
  `ToolSchemaGeneratorTest`.
- [ ] **Step 3:** Add to `ClewHttpControllerTest`:
  `tool_progress_with_token_streams_events_before_the_result` and
  `tool_progress_without_token_answers_plain_json` (Review Focus 2).
- [ ] **Step 4:** Run `./mvnw -pl clew-http -am test`. Expected: FAIL.
- [ ] **Step 5:** Implement. Change `ConformanceTools.toolWithProgress(ClewContext ctx)` to send
  0/100, sleep 50 ms, 50/100, sleep 50 ms, 100/100 (the scenario text), and update its Javadoc.
  Delete the `tools-call-with-progress` entry from `expected-failures.yaml`.
- [ ] **Step 6:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0 with `tools-call-with-progress` passing.
- [ ] **Step 7:** Commit `feat: ClewContext and progress notifications over SSE`.

### Task 9: Model for prompts, resources and completions

**Files:**
- Create in `clew-model/.../model/`: `Prompt`, `PromptArgument`, `PromptMessage`,
  `GetPromptResult`, `ListPromptsResult`, `Resource`, `ResourceTemplate`, `ListResourcesResult`,
  `ListResourceTemplatesResult`, `ReadResourceResult`, `CompleteResult`.
- Modify: `ResourceLink.java` (factory and withers), `package-info.java` (no change in wording
  unless a type list is named), `CHANGELOG.md`.
- Test: `SchemaConformanceTest` (one sample per new type, plus the round trip), `FactoriesTest`.

**Interfaces:**
- Produces (field order and nullability from `schema.ts`; `@JsonInclude(NON_NULL)`; `_meta` as
  `@JsonProperty("_meta") Map<String, Object> meta`):
  - Engine-built descriptors, canonical constructors only:
    `Prompt(name, title, description, List<PromptArgument> arguments, List<Icon> icons, meta)`,
    `PromptArgument(name, title, description, Boolean required)`,
    `Resource(uri, name, title, description, mimeType, Annotations annotations, Long size, List<Icon> icons, meta)`,
    `ResourceTemplate(uriTemplate, name, title, description, mimeType, Annotations annotations, List<Icon> icons, meta)`,
    `ListPromptsResult(meta, resultType, long ttlMs, CacheScope cacheScope, prompts, nextCursor)`,
    `ListResourcesResult(meta, resultType, long ttlMs, CacheScope cacheScope, resources, nextCursor)`,
    `ListResourceTemplatesResult(meta, resultType, long ttlMs, CacheScope cacheScope, resourceTemplates, nextCursor)`.
  - User-built, with factories:
    - `PromptMessage(Role role, ContentBlock content)`; `of(Role role, ContentBlock content)`.
    - `GetPromptResult(meta, resultType, String description, List<PromptMessage> messages)`;
      `of(PromptMessage... messages)`, `of(List<PromptMessage>)` (resultType `complete`);
      `withDescription(String)`, `withMeta(Map)`.
    - `ReadResourceResult(meta, resultType, long ttlMs, CacheScope cacheScope, List<ResourceContents> contents)`;
      `of(ResourceContents...)`, `of(List<? extends ResourceContents>)` (resultType `complete`,
      ttlMs 0, `CacheScope.PRIVATE`, as M1 chose for lists); `withTtlMs(long)`,
      `withCacheScope(CacheScope)`, `withMeta(Map)`.
    - `CompleteResult(meta, resultType, Completion completion)` with nested
      `record Completion(List<String> values, Integer total, Boolean hasMore)`;
      `CompleteResult.of(List<String> values)`, `withTotal(int)`, `withHasMore(boolean)`,
      `withMeta(Map)`.
    - `ResourceLink.of(String uri, String name)` plus `withTitle`, `withDescription`,
      `withMimeType`, `withAnnotations`, `withSize(long)`, `withIcons`, `withMeta`.

- [ ] **Step 1:** Add samples to `SchemaConformanceTest` and factory tests to `FactoriesTest`
  (`get_prompt_result_of_sets_result_type_complete`, `read_resource_result_defaults`,
  `complete_result_withers_return_copies`, `resource_link_of_takes_uri_then_name`).
- [ ] **Step 2:** Run `./mvnw -pl clew-model test`. Expected: FAIL.
- [ ] **Step 3:** Write the records from `schema.ts`; CHANGELOG line.
- [ ] **Step 4:** Run `./mvnw -pl clew-model -Pci verify`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(model): prompts, resources and completions types`.

### Task 10: Prompts, and the handler scanner

**Files:**
- Create: `clew-api/.../api/ClewPrompt.java`; in `clew-engine/.../engine/prompt/`:
  `PromptSignature`, `RegisteredPrompt`, `PromptRegistry`, `PromptResultMapper`, `PromptHandlers`,
  `package-info.java`; `handler/ScalarTypes.java`, `handler/Pagination.java`.
- Rename: `clew-spring-boot-autoconfigure/.../ClewToolScanner.java` → `ClewHandlerScanner.java`
  (and `ClewToolScannerLinkageTest` → `ClewHandlerScannerLinkageTest`).
- Modify: `ClewEngineAutoConfiguration` (`PromptRegistry` bean, scanner wiring, class Javadoc),
  `discover/DiscoverHandler.capabilitiesFor`, `tool/ToolHandlers` (cursor rule; registers nothing
  without tools), `clew-http/.../HeaderValidator` (`Mcp-Name` on `prompts/get`);
  `clew-conformance`: create `ConformancePrompts`, register it in `ConformanceApp`, delete the five
  `prompts-*` entries from `expected-failures.yaml`; `CHANGELOG.md`, `llms.txt`.
- Test: `PromptSignatureTest`, `PromptResultMapperTest`, `PromptHandlersTest`, `ScalarTypesTest`,
  `PaginationTest`, `DiscoverHandlerTest`, `HeaderValidatorTest`, `ClewEngineAutoConfigurationTest`.

**Interfaces:**
- Consumes: `HandlerMethod`, `HandlerInvoker`, `HeaderSafe` (Task 4); `HandlerFailures` (Task 5);
  `HandlerContext` (Task 8); model types (Task 9).
- Produces:
  - `@ClewPrompt(String name() default "", String title() default "", String description() default "")`
    on methods; Javadoc states argument types (Decision 9), return types (Decision 10) and the
    error rule (Decision 2).
  - `static boolean ScalarTypes.isStringSourced(TypeRef<?> type)`: Decision 9's list.
  - `static void Pagination.requireNoCursor(JsonNode params)`: a `cursor` member →
    `InvalidParams("Invalid cursor")`; used by every `*/list` handler, `tools/list` included.
  - `record PromptSignature(String name, String title, String description, HandlerMethod handler)`;
    `static of(Method, Class<?>)` fails startup (`IllegalStateException` naming bean class and
    method) for a header-unsafe name, a non-context parameter that is not string-sourced, or a
    return type outside Decision 10. `List<PromptArgument> arguments()` derives one argument per
    non-context parameter (`required` from `HandlerParameter`).
  - `record RegisteredPrompt(PromptSignature signature, HandlerInvoker invoker)`;
    `static of(PromptSignature, Object bean, ObjectMapper binding)`.
  - `final class PromptRegistry`: `register(RegisteredPrompt)` (duplicate name or frozen →
    `IllegalStateException`), `List<RegisteredPrompt> all()`, `Optional<RegisteredPrompt> find(String)`,
    package-private `freeze()`. Not an override seam.
  - `final class PromptResultMapper` with `GetPromptResult map(Object value, String description)`:
    `GetPromptResult` passes through (a null `resultType` becomes `complete`); `List<PromptMessage>`
    and `PromptMessage` are wrapped; `String` → one `user` `TextContent` message; a `ContentBlock`
    → one `user` message. clew-built results carry the prompt's description.
  - `final class PromptHandlers(PromptRegistry prompts, PromptResultMapper mapper, HandlerFailures failures, ObjectMapper wire)`;
    `void registerWith(MethodRegistry)` registers `prompts/list` (built once; ttlMs 0, private)
    and `prompts/get`, or nothing when the registry is empty, and freezes the registry.
    `prompts/get`: missing or non-string `name` → -32602; unknown → -32602 `Unknown prompt: <name>`;
    non-object `arguments` → -32602; extra arguments are ignored; invoke with a `HandlerContext`;
    failures through `failures.toProtocolFailure("prompt '<name>'", e)`; a `null` return →
    -32603 and a WARN.
  - `DiscoverHandler.capabilitiesFor(ToolRegistry tools, PromptRegistry prompts)`: `prompts` is
    `new Prompts(false)` when any prompt exists (Decision 12). Tasks 11 and 13 add parameters.
  - `ClewHandlerScanner` (package-private, `SmartInitializingSingleton`): one pass over the beans
    with M1's singleton, proxy, final-method and linkage rules, collecting `@ClewTool` and
    `@ClewPrompt` methods (the interface-only WARN covers every clew handler annotation). It then
    registers, in order: tools, prompts, the handlers classes, then `server/discover`. Duplicate
    prompt names name both beans, as tools do.
  - `HeaderValidator`: `Mcp-Name` required and equal to `params.name` on `prompts/get`.
  - `ConformancePrompts` (a plain class registered as a `@Bean`): `test_simple_prompt`,
    `test_prompt_with_arguments(arg1, arg2)`, `test_prompt_with_embedded_resource(resourceUri)`,
    `test_prompt_with_image`, each with a description and the exact messages of its scenario text.

- [ ] **Step 1:** Write `ScalarTypesTest` and `PaginationTest` (one case per allowed type, a record
  rejected; `cursor` rejected, absent accepted).
- [ ] **Step 2:** Write `PromptSignatureTest`: `default_name_is_kebab_case`,
  `arguments_follow_parameters_and_clew_param`, `context_parameter_is_not_an_argument`,
  `record_parameter_fails_startup`, `unsupported_return_type_fails_startup`,
  `header_unsafe_name_fails_startup`.
- [ ] **Step 3:** Write `PromptResultMapperTest`, one test per mapping rule.
- [ ] **Step 4:** Write `PromptHandlersTest` through a real `ClewEngine` and `RecordingSink`:
  `list_returns_prompts_validating_against_ListPromptsResult`,
  `get_binds_arguments_and_validates_against_GetPromptResult`,
  `missing_required_argument_is_invalid_params_naming_it`, `extra_argument_is_ignored`,
  `unknown_prompt_is_invalid_params`, `cursor_is_invalid_params`,
  `runtime_exception_is_internal_error_without_its_message` and
  `clew_tool_exception_is_internal_error_with_hint` (Review Focus 4),
  `empty_registry_registers_no_methods`.
- [ ] **Step 5:** Add `prompts_capability_only_with_prompts` and
  `tools_capability_and_methods_only_with_tools` to `DiscoverHandlerTest`/`ToolHandlersTest`,
  `name_header_required_on_prompts_get` to `HeaderValidatorTest`, and
  `discovers_clew_prompt_beans`, `duplicate_prompt_name_fails_naming_both_beans` to
  `ClewEngineAutoConfigurationTest`.
- [ ] **Step 6:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am test`. Expected: FAIL.
- [ ] **Step 7:** Implement; add `ConformancePrompts`; delete `prompts-list`, `prompts-get-simple`,
  `prompts-get-with-args`, `prompts-get-embedded-resource`, `prompts-get-with-image` from
  `expected-failures.yaml`; CHANGELOG and `llms.txt` lines.
- [ ] **Step 8:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0 with the five prompt scenarios passing.
- [ ] **Step 9:** Commit `feat: prompts (@ClewPrompt, prompts/list, prompts/get)`.

### Task 11: Resources

**Files:**
- Create: `clew-api/.../api/ClewResource.java`; in `clew-engine/.../engine/resource/`:
  `ResourceSignature`, `RegisteredResource`, `ResourceRegistry`, `ResourceResultMapper`,
  `ResourceHandlers`, `package-info.java`.
- Modify: `ClewHandlerScanner`, `ClewEngineAutoConfiguration` (`ResourceRegistry` bean),
  `DiscoverHandler.capabilitiesFor` (+`ResourceRegistry`), `HeaderValidator` (`Mcp-Name` on
  `resources/read` equals `params.uri`); `clew-conformance`: create `ConformanceResources`,
  register it, delete `resources-list`, `resources-read-text`, `resources-read-binary` from
  `expected-failures.yaml`; `CHANGELOG.md`, `llms.txt`.
- Test: `ResourceSignatureTest`, `ResourceResultMapperTest`, `ResourceHandlersTest`,
  `DiscoverHandlerTest`, `HeaderValidatorTest`, `ClewEngineAutoConfigurationTest`.

**Interfaces:**
- Produces:
  - `@ClewResource(String uri(), String name() default "", String title() default "", String description() default "", String mimeType() default "")`.
  - `record ResourceSignature(String uri, String name, String title, String description, String mimeType, HandlerMethod handler)`;
    `static of(Method, Class<?>)` fails startup for a URI that is not absolute
    (`java.net.URI` with a scheme), a header-unsafe URI, any non-context parameter, or a return
    type outside Decision 10.
  - `record RegisteredResource(ResourceSignature signature, HandlerInvoker invoker)`; `static of(...)`
    as for prompts.
  - `final class ResourceRegistry`: `register(RegisteredResource)` (duplicate URI or frozen →
    `IllegalStateException`), `List<RegisteredResource> resources()`,
    `Optional<RegisteredResource> find(String uri)`, `boolean isEmpty()`, package-private
    `freeze()`. Task 12 adds templates.
  - `final class ResourceResultMapper` with `ReadResourceResult map(Object value, String uri, String mimeType)`:
    `ReadResourceResult` passes through (null `resultType` → `complete`); a `ResourceContents` or a
    list is wrapped with `ReadResourceResult.of`; `String` → `TextResourceContents.of(uri, text)`
    plus the annotation's MIME type if set; `byte[]` → `BlobResourceContents.of(uri, base64)` likewise;
    `null` → `ClewException.InvalidParams("Resource not found", {"uri": uri})`.
  - `final class ResourceHandlers(ResourceRegistry, ResourceResultMapper, HandlerFailures, ObjectMapper wire)`;
    `registerWith` adds `resources/list` (built once; each `Resource` with uri, name, title,
    description, mimeType) and `resources/read`, or nothing when empty. `resources/read`: missing or
    non-string `uri` → -32602; unknown → `Resource not found` with `data.uri` (SEP-2164); failures
    through `HandlerFailures` with label `resource '<uri>'`.
  - `capabilitiesFor(ToolRegistry, PromptRegistry, ResourceRegistry)`: `resources` is
    `new Resources(null, false)` (no subscribe) when any resource or template exists.
  - `ConformanceResources`: `test://static-text` (`text/plain`, the scenario's text) and
    `test://static-binary` (`image/png`, `byte[]` of the 1x1 PNG `ConformanceTools` already holds).

- [ ] **Step 1:** Write `ResourceSignatureTest` (`relative_uri_fails_startup`,
  `parameter_fails_startup`, `context_parameter_is_allowed`, `default_name_is_kebab_case`,
  `unsupported_return_type_fails_startup`).
- [ ] **Step 2:** Write `ResourceResultMapperTest`, one test per rule, including
  `null_is_resource_not_found_with_the_uri`.
- [ ] **Step 3:** Write `ResourceHandlersTest`: `list_validates_against_ListResourcesResult`,
  `read_text_validates_against_ReadResourceResult`, `read_bytes_is_base64_blob`,
  `unknown_uri_is_invalid_params_with_data_uri`, `cursor_is_invalid_params`,
  `protocol_exception_from_a_resource_is_sent_as_is`.
- [ ] **Step 4:** Add the capability, header and autoconfigure tests
  (`duplicate_resource_uri_fails_naming_both_beans`).
- [ ] **Step 5:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am test`. Expected: FAIL.
- [ ] **Step 6:** Implement; conformance bean and expected-failures entries; CHANGELOG and
  `llms.txt` lines.
- [ ] **Step 7:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0 with the three resource scenarios passing.
- [ ] **Step 8:** Commit `feat: resources (@ClewResource, resources/list, resources/read)`.

### Task 12: Resource templates

> **Amendment (2026-12-18, Decisions 9 and 11 as amended):** this task also adds the
> `StringConverter` seam (engine interface + default implementation; autoconfigure's
> `ApplicationConversionService`-backed bean) and moves prompt-argument binding (Task 10's
> `ScalarTypes.requireStringSourced`) onto it, so prompts and templates convert the same way. The
> C23 header hook stays in the shared check. Tests: default converter per type family, a custom
> Spring `Converter` bean reaching a template variable and a prompt argument, unconvertible type
> fails startup, unconvertible value → -32602.

**Files:**
- Create: `clew-api/.../api/ClewResourceTemplate.java`;
  `clew-engine/.../engine/resource/ResourceTemplateSignature.java`,
  `RegisteredResourceTemplate.java`, `internal/UriTemplate.java`, `internal/package-info.java`.
- Modify: `ResourceRegistry`, `ResourceHandlers`, `ClewHandlerScanner`; `ConformanceResources`
  (add the template), `expected-failures.yaml` (delete `resources-templates-read`);
  `CHANGELOG.md`, `llms.txt`.
- Test: `UriTemplateTest`, `ResourceTemplateSignatureTest`, `ResourceRegistryTest`,
  `ResourceHandlersTest`.

**Interfaces:**
- Produces:
  - `@ClewResourceTemplate(String uriTemplate(), String name() default "", String title() default "", String description() default "", String mimeType() default "")`.
  - `final class UriTemplate` (internal): `static UriTemplate parse(String template)` throws
    `IllegalArgumentException` for an operator other than `+` (`# . / ; ? &`), a modifier (`*`, `:n`), a list
    (`{a,b}`), an empty or unbalanced expression, or a repeated variable; `List<String> variables()`;
    `int literalLength()`; `int reservedCount()` (number of `{+name}` variables); `String skeleton()`
    (`{name}` replaced by `{}`, `{+name}` by `{+}`);
    `Optional<Map<String, String>> match(String uri)` per Decision 11. The matcher is a regex
    compiled at parse time; decoding handles `%XX` only (no `+` → space) and a malformed escape or
    invalid UTF-8 means no match.
  - `record ResourceTemplateSignature(String uriTemplate, String name, String title, String description, String mimeType, HandlerMethod handler, UriTemplate template)`;
    `static of(Method, Class<?>)` fails startup unless the non-context parameter names equal the
    variable names exactly (every variable bound, no extra parameter), each string-sourced.
  - `record RegisteredResourceTemplate(ResourceTemplateSignature signature, HandlerInvoker invoker)`.
  - `ResourceRegistry`: `register(RegisteredResourceTemplate)` (same `skeleton()` as an existing
    template → `IllegalStateException` naming both); `List<RegisteredResourceTemplate> templates()`
    in precedence order; `Optional<ResourceMatch> resolve(String uri)` where
    `record ResourceMatch(HandlerInvoker invoker, String mimeType, Map<String, String> variables, String label)`:
    static resources first, then templates in precedence order.
  - `ResourceHandlers`: `resources/templates/list` (built once; `ResourceTemplate` per template) and
    `resources/read` through `resolve`, binding the variables as an object of string nodes. The
    list method is registered whenever resources or templates exist.
  - `ConformanceResources`: template `test://template/{id}/data`, `application/json`, returning
    the scenario's JSON text with the `id` substituted.

- [ ] **Step 1:** Write `UriTemplateTest`: `matches_and_extracts_one_variable`,
  `reserved_variable_spans_segments` (`files://{bucket}/{+path}` on
  `files://docs/guides/setup/install.md` → bucket `docs`, path `guides/setup/install.md`),
  `reserved_variable_stops_at_query_and_fragment`, `simple_variable_stops_at_slash`,
  `decodes_percent_escapes` (`a%2Fb` → `a/b`), `plus_is_literal`, `empty_segment_does_not_match`,
  `malformed_escape_does_not_match`, `rejects_each_operator` (parameterized), `rejects_modifiers`,
  `rejects_lists`, `rejects_repeated_variable`, `literal_length_counts_literals_only`.
- [ ] **Step 2:** Write `ResourceTemplateSignatureTest` (`parameters_must_equal_variables`,
  `missing_variable_parameter_fails`, `extra_parameter_fails`, `long_variable_parameter_is_allowed`).
- [ ] **Step 3:** Write `ResourceRegistryTest`: `static_resource_wins_over_template`,
  `more_literal_template_wins`, `same_skeleton_fails_naming_both`,
  `simple_variable_template_wins_over_reserved_at_equal_literals`.
- [ ] **Step 4:** Add to `ResourceHandlersTest`: `templates_list_validates_against_ListResourceTemplatesResult`,
  `read_through_template_binds_variables_and_uses_the_requested_uri`, and the Review Focus 3 cases
  (`a%2Fb`, empty segment, malformed escape → not found, never -32603).
- [ ] **Step 5:** Run `./mvnw -pl clew-engine -am test`. Expected: FAIL.
- [ ] **Step 6:** Implement; scanner, conformance and docs as listed.
- [ ] **Step 7:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0 with `resources-templates-read` passing.
- [ ] **Step 8:** Commit `feat: resource templates (@ClewResourceTemplate, RFC 6570 level 1)`.

### Task 13: Completions

**Files:**
- Create: `clew-api/.../api/ClewCompletion.java`; in `clew-engine/.../engine/completion/`:
  `CompletionRef`, `CompletionSignature`, `RegisteredCompletion`, `CompletionRegistry`,
  `CompletionResultMapper`, `CompletionHandlers`, `package-info.java`.
- Modify: `ClewHandlerScanner` (completions registered after prompts and templates),
  `ClewEngineAutoConfiguration` (`CompletionRegistry` bean), `DiscoverHandler.capabilitiesFor`
  (+`CompletionRegistry`); `clew-conformance`: create `ConformanceCompletions`, delete
  `completion-complete` from `expected-failures.yaml`; `CHANGELOG.md`, `llms.txt`.
- Test: `CompletionSignatureTest`, `CompletionRegistryTest`, `CompletionResultMapperTest`,
  `CompletionHandlersTest`, `DiscoverHandlerTest`.

**Interfaces:**
- Produces:
  - `@ClewCompletion(String prompt() default "", String resourceTemplate() default "", String argument())`;
    exactly one of `prompt` and `resourceTemplate` must be set.
  - `record CompletionRef(String type, String name)` with `static CompletionRef prompt(String name)`
    (`ref/prompt`) and `static CompletionRef resourceTemplate(String uriTemplate)` (`ref/resource`);
    `static CompletionRef parse(JsonNode ref)` → `InvalidParams` for an unknown `type` or a
    missing `name`/`uri`.
  - `record CompletionSignature(CompletionRef ref, String argument, HandlerMethod handler)`;
    `static of(Method, Class<?>)`: annotation rule above; parameters string-sourced; return
    `List<String>` or `CompleteResult`.
  - `final class CompletionRegistry(PromptRegistry prompts, ResourceRegistry resources)`:
    `register(RegisteredCompletion)` fails startup when the prompt or template does not exist, the
    argument is not one of its arguments or variables, a parameter names something that is not, or
    a completer for the same ref and argument exists; `Optional<RegisteredCompletion> find(CompletionRef, String argument)`;
    `boolean knows(CompletionRef, String argument)`; `boolean isEmpty()`.
  - `final class CompletionResultMapper` with `CompleteResult map(Object value)`: a list or a
    `CompleteResult` with more than 100 values is cut to 100 with `total` = original size and
    `hasMore` = true (Decision 15); null `resultType` → `complete`; `null` → -32603 and a WARN.
  - `final class CompletionHandlers(CompletionRegistry, CompletionResultMapper, HandlerFailures, ObjectMapper wire)`;
    `completion/complete`: binds `context.arguments` plus `{argument.name: argument.value}`;
    known ref and argument without a completer → empty values; unknown ref or argument → -32602.
    Registered only when any completer exists; `completions` capability `Map.of()` exactly then.
  - `ConformanceCompletions`: completer for prompt `test_prompt_with_arguments`, argument `arg1`,
    returning the values from the scenario text that start with the partial value.

- [ ] **Step 1:** Write `CompletionSignatureTest` (`both_refs_fail`, `no_ref_fails`,
  `unsupported_return_type_fails`).
- [ ] **Step 2:** Write `CompletionRegistryTest` (`unknown_prompt_fails_startup`,
  `unknown_argument_fails_startup`, `parameter_outside_the_argument_set_fails`,
  `duplicate_completer_fails`, `template_variable_completer_registers`).
- [ ] **Step 3:** Write `CompletionResultMapperTest` (`over_one_hundred_values_are_cut_with_has_more`,
  `passthrough_keeps_total_and_has_more`).
- [ ] **Step 4:** Write `CompletionHandlersTest`: `completes_a_prompt_argument_validating_against_CompleteResult`,
  `context_arguments_bind_other_parameters`, `known_argument_without_completer_is_empty`,
  `unknown_prompt_is_invalid_params`, `unknown_ref_type_is_invalid_params`.
- [ ] **Step 5:** Run `./mvnw -pl clew-engine -am test`. Expected: FAIL.
- [ ] **Step 6:** Implement; scanner, conformance and docs as listed.
- [ ] **Step 7:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0 with `completion-complete` passing.
- [ ] **Step 8:** Commit `feat: completions (@ClewCompletion, completion/complete)`.

### Task 14: Tool schemas: user-supplied input schema and SEP-2243 headers

**Files:**
- Create: `clew-engine/.../engine/internal/ParamHeaders.java`.
- Modify: `clew-api/.../api/ClewTool.java` (+`inputSchema`), `ClewParam.java` (+`header`);
  `tool/ToolSignature`, `tool/RegisteredTool`, `tool/ToolSchemaGenerator`, `tool/ToolHandlers`,
  `handler/HandlerParameter` (+`String header`); `ClewHandlerScanner` (load the resource);
  `clew-http/.../ClewHttpController` (collect `Mcp-Param-*` headers into the context);
  `clew-conformance`: `JsonSchemaTool` becomes a normal `@Bean` with
  `@ClewTool(inputSchema = ...)`, and `ConformanceApp` drops its `ToolRegistry` bean and Javadoc
  claim; `clew-conformance/README.md` (app section, draft gaps); `CHANGELOG.md`.
- Test: `ToolSchemaGeneratorTest`, `ParamHeadersTest`, `ToolHandlersTest`,
  `ClewEngineAutoConfigurationTest`, `ClewHttpControllerTest`.

**Interfaces:**
- Produces:
  - `@ClewTool(String inputSchema() default "")`: a classpath resource path (no prefix, resolved
    with the bean class's class loader) holding the tool's input schema. The scanner reads it at
    startup; a missing resource, invalid JSON, a root that is not `"type": "object"`, a parameter
    absent from `properties`, or a required parameter absent from `required` fails startup naming
    the tool. Binding still follows the method signature.
  - `@ClewParam(String header() default "")`: the SEP-2243 header name suffix. Allowed only on a
    string-sourced, non-context tool parameter whose suffix matches `[A-Za-z0-9-]+`, unique per tool
    ignoring case; otherwise startup fails. The generated property gets `"x-mcp-header": "<suffix>"`.
    On prompts, templates and completions `header` fails startup.
  - `RegisteredTool.withInputSchema(ObjectNode schema)` returns a copy after the checks above
    (`IllegalStateException`).
  - `final class ParamHeaders`: `static Optional<String> decode(String raw)`: `=?base64?<b64>?=`
    (the whole value) → strict standard Base64 (padding required, alphabet only) decoded as UTF-8,
    empty if invalid; any other value → itself, literally.
  - `RequestContext.paramHeaders()` holds `Mcp-Param-*` values keyed by lower-cased suffix; a
    repeated header is a -32020 rejection in the controller.
  - `ToolHandlers.call`, before invoking: for each header parameter, a non-null argument requires
    a present, decodable header equal to the argument's text; a header without an argument, a
    missing header, an undecodable value or a mismatch → `ClewException.ProtocolError(-32020, ...)`
    (HTTP 400 through `ErrorStatus`).

- [ ] **Step 1:** Read the SEP-2243 section of the 2026-07-28 transport text (standard and custom
  headers). If it applies the Base64 form to `Mcp-Name` as well, extend `HeaderValidator` to
  decode `Mcp-Name` the same way in this task; record the finding in the commit message.
- [ ] **Step 2:** Write `ParamHeadersTest`: `literal_value_is_itself`, `valid_base64_decodes`,
  `missing_padding_is_invalid`, `non_alphabet_is_invalid`, `missing_suffix_is_literal`,
  `missing_prefix_is_literal` (the scenario's cases).
- [ ] **Step 3:** Add to `ToolSchemaGeneratorTest`: `header_parameter_carries_x_mcp_header`; to
  `ToolHandlersTest`: `matching_header_passes`, `missing_header_with_body_value_is_header_mismatch`,
  `mismatched_header_is_header_mismatch`, `invalid_base64_is_header_mismatch`; to
  `ClewEngineAutoConfigurationTest`: `input_schema_resource_replaces_the_generated_schema`,
  `missing_schema_resource_fails_startup`, `schema_without_a_parameter_fails_startup`,
  `header_on_a_record_parameter_fails_startup`; to `ClewHttpControllerTest`:
  `repeated_param_header_is_400`.
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am test`. Expected: FAIL.
- [ ] **Step 5:** Implement; convert the conformance app; update its README (the SEP-2243 draft
  gap is gone; add a header tool to the app only if `--suite draft` needs one to exercise it).
- [ ] **Step 6:** Run `./mvnw -Pci verify`, `clew-conformance/run-conformance.sh`, and the draft
  suite once (`--suite draft` per the conformance README). Expected: BUILD SUCCESS; exit 0;
  `json-schema-2020-12` still passing; the draft `http-custom-header-server-validation` result
  recorded in the conformance README.
- [ ] **Step 7:** Commit `feat(tools): user-supplied input schemas and SEP-2243 parameter headers`.

### Task 15: The application mapper binds and generates schemas

**Files:**
- Modify: `ClewEngineAutoConfiguration.java` (binding mapper = the application's `JsonMapper`
  via `ObjectProvider`, else a plain default; Javadoc's mapper paragraph); `clew-engine/.../tool/ToolSchemaGenerator.java`
  (property names from the binding mapper), `ToolResultMapper.java`, `ToolHandlers.java`,
  `HandlerFailures.java` and each `*Handlers`/`Registered*` constructor that takes a mapper
  (split into `wire` and `binding` where both are used); `CHANGELOG.md`, `llms.txt`.
- Test: `ToolSchemaGeneratorTest`, `ClewEngineAutoConfigurationTest`.

**Interfaces:**
- Produces:
  - No new property. The binding mapper is the application's `JsonMapper` bean when present,
    else a plain default `JsonMapper`; clew's wire mapper is never the binding mapper.
  - `ToolSchemaGenerator(ObjectMapper binding)`: victools gets a property-name override that asks
    the binding mapper's own bean introspection for each field and getter name, so a global
    `PropertyNamingStrategy` and Jackson annotations agree with binding. This replaces the Javadoc
    caveat about global naming strategies.
  - Wire uses (`JsonRpcCodec`, `valueToTree` of model records, list results) keep clew's mapper;
    binding uses (`HandlerInvoker`, `ToolResultMapper.structured`, `ToolError.details`,
    `ProtocolError.data`) take the binding mapper.

- [ ] **Step 1:** Add to `ToolSchemaGeneratorTest`: `global_snake_case_strategy_names_schema_properties`
  and `binding_reads_the_advertised_snake_case_name` (one record, one mapper with
  `PropertyNamingStrategies.SNAKE_CASE`).
- [ ] **Step 2:** Add to `ClewEngineAutoConfigurationTest`:
  `the_application_mapper_binds_arguments_results_and_schema` (a snake_case application mapper),
  `wire_format_ignores_the_application_mapper` (a `tools/list` and `server/discover` envelope with
  a snake_case application mapper keeps the spec's camelCase names),
  `without_an_application_mapper_a_default_mapper_binds`.
- [ ] **Step 3:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am test`. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run `./mvnw -Pci verify` and `clew-conformance/run-conformance.sh`. Expected:
  BUILD SUCCESS; exit 0.
- [ ] **Step 6:** Commit `feat(autoconfigure): the application mapper binds and generates schemas`.

### Task 16: Autoconfigure hardening: one origin rule, a real no-HTTP run

**Files:**
- Modify: `clew-spring-boot-autoconfigure/.../ClewProperties.java` (drop `requireOrigin`,
  `originProblem`, `parse`), `ClewHttpAutoConfiguration.toSettings` (rethrow with the property
  name), `clew-spring-boot-autoconfigure/pom.xml` (second surefire execution);
  `clew-http/.../ClewHttpSettings.java` only if the shared table finds a gap.
- Test: `clew-http/src/test/.../ClewHttpSettingsTest.java` (the case table),
  `ClewHttpAutoConfigurationTest`, `ClewWithoutHttpTest`.

**Interfaces:**
- Produces:
  - One origin rule: `ClewHttpSettings`. `toSettings` catches its `IllegalArgumentException` and
    throws one whose message starts `clew.http.allowed-origins: `.
  - A surefire execution `without-http` in autoconfigure that runs only `ClewWithoutHttpTest` with
    `<classpathDependencyExcludes>` for `org.jwcarman.clew:clew-http`,
    `org.springframework:spring-webmvc` and `org.springframework.boot:spring-boot-webmvc`; the
    default execution excludes that class. No `dependency:analyze` change.

- [ ] **Step 1:** Write the case table in `ClewHttpSettingsTest` as a `@ParameterizedTest` with
  `@MethodSource("origins")`: accepted (`https://app.example.com`, `http://localhost:8080`,
  `http://[::1]:3000`) and rejected (trailing slash, path, `*`, upper case, default port, userinfo,
  query, no scheme, trailing dot host), each with the message fragment. With one rule the table
  lives only there. Add to `ClewHttpAutoConfigurationTest`:
  `rejected_origin_fails_startup_naming_the_property` (trailing slash and upper case, asserting the
  `clew.http.allowed-origins: ` prefix and the settings' fragment), which proves the wiring.
- [ ] **Step 2:** Add `ClewWithoutHttpTest.http_classes_are_absent` asserting
  `Class.forName("org.jwcarman.clew.http.ClewHttpController")` throws `ClassNotFoundException`,
  so the test proves it ran without them.
- [ ] **Step 3:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`. Expected: FAIL
  (the class is present in the default run; the property tests still pass through
  `ClewProperties`).
- [ ] **Step 4:** Implement; run it again. Expected: PASS, with surefire reporting the
  `without-http` execution.
- [ ] **Step 5:** Run `./mvnw -Pci verify`. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `refactor(autoconfigure): one origin rule; run the engine without HTTP for real`.

### Task 17: Milestone gate

**Files:**
- Modify: `clew-conformance/expected-failures.yaml` (no M2 entry left), `clew-conformance/README.md`,
  `README.md`, `llms.txt`, `CHANGELOG.md`, `docs/index.md` (one status line), any Javadoc still
  promising a later milestone for M2 work.

- [ ] **Step 1:** Confirm `expected-failures.yaml` lists no scenario of milestone 2. Every entry
  today is M2, so `server:` becomes `[]` with the header comment kept (run the suite once to
  confirm it accepts an empty list; if not, remove the key and say so in the comment).
- [ ] **Step 2:** Run `grep -rn -i "milestone 2\|later milestone\|planned for" --include='*.java' --include='*.md' --include='*.txt' --include='*.yaml' . | grep -v docs/superpowers | grep -v target`.
  Expected: no line promising M2 work; reword any hit to match what shipped (carry-over 15).
- [ ] **Step 3:** Update `llms.txt` (the annotations, `ClewContext`/`Progress`,
  `ClewProtocolException`, the return-type rules), `README.md` (status line: tools, prompts,
  resources, templates and completions), and make the CHANGELOG `[Unreleased]` complete for M2.
- [ ] **Step 4:** Run the draft and pending suites once and update the conformance README's
  "Known draft-suite gaps" to what still fails, each with its owning milestone.
- [ ] **Step 5:** Run `./mvnw -Pci verify` at the root. Expected: BUILD SUCCESS, pristine output.
- [ ] **Step 6:** Run `clew-conformance/run-conformance.sh`. Expected: exit 0, every active
  scenario passing, none listed as expected.
- [ ] **Step 7:** Commit `test(conformance): every M2 scenario passes; no M2 expected failures`.
  The CI gate is the `Conformance` job (Task 3) green on the branch's pull request after James
  pushes.

---

## Out of scope for M2

These come later (see the roadmap). Add no extension points for them now:
- journal, `ctx.step`, `ctx.elicit`, `requestState` (M3);
- tasks and task progress through the store (M4);
- Redis (M5); OAuth2 and stored identity (M6);
- AOT schemas, native CI, Micrometer observations (M7);
- resource subscriptions, list-changed notifications, `subscriptions/listen`, pagination cursors,
  prompt templates, output-schema user overrides, cross-thread progress.
