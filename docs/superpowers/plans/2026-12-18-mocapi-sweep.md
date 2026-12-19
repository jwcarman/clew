# mocapi sweep: where the older framework is still ahead

**Date:** 2026-12-18
**Scope:** read-only comparison of mocapi (`~/IdeaProjects/mocapi`, prior art) against clew
(`~/IdeaProjects/clew`, `main`). This lists only the places where mocapi is better or has something
clew lacks, ranked by how much each matters to clew users. Areas already known and decided are
left out: Bean Validation, guards, the interceptor/customizer SPI, opaque-token OAuth2, audit, the
OTel bundle, actuator, MCP Apps, Mustache, the Substrate store, the deprecated primitives, tasks-only
cancel, HTTP transport parity, stdio (M8), tasks hardening and OAuth2 (in progress).

Paths below start at each repo root. mocapi's server code is under
`mocapi-server/src/main/java/com/callibrity/mocapi/server/`, written `ms/` below. clew's engine
code is under `clew-engine/src/main/java/org/jwcarman/clew/engine/`, written `ce/` below.

Sizes: **S** is about a day or less, **M** a few days, **L** a week or more.

---

## Ranked items

### 1. Nested record fields are never `required` in tool schemas (S, before 0.1.0)

- **mocapi:** `ms/tools/schema/DefaultMethodSchemaGenerator.java` registers
  `forFields().withRequiredCheck(...)`. Every field of a record or POJO is required unless it is an
  `Optional`, `@Nullable` or `@Schema(requiredMode = NOT_REQUIRED)`. Nested types therefore get a
  correct `required` array.
- **clew:** `ce/tool/ToolSchemaGenerator.java` sets no required check and does not enable the
  Jackson module's `RESPECT_JSONPROPERTY_REQUIRED`. Only the top level gets `required`, built from
  the method parameters. A record argument such as `Order(String sku, int qty)` comes out as an
  object with no required properties, in both the input and the output schema. `ElicitationShape`
  already uses the rule "every non-`Optional` component is required", so tool schemas and
  elicitation schemas disagree.
- **Why it matters:** models treat properties that are not required as optional. They leave out
  fields the tool needs, and Jackson then binds those fields as `null`. Output schemas also fail to
  promise fields that are always present. Most real tools take a record, so this is the most common
  schema in use.
- **Suggestion:** apply the same rule as the top level and elicitation: a record component (or bean
  property) is required unless it is an `Optional`. Consider making binding agree as well, by
  rejecting a missing required component with an `ArgumentException` instead of letting it become
  `null`. Add the test to `ToolSchemaGeneratorTest` (it has no case for nested `required` today).

### 2. No way to set server `instructions` (S, before 0.1.0)

- **mocapi:** the `mocapi.instructions` property (`mocapi-autoconfigure/.../MocapiServerProperties.java`)
  is passed into `DiscoverHandler` (`MocapiServerAutoConfiguration.java:220`).
- **clew:** `DiscoverResult` has an `instructions` component, but
  `ce/discover/DiscoverHandler.discoverResult()` always passes `null`, and `ClewProperties.Server`
  has only name, version and title.
- **Why it matters:** clients put `instructions` into the model's system prompt. It is the main way
  a server explains how its tools fit together. Without it, users have no supported way to give that
  guidance.
- **Suggestion:** add `clew.server.instructions`, a plain string. Optionally also accept a classpath
  resource, since instructions are often long.

### 3. `serverInfo` is only on `server/discover`, and the version defaults to `0.0.0` (S, before 0.1.0)

- **mocapi:** ADR-0026 (`docs/adr/0026-response-meta-serverinfo-injection.md`) adds
  `io.modelcontextprotocol/serverInfo` to the `_meta` of every successful response. It never
  overwrites a key the handler set, and `mocapi.emit-server-info=false` turns it off. The version
  comes from Spring Boot's `BuildProperties` when `build-info` is present
  (`MocapiServerAutoConfiguration.mcpServerInfo`).
