# clew milestone 1: foundation, tools over HTTP — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A stateless MCP 2026-07-28 server. A Spring Boot app adds
`clew-streamable-http-spring-boot-starter`, annotates a method `@ClewTool`, and passes the
official conformance suite's discovery and tools scenarios over streamable
HTTP on the JVM.

**Architecture:**
- **`clew-engine`** owns:
  - JSON-RPC parsing and errors;
  - a method registry;
  - the tool parameter model, where one `ToolSignature` drives both the
    input schema and argument binding;
  - the `tools/*` and `server/discover` handlers.
- **`clew-http`** owns the HTTP endpoint and calls the engine through
  `ClewEngine.handle(...)` with a `ResponseSink`. The engine runs
  synchronously on the transport's virtual thread, and the transport
  cancels a request by interrupting that thread.
- **`clew-model`** holds the MCP wire records, written from the spec.

**Tech Stack:**
- Java 25 and Spring Boot 4.2.1, imported as a BOM.
- Jackson 3 (`tools.jackson`), managed by Boot.
- `org.jwcarman:oss-parent` 1.2.0.
- methodical 0.14.0 (core and jackson3) and Specular 0.6.0.
- victools jsonschema-generator 5.0.0.
- Tests: JUnit 5, AssertJ, networknt json-schema-validator 3.0.9 (test
  scope), and `@modelcontextprotocol/conformance` 0.2.0-alpha.10.

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md). Read §3, §5, §6, §7, §10, §13 and §15 before starting.
**Roadmap:** [`2026-12-17-clew-roadmap.md`](2026-12-17-clew-roadmap.md)

## Global Constraints