- **clew:** `ce/discover/DiscoverHandler.java` adds `serverInfo` to discovery only.
  `ClewProperties.Server.version` defaults to `"0.0.0"` and does not look at `BuildProperties`.
- **Why it matters:** the 2026-07-28 `ResultMetaObject` says servers SHOULD include `serverInfo` on
  every response unless configured not to. Clients use it for display and logging. A version of
  `0.0.0` is wrong for every user who never sets it.
- **Suggestion:** add the key in one place that every successful result passes through, on both
  transports (so stdio gets it free in M8), with an opt-out property. Fall back to
  `BuildProperties.getVersion()` before `0.0.0`.

### 4. Elicitation forms have no labels, descriptions, defaults or formats, and choices cannot be built at runtime (M, before 1.0)

- **mocapi:** `mocapi-api/.../elicitation/RequestedSchemaBuilder.java` and the
  `String`/`Number`/`Integer`/`Boolean`/`SingleSelectEnum`/`MultiSelectEnum` schema builders cover:
  - per-field `title`, `description` and default value;
  - `minLength` and `maxLength`;
  - the formats `email`, `uri`, `date` and `date-time`;
  - numeric bounds;
  - `minItems` and `maxItems`;
  - display titles for choices (`titled(fn)`, sent as `oneOf` of `const` and `title`);
  - choices from a runtime `List<T>` (`choose(name, values, ...)`), not just from an enum.
- **clew:** `ce/replay/ElicitationShape.java` writes only `type`, `enum`, `items` and `required`.
  No title, description, default, format or bounds are ever sent. Choices must be a compile-time
  enum.
- **Why it matters:** the client renders a form from `requestedSchema`. Without titles or
  descriptions, users see raw property names such as `shipping_tier`. Without runtime choices, a
  tool cannot ask "which of your 4 projects?", which is the most common elicitation there is.
- **Suggestion:** keep the record-first design and read metadata from the record:
  - `@JsonPropertyDescription` and `@JsonClassDescription`, which clew already respects for tool
    schemas through victools;
  - a small clew annotation for `title`, `format`, bounds and default.
  For dynamic choices, add a `ctx.elicit` overload, or a choice type such as `Choice<T>` with
  values supplied per call. Its values must be identical on every replay round, so it should be
  documented as deterministic, or journaled.

### 5. The advertised schema is never enforced (M, before 1.0)

- **mocapi:**
  - `ms/tools/InputSchemaValidatingInterceptor.java` validates every call's arguments against the
    compiled input schema with json-sKema. A failure becomes an `isError` result the model can
    correct.
  - `ms/tools/JacksonToSkema.java` converts the already-parsed tree directly, which avoids a
    re-parse that profiling showed cost about 5% of CPU.
  - `ms/tools/OutputSchemaValidatingInterceptor.java` checks results against the output schema.
    It is opt-in (`mocapi.tools.validate-output`) and meant for tests and development.
- **clew:** only Jackson binding checks arguments. `json-schema-validator` is a test-scope
  dependency only (`clew-engine/pom.xml`). This bites hardest on the route `llms.txt` recommends,
  `@ClewTool(inputSchema = ...)`, which exists precisely for keywords Java cannot express
  (`pattern`, `minimum`, `enum` on strings, `maxItems`, ...). clew advertises those keywords and
  then never checks them. A tool can also return a value whose shape drifts from its
  `outputSchema` (for example under `WRAP_ROOT_VALUE`, which the CHANGELOG already calls out), and
  nothing catches it.
- **Why it matters:** the schema is a contract the model is told to follow, and the handler code
  assumes it was followed. Unchecked keywords move validation into every handler.
- **Suggestion:** validate input against the schema in `tools/call` before binding. Do it always for
  supplied schemas, and optionally for generated ones. Return the failure as a `ToolError` that names
  the instance path, with no client values in logs, as `ArgumentException` already does. Add an
  opt-in output check (a property, off by default) so a `@SpringBootTest` catches drift. Do not
  dereference remote `$ref`s (SEP-2106). Note this is separate from Bean Validation, which is
  already decided: it enforces the schema clew advertises.

### 6. Schema keywords cannot be stated in Java (M, before 1.0)

- **mocapi:** `DefaultMethodSchemaGenerator` uses victools' `JakartaValidationModule` and
  `Swagger2Module`. `@Min`, `@Max`, `@Size`, `@Pattern`, `@Email` and `@NotNull`, and `@Schema`'s
  `description`, `minimum`, `maximum`, `allowableValues`, `format` and `example`, all turn into
  schema keywords, on parameters and on nested record fields alike (`docs/guides/tools.md`,
  "Parameters"). `allowableValues` also feeds completions (`ms/completions/CompletionCandidates.java`).
- **clew:** `@ClewParam` has only `name`, `description`, `required` and `header`. Nested fields get
  descriptions from `@JsonPropertyDescription`, but nothing else. Bounds, patterns, formats,
  defaults, examples, and string enums need a hand-written schema for the whole tool, which then
  has to match the signature exactly or startup fails.
- **Why it matters:** bounds and formats are how a model learns valid values. A whole-tool
  hand-written schema is a heavy price for one `minimum`.
- **Suggestion:** the leanest route is victools' `JakartaValidationModule` for schema generation
  only. It needs just `jakarta.validation-api` annotations, with no runtime validator, and it lines
  up with the Bean Validation work if that ever lands. Alternatively add a few `@ClewParam`
  attributes. Item 5 should go with this one, so that stated keywords are also enforced.

### 7. Native-image lessons for M9 (M, before 0.1.0, as M9 carry-overs)

- **mocapi:** `docs/design/native-image.md` and
  `mocapi-autoconfigure/.../aot/{MocapiRuntimeHints,MocapiServicesAotProcessor}.java` record gaps
  found in real native builds:
  1. A per-bean `BeanRegistrationAotProcessor` adds `INVOKE` hints for handler methods and binding
     hints for their parameter and return types.
  2. A package scan of the model package uses `ClassPathScanningCandidateComponentProvider` with
     default filters off, so new model types are covered without curation.
  3. Types serialized outside method signatures need explicit hints. The `requestState` payload was
     missed and broke elicitation in native.
  4. Each extension module owns its own hints. The tasks wire records were missed and gave HTTP
     500s.
  5. **Resource-inclusion hints** are a separate category: classpath files read at runtime were
     missing from the binary and failed with `FileNotFoundException`.
  6. Native verification must include an elicitation round-trip, because discovery and tool calls
     alone do not exercise the token codec.
- **clew:** no AOT hints yet (M9). Things that will hit the same edges:
  - `@ClewTool(inputSchema)` files;
  - `ClewPromptTemplates.load(...)` files;
  - the `clew-task-jdbc` Liquibase changelog and `schema-*.sql`;
  - `ce/replay/TokenPayload` and journal entries, task JSON (`ce/task/TaskJson`);
  - `ctx.elicit` record types and `ctx.step` result types, neither of which is visible in a handler
    signature.
- **Suggestion:** add these to the M9 plan as named checks. Also add a hint test per category, and a
  native smoke test that runs an elicitation round-trip and a task with a step.

### 8. Examples and user guides (L, before 0.1.0; M10 already plans the docs site)