- **Clean authorship (design §15).** Do not open any file under
  `~/IdeaProjects/mocapi` or `~/IdeaProjects/ripcurl`, or their GitHub
  repos.
  - **Inputs:** the MCP 2026-07-28 spec (`schema.ts`/`schema.json` at the
    spec repo's `2026-07-28` release tag), the conformance suite, the
    design doc and this plan.
  - **Allowed:** reading the source of methodical and Specular as
    dependencies.
- **Protocol:** `2026-07-28` only. Reject any other version, implement
  nothing deprecated (Roots, Sampling, Logging), and handle no sessions.
- **Build:**
  - groupId `org.jwcarman.clew`, packages `org.jwcarman.clew.*`;
  - license header owner `James Carman`, Apache 2.0;
  - parent `org.jwcarman:oss-parent:1.2.0`, `java.release` 25;
  - `spring-boot-dependencies` 4.2.1 imported in `dependencyManagement`.
- **Every build must pass `./mvnw -Pci verify`.**
  - That covers `-Xlint:all -Werror`, Spotless (google-java-format),
    `dependency:analyze` with no warnings, and license headers.
  - Never suppress a warning, and never use star imports.
  - Zero SonarCloud issues.
- **TDD:** each behaviour gets a failing test first
  (superpowers:test-driven-development).
- **Commits:** the message ends with the attribution line
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Lean, fast, stable (design §2):**
  - `clew-api` holds only what users compile against.
  - Engine and transport classes that aren't API go in
    `org.jwcarman.clew.<module>.internal...` packages, except the types
    autoconfigure or other modules wire (`ClewEngine`, `RequestContext`,
    `ResponseSink`, `MethodRegistry`).
  - Nothing reflects on the request path: invokers, schemas and lookups
    are built at startup.
  - No locks on the request path.
- **Statelessness:** no field in any engine or transport bean may hold
  per-request or per-client state.
- **Spec-defined values:** take every wire value the plan doesn't spell
  out (field names, error codes such as unsupported protocol version)
  from `schema.ts`. Never invent one.

## Review Focus

These are inputs a user will hit that no feature test naturally covers.
Each one's test is added to the owning task below.

1. **A JSON array body (a JSON-RPC batch; MCP has none).** Expect one
   `-32600` Invalid Request error with HTTP 400. *Task 9.*
2. **A malformed JSON body.** Expect `-32700` Parse error with `"id": null`
   and HTTP 400, not a 500 or a Spring error page. *Tasks 4 and 9.*
3. **A tool throwing an unchecked exception.** Expect HTTP 200 with a
   `CallToolResult` where `isError: true` and the exception message as
   text. Not a JSON-RPC error, not a 500. *Task 7.*
4. **A missing required argument, or an argument of the wrong JSON type.**
   Expect JSON-RPC `-32602` naming the parameter, not a 500 or a
   `ClassCastException`. *Tasks 6 and 7.*
5. **The client disconnecting mid-call.** Expect the handler thread to be
   interrupted, nothing written after the disconnect, and no ERROR-level
   log. *Task 9.*

---

## File structure

```
clew/
  pom.xml                                   reactor: parent oss-parent, Boot BOM, modules
  clew-bom/pom.xml
  clew-api/        org.jwcarman.clew.api                    user-facing: @ClewTool, @ClewParam (more in later milestones)
  clew-model/      org.jwcarman.clew.model                  MCP wire records
  clew-engine/     org.jwcarman.clew.engine                 ClewEngine, RequestContext, ResponseSink
                   org.jwcarman.clew.engine.jsonrpc         messages, codec, errors
                   org.jwcarman.clew.engine.dispatch        MethodRegistry, MethodHandler
                   org.jwcarman.clew.engine.tool            ToolSignature, ToolRegistry,
                                                            ToolInvoker, ToolResultMapper, ToolHandlers
                   org.jwcarman.clew.engine.discover        DiscoverHandler
  clew-http/       org.jwcarman.clew.http                   ClewHttpController, HeaderValidator, HttpResponseSink
  clew-spring-boot-autoconfigure/
                   org.jwcarman.clew.autoconfigure          ClewEngineAutoConfiguration, ClewHttpAutoConfiguration,
                                                            ClewProperties
  clew-streamable-http-spring-boot-starter/pom.xml          engine + http + autoconfigure
  clew-conformance/                         runnable app + run script (not deployed)
  spike/native/                             throwaway native spike (not in the reactor)
  docs/notes/native-spike.md
```

---

### Task 1: Project skeleton on the repo standard

**Files:**
- Create: `pom.xml`, `clew-bom/pom.xml`, plus a `pom.xml` for each module
  listed above (except `spike/`); `.mvn/` and `mvnw`/`mvnw.cmd` (Maven
  3.10.0); `README.md`; `CHANGELOG.md` (Keep a Changelog, with an empty
  `[Unreleased]`); `LICENSE` (Apache 2.0).
- Create: everything the `oss-repo-standard` skill requires:
  - community files;
  - `.github/workflows/maven.yml`, `maven-publish.yml`, `mutation.yml`,
    `codeql.yml`, `scorecard.yml` and `docs.yml`, each calling the shared
    workflows pinned by SHA;
  - `dependabot.yml`.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/SkeletonTest.java`
  (a placeholder, deleted in Task 4).

**Interfaces:**
- Produces: the reactor. Module artifactIds are exactly `clew-bom`,
  `clew-api`, `clew-model`, `clew-engine`, `clew-http`,
  `clew-spring-boot-autoconfigure`, `clew-streamable-http-spring-boot-starter` and
  `clew-conformance`.
- `clew-conformance` sets `<maven.deploy.skip>true</maven.deploy.skip>` and
  the central-publishing `skipPublishing`.

- [ ] **Step 1:** Run `git init` (already done) and write the root `pom.xml`:
  - parent `org.jwcarman:oss-parent:1.2.0`;
  - `<java.release>25</java.release>`;
  - `url` and `scm` set to `https://github.com/jwcarman/clew`;
  - `dependencyManagement` importing
    `org.springframework.boot:spring-boot-dependencies:4.2.1` with
    `scope=import`, plus versions for `methodical-core` and
    `methodical-jackson3` 0.14.0, `specular` 0.6.0,
    `jsonschema-generator` 5.0.0 and `json-schema-validator` 3.0.9.
  - The compiler plugin adds `-parameters`, using
    `combine.children="append"` so the parent's `-Xlint:all -Werror`
    stay.
- [ ] **Step 2:** Create each module's pom with its dependencies:
  - **model:** `jackson-annotations`.
  - **api:** model only. It's the user-facing semver contract: no Spring
    and no engine types.
  - **engine:** api, model, methodical-core, methodical-jackson3, specular,
    jsonschema-generator, and `spring-context` (annotations only).
  - **http:** engine and `spring-boot-starter-webmvc`.
  - **autoconfigure:** engine, http (optional), and
    `spring-boot-autoconfigure`.
  - **starter:** api, engine, http and autoconfigure.

  Let `dependency:analyze` guide what's declared.
- [ ] **Step 3:** Apply the `oss-repo-standard` skill to the repo: run its
  checks and add what's missing.
- [ ] **Step 4:** Write `SkeletonTest` with one test asserting `true`, so
  surefire runs.
- [ ] **Step 5:** Run `./mvnw -Pci verify`. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Run the `oss-repo-standard` skill's audit. Expected: every
  check passes, or fails only because the GitHub repo doesn't exist yet
  (settings and labels), which the skill reports as remote checks.
- [ ] **Step 7:** Commit with `build: project skeleton on oss-parent and the repo standard`.

### Task 2: Native spike

This is a throwaway spike: no TDD, and outside the reactor. Its
deliverable is the findings document.

**Files:**
- Create: `spike/native/pom.xml`, a Spring Boot 4.2.1 app with parent
  `spring-boot-starter-parent` 4.2.1 and the `native-maven-plugin`.
- Create: `spike/native/src/main/java/spike/SpikeApp.java`.
- Create: `docs/notes/native-spike.md`.

**The spike app:**
1. On startup, builds a `MethodInvoker<JsonNode>` with
   `MethodInvoker.builder(method, bean, JsonNode.class).resolver(new Jackson3ParameterResolver(mapper)).build()`
   for a bean method `String greet(List<Person> people, Box<Person> box)`,
   where `Person` and `Box<T>` are records.
2. Invokes it with JSON arguments.
3. Asserts the elements are real `Person` instances.
4. Resolves `TypeRef` type variables for a `class PersonTool extends Base<Person>`.
5. Runs victools to generate the input schema for `Person`.
6. Prints `OK`.

It registers `INVOKE` and binding hints through a `RuntimeHintsRegistrar`
for the spike's own types only.

- [ ] **Step 1:** Run `./mvnw -f spike/native/pom.xml spring-boot:run`. Expected output: `OK`.
- [ ] **Step 2:** Run `./mvnw -f spike/native/pom.xml -Pnative native:compile`, then run the binary. Expected output: `OK`.
- [ ] **Step 3:** Record in `docs/notes/native-spike.md`:
  - whether each of methodical, Specular and victools worked in native;
  - any reflection, resource or proxy errors, with the exact error;
  - which hints clew must register itself (for clew's own and user types)
    versus which are library gaps.
- [ ] **Step 4:** For each library gap, write a short issue description in
  the findings doc, under "Upstream". The controller relays these to the
  methodical and Specular stewardship sessions. clew must not add hints
  for library internals.
- [ ] **Step 5:** Commit with `docs: native spike findings` (the spike directory and notes).

### Task 3: MCP model for discovery and tools

**Files:**
- Create in `clew-model/src/main/java/org/jwcarman/clew/model/`, as
  records, 1:1 with `schema.ts`:
  - `Implementation`;
  - `ServerCapabilities`, with only the tools capability populated in M1;
    other fields may be null;
  - `DiscoverResult`;
  - `Tool` and `ToolAnnotations`;
  - `ListToolsResult`;
  - `CallToolRequestParams`;
  - `CallToolResult`;
  - sealed `ContentBlock` with `TextContent`, `ImageContent`,
    `AudioContent`, `ResourceLink` and `EmbeddedResource`;
  - `ResourceContents`, sealed, with `TextResourceContents` and
    `BlobResourceContents` (needed by `EmbeddedResource`);
  - `ProtocolVersion`, with `String CURRENT = "2026-07-28"`.
- Create: `clew-model/src/test/resources/mcp/schema.json`, copied from the
  spec repo's `2026-07-28` tag (record the source URL and commit in
  `clew-model/src/test/resources/mcp/SOURCE.md`).
- Test: `clew-model/src/test/java/org/jwcarman/clew/model/SchemaConformanceTest.java`.

**Interfaces:**
- Produces: the record types above.
  - Field names and nullability follow `schema.ts` exactly.
  - Optional fields are nullable and omitted when null, via
    `@JsonInclude(NON_NULL)`.
  - The `_meta` fields are `Map<String, Object>` named `meta`, with
    `@JsonProperty("_meta")`.
  - Polymorphic `ContentBlock` uses `@JsonTypeInfo(property = "type")`
    with the spec's type names.

- [ ] **Step 1:** Write `SchemaConformanceTest`. It's parameterized over one
  sample instance per record type. For each, it serializes with a default
  Jackson 3 `JsonMapper`, then validates the result against the matching
  `#/definitions/<Name>` in `schema.json` using the networknt validator.
  It asserts no validation messages.
- [ ] **Step 2:** Run `./mvnw -pl clew-model test`. Expected: FAIL (types don't exist).
- [ ] **Step 3:** Write the records from `schema.ts`.
- [ ] **Step 4:** Run `./mvnw -pl clew-model -Pci verify`. Expected: PASS.
- [ ] **Step 5:** Commit with `feat(model): MCP 2026-07-28 types for discovery and tools`.

### Task 4: JSON-RPC core

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/jsonrpc/`:
  - `JsonRpcMessage` (sealed);
  - `JsonRpcRequest`;
  - `JsonRpcNotification`;
  - `JsonRpcResponse` (sealed);
  - `JsonRpcResult`;
  - `JsonRpcError`;
  - `JsonRpcCodec`;
  - `ClewException` (sealed);
  - `ErrorCodes`.
- Test: `JsonRpcCodecTest`, `ClewExceptionTest`. Delete `SkeletonTest`.

**Interfaces:**
- Produces:
  - `record JsonRpcRequest(JsonNode id, String method, JsonNode params) implements JsonRpcMessage`;
  - `record JsonRpcNotification(String method, JsonNode params) implements JsonRpcMessage`;
  - `record JsonRpcResult(JsonNode id, JsonNode result) implements JsonRpcResponse`;
  - `record JsonRpcError(JsonNode id, int code, String message, JsonNode data) implements JsonRpcResponse`;
  - `JsonRpcResponse extends JsonRpcMessage`.
  - `final class JsonRpcCodec`, constructed with `JsonRpcCodec(ObjectMapper mapper)`:
    - `JsonRpcMessage parse(JsonNode body)` throws `ClewException`;
    - `JsonNode write(JsonRpcResponse response)`;
    - `JsonNode write(JsonRpcNotification notification)`.
  - `sealed class ClewException extends RuntimeException` with
    `int code()` and `JsonNode data()`, and these **nested** static
    final subclasses (referenced as `ClewException.InvalidParams` and so
    on)
    `ParseError(-32700)`, `InvalidRequest(-32600)`,
    `MethodNotFound(-32601)`, `InvalidParams(-32602)`,
    `InternalError(-32603)` and `ProtocolError(int code, String message)`.
    `ProtocolError` is for spec-defined MCP codes such as `-32020`.
  - `ErrorCodes`: `int` constants for the codes above, plus
    `HEADER_MISMATCH = -32020`.

- [ ] **Step 1:** Write `JsonRpcCodecTest`:
  - `parsesRequestWithNumericAndStringIds`;
  - `parsesNotificationWithoutId`;
  - `rejectsArrayBodyAsInvalidRequest`: `[{...}]` gives `InvalidRequest`
    (Review Focus 1);
  - `rejectsMissingJsonrpcVersion`, which also covers `"jsonrpc":"1.0"`;
  - `rejectsNonStringMethod`;
  - `writesResultWithJsonrpc20`, asserting the output contains
    `"jsonrpc":"2.0"`, the id and the result;
  - `writesErrorWithNullIdWhenUnknown`, asserting `"id":null`
    (Review Focus 2).
- [ ] **Step 2:** Run `./mvnw -pl clew-engine test -Dtest=JsonRpcCodecTest`. Expected: FAIL.
- [ ] **Step 3:** Implement. Parsing is structural over `JsonNode`; nothing
  binds `params` at this layer.
- [ ] **Step 4:** Run the test again. Expected: PASS.
- [ ] **Step 5:** Commit with `feat(engine): JSON-RPC 2.0 messages, codec and errors`.

### Task 5: Engine, dispatch and the engine/transport contract

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/`:
  - `ClewEngine`;
  - `RequestContext`;
  - `ResponseSink`;
  - `dispatch/MethodRegistry`;
  - `dispatch/MethodHandler`.
- Test: `ClewEngineTest`, `MethodRegistryTest`.

**Interfaces:**
- Produces:
  - `record RequestContext(String protocolVersion, Map<String, Object> attributes)`.
    `attributes` is for the transport's own use. Identity arrives in
    milestone 6.
  - `interface ResponseSink { void notify(JsonRpcNotification n); void respond(JsonRpcResponse r); }`.
    - A sink accepts any number of `notify` calls, then exactly one
      `respond`.
    - After `respond`, every call throws `IllegalStateException`.
    - The engine never calls `notify` after `respond`.
  - `@FunctionalInterface interface MethodHandler { JsonNode handle(JsonNode params, RequestContext ctx, ResponseSink sink); }`.
    - It returns the `result`.
    - It throws `ClewException` for errors.
    - It may call `sink.notify(...)` before returning.
  - `final class MethodRegistry`:
    - `MethodRegistry register(String method, MethodHandler handler)`
      throws `IllegalStateException` if the method is already registered;
    - `Optional<MethodHandler> find(String method)`.
  - `final class ClewEngine`:
    - constructed with `ClewEngine(MethodRegistry registry, JsonRpcCodec codec)`;
    - `void handle(JsonRpcMessage message, RequestContext ctx, ResponseSink sink)`;
    - `void handleNotification(JsonRpcNotification n, RequestContext ctx)`.
    - It runs synchronously on the caller's thread. The transport cancels
      by interrupting that thread. This is the design's "cancel callback",
      realised as interruption.

- [ ] **Step 1:** Write `ClewEngineTest`, using a recording `ResponseSink` fake:
  - `dispatchesRequestToRegisteredHandlerAndRespondsWithResult`;
  - `unknownMethodRespondsMethodNotFound` (`-32601`, echoing the request
    id);
  - `handlerClewExceptionBecomesJsonRpcError`, preserving code and data;
  - `handlerUncheckedExceptionBecomesInternalErrorWithoutLeakingStackTrace`;
  - `rejectsUnsupportedProtocolVersion`. When `ctx.protocolVersion` is not
    `2026-07-28`, it responds with the unsupported-protocol-version error
    `schema.ts` defines, never invoking the handler;
  - `notificationsFromHandlerPrecedeResponse`;
  - `interruptedHandlerStillRespondsOnceOrNotAtAll`. A handler that
    observes interruption and throws `InterruptedException` (wrapped)
    leaves the sink with at most one response and no ERROR log.
- [ ] **Step 2:** Write `MethodRegistryTest`: `duplicateRegistrationFails`
  and `findReturnsEmptyForUnknown`.
- [ ] **Step 3:** Run `./mvnw -pl clew-engine test`. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the tests again. Expected: PASS.
- [ ] **Step 6:** Commit with `feat(engine): dispatch and the engine/transport contract`.

### Task 6: Tool parameter model

**Files:**
- Create in `clew-api/src/main/java/org/jwcarman/clew/api/`: `ClewTool` and
  `ClewParam` (annotations).
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/tool/`:
  - `ToolSignature`;
  - `ToolParameter`;
  - `ToolSchemaGenerator`;
  - `ToolInvoker`.
- Test: `ToolSignatureTest`, `ToolSchemaGeneratorTest`, `ToolInvokerTest`.

**Interfaces:**
- Produces:
  - `@ClewTool(String name() default "", String title() default "", String description() default "")`
    on methods. An empty name means the method name, converted to
    kebab-case.
  - `@ClewParam(String name() default "", String description() default "", boolean required() default true)`
    on parameters.
    - An empty name falls back to methodical's `@Named`, then to the
      parameter name. oss-parent doesn't pass `-parameters`, so
      clew's root pom adds `<arg>-parameters</arg>` to the compiler
      configuration (Task 1), combining with the parent's args rather than
      replacing them.
    - Parameters of type `Optional<T>` are never required.
  - `record ToolParameter(String name, TypeRef<?> type, boolean required, String description)`.
  - `record ToolSignature(String name, String title, String description, Method method, Class<?> beanClass, List<ToolParameter> parameters)`,
    with:
    - `static ToolSignature of(Method method, Class<?> beanClass)`, which
      resolves each parameter's generic type against `beanClass` with
      Specular `TypeRef`, so type variables bound by a subclass resolve;
  - `final class ToolSchemaGenerator`:
    - `ObjectNode inputSchema(ToolSignature sig)`;
    - it uses **one** victools `SchemaBuilder`
      (`buildMultipleSchemaDefinitions()`) across all parameters, then
      `collectDefinitions(...)`;
    - it emits `type: object`, `properties`, `required` and `$defs` (when
      non-empty), plus each property's `description` from `@ClewParam`.
  - `final class ToolInvoker`:
    - `ToolInvoker(ToolSignature sig, Object bean, ObjectMapper mapper)`;
    - `Object invoke(JsonNode arguments)`;
    - it builds a methodical `MethodInvoker<JsonNode>` once, using a
      clew-owned resolver keyed by `ToolParameter.name`, reading the
      argument into the full generic type
      (`mapper.readerFor(mapper.constructType(param.type().type()))`);
    - a missing required argument, or one that fails to deserialize,
      throws `ClewException.InvalidParams` naming the parameter (Review
      Focus 4).

- [ ] **Step 1:** Write `ToolSignatureTest`:
  - `defaultNameIsKebabCaseOfMethodName`: `getWeather` becomes
    `get-weather`;
  - `paramNameFromClewParamThenNamedThenParameterName`;
  - `optionalParameterIsNotRequired`;
  - `typeVariableResolvedAgainstSubclass`: `class PersonTool extends Base<Person>`
    with `Base<T>` method `m(T value)` gives a parameter type of `Person`.
- [ ] **Step 2:** Write `ToolSchemaGeneratorTest`, with a helper
  `assertAllRefsResolve(root)` that walks every `$ref` and asserts its
  target exists:
  - `sharedTypeAcrossParametersEmitsDefs`: two `Money` parameters give
    `$defs.Money`, and all refs resolve;
  - `repeatedTypeInsideOneRecordEmitsDefs`: `Pair(Money a, Money b)`;
  - `genericListDescribesElementType`: `List<Item>` gives `items` with
    `Item`'s properties or a resolving `$ref`;
  - `requiredListMatchesSignature`;
  - `descriptionsFromClewParam`.
- [ ] **Step 3:** Write `ToolInvokerTest`:
  - `bindsListElementsToDeclaredType`: elements are `Item` instances;
  - `bindsGenericRecord`: `Box<Item>`;
  - `bindsTypeVariableFromSubclass`;
  - `missingRequiredArgumentIsInvalidParamsNamingIt`;
  - `wrongJsonTypeIsInvalidParamsNamingIt`: `"qty": "lots"` for an `int`;
  - `absentOptionalBindsEmpty`.
- [ ] **Step 4:** Run `./mvnw -pl clew-engine test`. Expected: FAIL.
- [ ] **Step 5:** Implement. If methodical's built-in jackson3 resolver
  already binds by name into the generic type and can report missing
  values, use it, and drop the clew-owned resolver. Decide by test, not
  by guess.
- [ ] **Step 6:** Run the tests again. Expected: PASS.
- [ ] **Step 7:** Commit with `feat(engine): one tool parameter model for schema and binding`.

### Task 7: Tool registry, result mapping and `tools/*` handlers

**Files:**
- Create in `clew-engine/src/main/java/org/jwcarman/clew/engine/tool/`:
  - `ToolRegistry`;
  - `RegisteredTool`;
  - `ToolResultMapper`;
  - `ToolHandlers`.
- Test: `ToolResultMapperTest`, `ToolHandlersTest`.

**Interfaces:**
- Consumes: `ToolSignature`, `ToolSchemaGenerator`, `ToolInvoker` (Task 6);
  `MethodRegistry`, `MethodHandler` (Task 5); model types (Task 3).
- Produces:
  - `record RegisteredTool(ToolSignature signature, ObjectNode inputSchema, ToolInvoker invoker)`.
  - `final class ToolRegistry`:
    - `void register(RegisteredTool tool)` throws on a duplicate name;
    - `List<RegisteredTool> all()` returns tools in registration order;
    - `Optional<RegisteredTool> find(String name)`.
  - `final class ToolResultMapper`, with `CallToolResult map(Object returnValue)`.
    **The single place the result mapping lives (design §7):**
    - a `CallToolResult` passes through unchanged;
    - a `String` becomes one `TextContent`;
    - a `ContentBlock` becomes a one-element `content` list;
    - `null` or `void` becomes empty content;
    - any other object becomes `structuredContent` (as JSON), plus one
      `TextContent` holding the same JSON serialized.
  - `final class ToolHandlers`, constructed with
    `ToolHandlers(ToolRegistry tools, ToolResultMapper mapper, ObjectMapper json)`.
    `void registerWith(MethodRegistry registry)` registers:
    - **`tools/list`:** every tool's `Tool` descriptor, with name, title,
      description and inputSchema. No pagination: `nextCursor` is never
      set.
    - **`tools/call`:**
      - an unknown name throws `InvalidParams`;
      - a `ClewException` from the tool propagates as a JSON-RPC error;
      - any other exception from the tool returns
        `CallToolResult(isError = true)` with the exception message as
        text (Review Focus 3).

- [ ] **Step 1:** Write `ToolResultMapperTest`, with one test per mapping
  rule above.
- [ ] **Step 2:** Write `ToolHandlersTest`, driving the handlers through a
  real `ClewEngine` with a recording sink:
  - `listReturnsAllToolsWithSchemas`;
  - `callBindsArgumentsAndMapsResult`;
  - `callUnknownToolIsInvalidParams`;
  - `toolRuntimeExceptionIsErrorResultNotJsonRpcError` (Review Focus 3);
  - `toolMissingArgumentIsJsonRpcInvalidParams` (Review Focus 4);
  - `clewExceptionFromToolIsJsonRpcError`.
- [ ] **Step 3:** Run `./mvnw -pl clew-engine test`. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the tests again. Expected: PASS.
- [ ] **Step 6:** Commit with `feat(engine): tools/list and tools/call`.

### Task 8: `server/discover`

**Files:**
- Create: `clew-engine/src/main/java/org/jwcarman/clew/engine/discover/DiscoverHandler.java`.
- Test: `DiscoverHandlerTest`.

**Interfaces:**
- Consumes: `Implementation`, `ServerCapabilities`, `DiscoverResult` (Task 3).
- Produces: `DiscoverHandler`, constructed with
  `DiscoverHandler(Implementation serverInfo, ServerCapabilities capabilities, ObjectMapper json)`.
  `void registerWith(MethodRegistry registry)` registers
  `server/discover`. The result follows `schema.ts`'s `DiscoverResult`:
  supported protocol versions exactly `["2026-07-28"]`, plus serverInfo,
  capabilities and any instructions field the spec defines (null in M1).

- [ ] **Step 1:** Write `DiscoverHandlerTest`:
  - `reportsOnlyProtocolVersion20260728`;
  - `reportsServerInfo`;
  - `advertisesToolsCapabilityOnlyWhenToolsRegistered`;
  - `resultValidatesAgainstSchemaJson`, reusing Task 3's validator
    approach.
- [ ] **Step 2:** Run it. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run it again. Expected: PASS.
- [ ] **Step 5:** Commit with `feat(engine): server/discover`.

### Task 9: Streamable HTTP transport

**Files:**
- Create in `clew-http/src/main/java/org/jwcarman/clew/http/`:
  - `ClewHttpController`;
  - `HeaderValidator`;
  - `HttpResponseSink`;
  - `ClewHttpSettings`.
- Test: `HeaderValidatorTest`, `ClewHttpControllerTest` (MockMvc),
  `ClewHttpDisconnectIT` (real port).

**Interfaces:**
- Consumes: `ClewEngine`, `JsonRpcCodec`, `RequestContext`, `ResponseSink`
  (Tasks 4 and 5).
- Produces:
  - `record ClewHttpSettings(String path, List<String> allowedOrigins)`.
    The default path is `/mcp`. An empty `allowedOrigins` means the
    `Origin` header must be absent, or match the request's own host.
  - `final class HeaderValidator`, with
    `void validate(HttpHeaders headers, JsonRpcMessage message)`. It
    throws `ClewException.ProtocolError(-32020, ...)` when:
    - `MCP-Protocol-Version` is missing, or differs from the body's
      `_meta` `io.modelcontextprotocol/protocolVersion` when that is
      present;
    - `Mcp-Method` is missing or differs from the body's `method`;
    - `Mcp-Name` is missing or wrong on `tools/call` (it must equal
      `params.name`).

    Other methods with `Mcp-Name` follow the spec; ignore it in M1 if the
    spec doesn't require rejecting it.
  - `ClewHttpController` is a `@Controller` class with
    `@RequestMapping("${clew.http.path:/mcp}")`. It isn't
    component-scanned: autoconfigure registers it as a bean. On
    `POST {path}`:
    1. Check `Accept`. It must allow both `application/json` and
       `text/event-stream`; otherwise respond `406`.
    2. Check `Origin`; reject with `403`.
    3. Parse the body. A parse failure gets `400` with `-32700`; an array
       gets `400` with `-32600`.
    4. Validate the headers. A failure gets `400` with `-32020`.
    5. A notification is handed to `engine.handleNotification` on a
       virtual thread, and the response is `202` with no body.
    6. A request runs `engine.handle` on a new virtual thread with an
       `HttpResponseSink`.
    - **`HttpResponseSink` is lazy.**
      - If `respond` comes first, it writes `application/json` with
        `200`.
      - If `notify` comes first, it commits `text/event-stream` with
        `X-Accel-Buffering: no` (Spring `SseEmitter` scoped to this POST),
        writes each notification as an SSE `message` event, then writes
        the response and completes.
    - **Status codes:**
      - an unknown method's `-32601` response maps to HTTP `404` (JSON
        path only);
      - other JSON-RPC errors are `200` with the error body;
      - once committed as SSE, everything is in-stream.
    - **Disconnect:** when the client disconnects (the emitter's
      completion or error callback, or an async timeout or error on the
      JSON path), the handler's virtual thread is interrupted. The sink
      then drops writes silently (DEBUG log), with no ERROR (Review
      Focus 5).
    - **Other methods:** `GET {path}` and `DELETE {path}` return `405`
      with `Allow: POST`. `Mcp-Session-Id` and `Last-Event-ID` are
      ignored.

- [ ] **Step 1:** Write `HeaderValidatorTest`:
  - `missingProtocolVersionIsHeaderMismatch`;
  - `protocolVersionDiffersFromBodyMetaIsHeaderMismatch`;
  - `methodHeaderMustMatchBody`;
  - `nameHeaderRequiredOnToolsCall`;
  - `nameHeaderMustMatchToolName`;
  - `validHeadersPass`.
- [ ] **Step 2:** Write `ClewHttpControllerTest` (MockMvc, async dispatch)
  against a test engine with a tool that returns a string, one that
  emits a notification then returns, and one that throws:
  - `jsonResponseWhenNoNotifications`: `200`, `application/json`;
  - `sseResponseWhenHandlerNotifiesFirst`: `text/event-stream`, a
    notification event then a response event;
  - `notificationGets202NoBody`;
  - `malformedJsonIs400ParseErrorNullId` (Review Focus 2);
  - `arrayBodyIs400InvalidRequest` (Review Focus 1);
  - `headerMismatchIs400With32020`;
  - `unknownMethodIs404`;
  - `missingAcceptIs406`;
  - `badOriginIs403`;
  - `getAndDeleteAre405WithAllowPost`;
  - `sessionIdHeaderIgnored`.
- [ ] **Step 3:** Write `ClewHttpDisconnectIT` (`@SpringBootTest(webEnvironment = RANDOM_PORT)`,
  Java `HttpClient`):
  - `clientDisconnectInterruptsHandler`. A tool blocks on a latch and
    records `Thread.currentThread().isInterrupted()` or catches
    `InterruptedException`. The client sends the request, then cancels
    the `HttpClient` future or closes the connection. The test asserts
    within 5 s that the tool observed the interrupt and no ERROR log
    was written, using a logback `ListAppender` (Review Focus 5).
- [ ] **Step 4:** Run `./mvnw -pl clew-http -am verify`. Expected: FAIL.
- [ ] **Step 5:** Implement.
- [ ] **Step 6:** Run `./mvnw -pl clew-http -am -Pci verify`. Expected: PASS.
- [ ] **Step 7:** Commit with `feat(http): streamable HTTP transport`.

### Task 10: Auto-configuration and starter

**Files:**
- Create in `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/`:
  - `ClewProperties`;
  - `ClewEngineAutoConfiguration`;
  - `ClewHttpAutoConfiguration`;
  - `ClewToolScanner`.
- Create: `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
- Create: `clew-streamable-http-spring-boot-starter/pom.xml`, with no code.
- Test: `ClewEngineAutoConfigurationTest`, `ClewHttpAutoConfigurationTest`
  (`ApplicationContextRunner`), and `StarterSmokeIT` (a full app on a
  random port).

**Interfaces:**
- Consumes: everything from Tasks 4–9.
- Produces:
  - `@ConfigurationProperties("clew") record ClewProperties(Server server, Http http)`, where:
    - `Server(String name, String version, String title)` has defaults
      name = `spring.application.name`, or `clew-server`, and version =
      `0.0.0`;
    - `Http(String path, List<String> allowedOrigins)` has default path
      `/mcp`.
  - Beans, each `@ConditionalOnMissingBean`: `JsonRpcCodec`,
    `MethodRegistry`, `ToolRegistry`, `ToolSchemaGenerator`,
    `ToolResultMapper`, `ClewEngine`, and the `ClewHttpController` plus
    its handler mapping.
  - `ClewToolScanner` is a `SmartInitializingSingleton`. It finds
    `@ClewTool` methods on all beans with
    `MethodIntrospector.selectMethods` and
    `AnnotatedElementUtils.findMergedAnnotation`, builds the
    `RegisteredTool`s, and registers `ToolHandlers` and `DiscoverHandler`
    with the `MethodRegistry`. A duplicate tool name fails startup with a
    message naming both beans.

- [ ] **Step 1:** Write the `ApplicationContextRunner` tests:
  - `enginePresentWithDefaults`;
  - `discoversClewToolBeans`;
  - `duplicateToolNameFailsStartupNamingBothBeans`;
  - `userBeanOverridesDefault` (a custom `ToolResultMapper`);
  - `httpAutoConfigOnlyWithWebMvc`;
  - `propertiesBind` (`clew.http.path=/x`, `clew.server.name=y`).
- [ ] **Step 2:** Write `StarterSmokeIT`. A minimal `@SpringBootApplication`
  with one `@ClewTool` answers `server/discover`, `tools/list` and
  `tools/call` over real HTTP with the right headers.
- [ ] **Step 3:** Run `./mvnw -pl clew-spring-boot-autoconfigure,clew-streamable-http-spring-boot-starter -am verify`. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run with `-Pci`. Expected: PASS.
- [ ] **Step 6:** Commit with `feat(autoconfigure): Spring Boot auto-configuration and starter`.

### Task 11: Conformance app and the milestone gate

**Files:**
- Create: `clew-conformance/src/main/java/org/jwcarman/clew/conformance/ConformanceApp.java`.
  It's a Spring Boot app on port 8081 with whatever tools the suite's
  tools scenarios require. Read the scenario list with
  `npx @modelcontextprotocol/conformance@0.2.0-alpha.10 server --list`.
- Create: `clew-conformance/run-conformance.sh`. It starts the app, runs
  `npx @modelcontextprotocol/conformance@0.2.0-alpha.10 server --url http://localhost:8081/mcp --spec-version 2026-07-28 --expected-failures clew-conformance/expected-failures.yaml`,
  stops the app, and exits with the suite's status.
- Create: `clew-conformance/expected-failures.yaml`. It lists only the
  scenarios for later milestones (prompts, resources, completions,
  elicitation, tasks, auth), each commented with its milestone number.
- Create: `clew-conformance/README.md`.

- [ ] **Step 1:** List the scenarios, and sort each into "M1 must pass" or
  "later milestone (expected failure)". Discovery, tools, headers, errors
  and transport scenarios are all M1.
- [ ] **Step 2:** Run `clew-conformance/run-conformance.sh`. Expected:
  failures in M1 scenarios.
- [ ] **Step 3:** Fix each M1 failure in the module that owns it. Add a
  regression test there first (TDD), then the fix.
- [ ] **Step 4:** Run `clew-conformance/run-conformance.sh`. Expected: exit
  0, with every M1 scenario passing and only listed scenarios failing.
- [ ] **Step 5:** Run `./mvnw -Pci verify` at the root. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Update `CHANGELOG.md` `[Unreleased]` with the M1 features.
- [ ] **Step 7:** Commit with `test(conformance): conformance app; M1 scenarios pass on the JVM`.

---

## Out of scope for M1

These come later (see the roadmap):
- prompts, resources and completions;
- the journal, elicitation and steps;
- tasks;
- Redis;
- OAuth2;
- AOT schemas and native CI;
- Micrometer observations.

Do not add extension points for them now.