- **mocapi:**
  - `examples/` (http, stdio, tasks, tasks-redis, apps) are runnable apps, each with a context
    test, a README and an IntelliJ `mcp-example-requests.http` file.
  - `docs/guides/` has task-oriented pages: tools (a table of permitted return types), prompts,
    resources, interactive tools ("the idempotency contract", "don't catch what you can't
    handle"), a configuration reference, a security checklist, and externalizing metadata.
  - ADR-0022 lists every spec feature mocapi does not implement, with the reasons.
- **clew:** the reference material is excellent, but it is spread across `llms.txt`, `CHANGELOG.md`
  and `README.md`. `docs/index.md` is a hero page. There are no examples outside
  `clew-conformance`, and no user-facing "what clew does not do" page.
- **Why it matters:** new users learn from a runnable example and a guide per primitive, not from a
  CHANGELOG. The security checklist matters most. mocapi leads with "the endpoint is
  unauthenticated by default", and clew will need the same once M7 lands.
- **Suggestion:** use mocapi's guide list as the M10 outline, written fresh:
  - one guide each for tools, prompts and resources;
  - an "interactive tools" guide on replay rules;
  - tasks;
  - a configuration reference generated from `spring-configuration-metadata.json`;
  - a security checklist;
  - "not implemented and why";
  - "coming from mocapi".
  Add a `clew-examples` reactor with at least http, tasks-redis and stdio (after M8), each with a
  `.http` file.

### 9. Enum arguments do not autocomplete without a completer (S, before 1.0)

- **mocapi:** `ms/completions/CompletionCandidates.java` and `McpCompletionsService` register
  completion values automatically for every enum-typed prompt argument and resource-template
  variable. Values are filtered by prefix, ignoring case, and capped at 100.
- **clew:** an argument with no `@ClewCompletion` completes to an empty list (CHANGELOG,
  completions). This is so even though `PromptSignature` and `ResourceTemplateSignature` know the
  enum type, and enum values are the only values the string converter will accept.
- **Why it matters:** this is free UX. Without it every enum argument needs a one-line completer
  that users will forget to write.
- **Suggestion:** when no completer is registered for an enum-typed argument, complete from its
  constants, using the binding mapper's names, with a prefix filter. An explicit completer still
  wins. Advertise `completions` when any such argument exists.

### 10. Task TTL and poll interval cannot be set per tool (S, before 1.0)

- **mocapi:** `@McpTask(ttl = "...", pollInterval = "...")` (`mocapi-tasks/.../McpTask.java`)
  supports `${...}` placeholders and falls back to `mocapi.tasks.default-*`.
- **clew:** only the global `clew.tasks.ttl` and `clew.tasks.poll-interval`. Neither
  `2026-12-18-clew-tasks-hardening.md` nor `2026-12-18-clew-tasks-review.md` mentions a per-tool
  setting.
- **Why it matters:** a 30-second report and a 6-hour import should not share one TTL. Today the
  global TTL must be set for the longest task, so every short task's stored arguments are kept that
  long.
- **Suggestion:** add `ttl` and `pollInterval` to `@ClewTask`, as duration strings that resolve
  placeholders, bounded like the globals. Hand it to the tasks-hardening branch.

### 11. Cache directives are hard-coded (S, before 1.0)

- **mocapi:** `ms/cache/CacheSettings.java`, set by `mocapi.cache.list-ttl`,
  `mocapi.cache.read-ttl` and `mocapi.cache.scope`, stamps `ttlMs` and `cacheScope` on the four
  list results, on `server/discover` and on `resources/read`.
- **clew:** `ttlMs = 0` and `CacheScope.PRIVATE` are fixed in `ToolHandlers`, `ResourceHandlers`,
  `PromptHandlers` and `DiscoverHandler`, with comments saying "clew does not yet know".
- **Why it matters:** clew's lists never change after startup (`listChanged` is false), so they are
  ideal to cache. With `ttlMs = 0`, every client re-fetches `tools/list` on every turn. That is pure
  overhead on the hot path the JMH budget is meant to protect.
- **Suggestion:** add `clew.cache.list-ttl` and `clew.cache.scope`, keeping the conservative
  defaults. `resources/read` already lets a handler return its own `ttlMs` and `cacheScope`, so a
  read default is optional.

### 12. Resources cannot return a Spring `Resource` (S, before 1.0)

- **mocapi:** `ms/resources/ResourceResults.java` accepts `CharSequence`, `ByteBuffer` and Spring
  `org.springframework.core.io.Resource`. A `Resource` becomes text or a blob depending on its MIME
  type: `text/*`, `json`, `xml`, `+json` and `+xml` count as text, and the charset parameter is
  honoured. `@McpResource(content = AUTO/TEXT/BLOB)` overrides the choice.
- **clew:** `ce/resource/ResourceResultMapper.java` accepts `String`, `byte[]`, `ResourceContents`,
  a `List` of those, or `ReadResourceResult`.
- **Why it matters:** "serve this classpath file as a resource" is the most common resource there
  is. Today users write the read, the charset and the base64 handling themselves.
- **Suggestion:** accept `Resource` in the autoconfigure layer (the engine has no Spring
  dependency) and choose text or blob from the declared MIME type. Startup must still reject return
  types it does not know.

### 13. No end-to-end load methodology (S, before 1.0)

- **mocapi:** `docs/guides/performance/` has a benchmarking runbook, a `soak.sh` and k6
  `throughput.js`, and `history.md`, a dated log of throughput and latency percentiles, GC and CPU
  share by package. It records the JDK build and the collector after a run where these were
  missing made the GC numbers incomparable.
- **clew:** M9 plans a JMH benchmark of `tools/call` without the network, plus a CI budget. There is
  nothing end-to-end.
- **Why it matters:** JMH catches engine regressions. Most of the latency mocapi measured was in
  Spring, Tomcat, Jackson and Micrometer, which only an end-to-end soak shows, especially once
  observations land in M9.
- **Suggestion:** in M9, add a small soak script and a history file next to the JMH benchmark, with
  the JDK, GC and heap recorded.

### 14. The banner does not show security posture or the task store (S, before 0.1.0, with M7)

- **mocapi:** `mocapi-autoconfigure/.../banner/MocapiStartupBanner.java` prints `OAuth2: enabled
  (JWT)` or `disabled`, and lists the observability modules that are present.
- **clew:** `ClewStartupBanner` lists handlers and the replay key status, but says nothing about
  authentication or which task store is active.
- **Why it matters:** "is this endpoint protected?" and "will tasks survive a restart?" are the two
  questions an operator asks first. The banner is where they look.
- **Suggestion:** add an `auth` row once M7 lands (`OAuth2 resource server` or
  `none: endpoint is open`) and a `tasks store` row (`memory (single node)`, `redis` or `jdbc`).

### 15. Tools and prompts may have no title or description, silently (S, before 1.0)

- **mocapi:** `@McpTool`, `@McpPrompt` and `@McpResource` fall back to a generated title, built from
  the method name in capitalized words, and then fall back to the title for the description
  (`ms/tools/annotation/Names.java`). Parameters get a generated `title` too
  (`ms/tools/schema/Parameters.titleOf`).
- **clew:** empty means none. A tool with no description is advertised with none, and nothing is
  logged.
- **Why it matters:** models choose tools by description. A missing one is almost always an
  oversight.
- **Suggestion:** do not copy the generated text, since a description that repeats the name helps
  no one. Log a startup WARN naming tools and prompts that have no description. A generated
  display `title` is optional.

### 16. Composed (meta-)annotations are not supported (S, after 1.0)

- **mocapi:** ADR-0032. The handler annotations allow `ANNOTATION_TYPE` as a target, and discovery
  uses `MergedAnnotations` with `@AliasFor` (`mocapi-autoconfigure/.../HandlerMethodsCache.java`).
  A module or user can ship, for example, `@ReadOnlyTool` or `@McpAppResource` without a new SPI.
- **clew:** the annotations target `METHOD` only, and `ClewHandlerScanner` uses
  `isAnnotationPresent`.
- **Why it matters:** it is cheap, and adding it later is additive. It is the natural way for the
  planned guards and MCP Apps (design §20) to provide composed annotations, and it lets users
  standardize their own house annotations. clew's "no seams before a user" rule argues for waiting.
- **Suggestion:** do it when guards or Apps need it. It means switching the scanner and every
  attribute read to merged annotations, and widening `@Target`.

### 17. A whole-arguments record parameter (S to M, after 1.0, if asked)

- **mocapi:** `@McpToolParams` binds the entire `arguments` object to one record, flattened into
  the top-level schema (`ms/tools/schema/DefaultMethodSchemaGenerator.generateInputSchemaFromRecord`).
  Prompts and templates can also take the whole `Map<String, String>`
  (`ms/util/StringMapArgResolver.java`).
- **clew:** every argument is a method parameter. A record parameter becomes one nested property.
- **Why it matters:** tools with many arguments read better as a record, and the record can be
  shared or tested on its own. This is ergonomics, not capability.

### 18. Progress helpers (S, after 1.0)

- **mocapi:** `McpProgressSource` offers counting, percentage, long and double emitters
  (`mocapi-api/.../progress/`), so `progress.emit("row 7")` needs no counter of its own.
- **clew:** `ctx.progress(Progress.of(n).withTotal(t))`. That is fine, and dropping values that do
  not increase already makes it safe on replay.
- **Note:** a counting helper would restart from 1 on each replay round, and the drop rule would
  then hide progress until the count passes the last value sent. Write it with that in mind.

---

## Gaps neither framework fills (noticed during the sweep)

- **Tool annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`) and
  icons.** `clew-model` has `ToolAnnotations` and `Icon`, but `ToolHandlers.descriptor` always
  passes `null`, and `@ClewTool` cannot set them. mocapi's model lacks them entirely. Clients use
  these hints to decide whether to ask for confirmation. **S, before 0.1.0** is suggested: add
  `@ClewTool` attributes or a companion annotation.
- **URL-mode elicitation** (`mode: "url"`, for OAuth to third parties or payments). mocapi has the
  model record only. clew answers -32021 to a client that supports only URL mode. After 1.0.
- **User testing utilities.** Neither ships a test client, harness or slice. A small
  `clew-test` module would let users unit-test tools through the real binding, schema and replay
  without HTTP, given the replay rules users must follow. It could offer `ClewTestClient.call(tool,
  args)`, scripted elicit answers, and replay-round assertions. Before 1.0 is worth considering.
- **Jackson read limits.** Neither tunes `StreamReadConstraints` (nesting depth, string and number
  length) on the wire mapper. The defaults are reasonable, and clew's `max-request-bytes` caps the
  total size. This is noted for the security checklist only.

---

## Where clew is clearly better

- **Schemas follow binding.** clew asks the application's `JsonMapper` for property names and
  ignorals (naming strategies, `@JsonIgnoreProperties`, `READ_ONLY`/`WRITE_ONLY`, mixins) and
  flattens `@JsonValue`/`@JsonProperty` enums. mocapi uses victools defaults.
- **Generics.** clew resolves the full generic types through Specular for parameters and results.
  mocapi's output schema uses the erased return type (`generateSchema(rawType)`), so a
  `List<Widget>` result is advertised as an untyped array. Its input types also fall back to
  erasure when type variables are present.
- **Completions.** Explicit `@ClewCompletion` completers receive context arguments, and the 100-value
  cap sets `hasMore` and `total`. mocapi completes enum and `allowableValues` arguments only.
- **URI templates.** A strict RFC 6570 subset, with startup checks, rules for which template is most
  specific, a static resource winning over a template, and a length cap.
- **Fail-fast startup.** clew rejects JDK proxies, `final` methods on proxies, non-singleton and
  `FactoryBean` handlers (warned), annotations only on an interface (warned), two handler
  annotations on one method, duplicates, unresolvable placeholders, and mismatched supplied
  schemas. mocapi checks far less.
- **Safe tool errors.** clew sends "Tool execution failed" unless the tool throws
  `ClewToolException` or a `ClewExceptionTranslator` maps the exception. mocapi sends any
  exception's message to the model, so internals can leak. clew also keeps error details out of
  `structuredContent`, which must match the output schema.
- **Async rule.** clew rejects futures and publishers at startup because handlers run on their own
  virtual thread. That is simpler than mocapi's `CompletionStage` peeling.
- **Replay and tasks.** Journaled `ctx.step` with `StepKey` idempotency keys, durable multi-node
  tasks with leases, heartbeats and takeover, Redis and JDBC stores, and a TCK. mocapi has an
  elicitation-only ledger and a single task store.
- **SEP-2243 parameter headers,** which mocapi declined (ADR-0028).
- **Two-mapper discipline.** The wire format is immune to the application's Jackson settings.
- **Banner** names the handlers and the replay key status, and has an off switch.
- **The model** already has `ToolAnnotations` and `Icon`, which mocapi's model lacks.
