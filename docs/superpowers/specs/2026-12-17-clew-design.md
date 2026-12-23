# clew design

*clew: durable MCP servers for Spring Boot*

Status: draft for approval · Date: 2026-12-17 · Author: James Carman

A *clew* is the ball of thread Ariadne gave Theseus so he could find his
way back out of the labyrinth. clew's central idea is the same: a journal
you replay to find your way back to where you were.

## 1. Intent and why

clew is a from-scratch Spring Boot framework for building Model Context
Protocol (MCP) servers. It succeeds mocapi.

- **Ownership.** Callibrity no longer exists; CGI acquired it, and a
  copyright assignment isn't realistic. mocapi's code remains Callibrity's
  copyright under Apache 2.0. clew is written new so that all of it belongs
  to James, published under `org.jwcarman`.
- **A fresh start.** mocapi grew over many spec revisions: 24 modules, 40
  ADRs, layered extension seams. clew keeps mocapi's good ideas and drops
  the accumulated weight.
- **The hard part, done properly.** Most MCP SDKs support tasks only on a
  single node, or not at all. Durable, multi-node task execution is clew's
  reason to exist.
- **Fun.** James chose Spring Boot over a Go library or gateway because he
  wants to build it.

**Success:** a developer adds the starter, annotates a method, and gets:
- a spec-compliant, stateless MCP server that runs behind any load
  balancer;
- long-running tools that survive node death and real cancellation;
- tools that can elicit input and perform side effects without
  double-charging anyone;
- all of it in a GraalVM native binary.

## 2. Goals, non-goals, anti-goals

**Goals (1.0)**
- MCP **2026-07-28 only**: tools, prompts, resources, completions,
  `server/discover`, elicitation via `input_required`, and the
  `io.modelcontextprotocol/tasks` extension.
- Every request is stateless except tasks. Any node can serve any request;
  only tasks share state, through a single task store.
- Durable execution through journaled replay, covering both plain calls
  and tasks. This includes `ctx.step(...)`.
- Multi-node tasks: leases, heartbeats, takeover after node death, and
  cancellation that stops the running work.
- The streamable HTTP transport and the stdio transport.
- Slim OAuth2 resource-server support.
- Micrometer observability.
- GraalVM native image as a first-class, CI-verified target.

**Non-goals (1.0)** These are deferred, and the design leaves room for
each:
- MCP Apps and A2UI: on the roadmap, timing undecided (James, 2026-12-18);
- prompt template engines beyond Spring's placeholder syntax (Mustache and
  others);
- an actuator endpoint;
- push notifications for tasks;
- more than one pending input per task round.

**Anti-goals** clew is a failure if it does any of these, even if it
works:
- carries code copied from mocapi or ripcurl (see §15);
- supports anything older than 2026-07-28, or implements the deprecated
  Roots, Sampling, Logging or Dynamic Client Registration;
- needs shared state for anything other than tasks;
- grows extension seams before a real feature needs them;
- works on the JVM but not in a native image.

**Principles: lean, fast, stable** (from James). These break ties in
every design decision.

- **Lean.**
  - The fewest dependencies that do the job. The core is the engine and
    the model on top of methodical, Specular, Jackson and victools.
    Spring Security lives only in `clew-oauth2`, and Redis only in
    `clew-task-redis`, and JDBC only in `clew-task-jdbc`.
  - No feature or extension point without a real user. Small modules,
    small public surface.
- **Fast.**
  - No reflection on the request path. Handler lookup, binding plans,
    schemas and invokers are built once, at startup.
  - No locks on the hot path, and one virtual thread per request.
  - Native startup measured in tens of milliseconds.
  - A JMH benchmark of a trivial `tools/call` through the engine, minus
    the network, was added in milestone 6b. Its numbers are a CI
    regression budget, so speed is measured, not assumed.
- **Stable.**
  - **`clew-api` and `clew-model` are the semver contract.** Tools build
    content and results from `clew-model`'s wire types (`TextContent`,
    `ImageContent`, `CallToolResult` and the rest), so those types are
    public API; users create them through static factories such as
    `TextContent.of(text)` and `CallToolResult.of(blocks...)`, which survive
    the spec adding fields, rather than the canonical record constructors.
    The rule for every public factory: `of(...)` takes the required fields
    only, and each optional field has a `withX(...)` method that returns a
    copy (`ToolError.of(message).withCode(code)`,
    `TextResourceContents.of(uri, text).withMimeType(type)`), so no two
    adjacent parameters of the same type mix a required and an optional
    field.
    Everything else is internal, may change in any minor version, says so
    in its `package-info.java`, and lives in `...internal...` packages where
    practical.
  - Behaviour is pinned three ways: by the conformance suite on JVM and
    native, by mutation testing (oss-parent's PIT and Arcmutate), and by
    fuzz-style tests of the JSON-RPC parser and HTTP edge cases.
  - Failures are explicit errors, never silent fallbacks.

## 3. Constraints

- **JDK 25+** (`java.release` 25), **Spring Boot 4.2.x**, Jackson 3,
  Apache 2.0.
- **Build:** parent pom `org.jwcarman:oss-parent` (1.2.0 or later). It
  provides:
  - pinned plugins and `-Xlint:all -Werror`;
  - Spotless with google-java-format;
  - failsafe for `*IT` tests;
  - `-Pci`: JaCoCo, `dependency:analyze` failing on warnings, enforcer,
    and license headers;
  - `-Prelease`: sources, javadoc, SBOM, GPG and Central publishing;
  - PIT with Arcmutate.

  oss-parent is not a Spring Boot parent, so clew imports
  `spring-boot-dependencies` 4.2.x as a BOM in `dependencyManagement`. CI,
  publishing and docs use the shared jwcarman workflows, and the repo
  follows the jwcarman repo standard (the `oss-repo-standard` skill).
- groupId `org.jwcarman.clew`, packages `org.jwcarman.clew.*`. Published to
  Maven Central via a GitHub Release, using the `cutting-oss-release`
  skill.
- Built on James's libraries:
  - **methodical** (0.14.x) for method invocation and parameter
    resolution;
  - **Specular** (0.6.x) for generic type handling.
- **No ripcurl.** JSON-RPC lives in clew's engine.
- The JSON Schema for tool inputs is generated with victools
  jsonschema-generator (5.x).
- GraalVM native must work for everything in 1.0, the Redis and
  JDBC stores included.
- **Spec sources (pinned):**
  - the final MCP 2026-07-28 `schema.ts` and `schema.json` from the spec
    repo's release tag;
  - the published `io.modelcontextprotocol/tasks` extension for that
    release;
  - `@modelcontextprotocol/conformance`, starting at 0.2.0-alpha.10 (the
    version mocapi verified against 2026-07-28 and tasks), upgraded as
    newer releases appear.
- **Model types** are hand-written Java records, 1:1 with `schema.ts`. A
  test checks them against `schema.json`. There is no code generator in
  1.0 (*my call*).
- House rules: never suppress warnings, no star imports, zero SonarCloud
  issues.

## 4. Approaches considered

| Approach | Trade-off | Outcome |
|---|---|---|
| Transfer the Callibrity repos | Keeps history and stars, but needs CGI's cooperation, which won't come quickly or at all | Rejected |
| Fork under Apache 2.0, rename | Cheapest, but Callibrity notices and lineage stay forever | Rejected |
| New repo, port module by module | Keeps tests, but still carries Callibrity code | Rejected |
| Go library on the official go-sdk / Go task gateway | Real gaps exist, but it's a different toolchain and audience, and less fun for James | Rejected |
| **From-scratch Spring Boot rewrite** | Costs the most to build; gives full ownership and a clean design | **Chosen** |

## 5. Architecture

### Modules (1.0)

| Module | Contents |
|---|---|
| `clew-api` | **Everything a user compiles against, and nothing else.** That's the annotations (`@ClewTool`, `@ClewParam`, `@ClewPrompt`, `@ClewResource`, `@ClewResourceTemplate`, `@ClewCompletion`, `@ClewTask`, the repeatable `@ClewIcon` and its container `@ClewIcons`), the `Hint` and `Theme` enums they take, the handler context (`ClewContext` with `step`, `elicit`, progress and `isCancelled`), `ElicitResult`, `StepKey`, `ClewIdentity` and the exceptions handlers may throw. It depends on `clew-model` and on Specular, whose `TypeRef` it exposes (James, 2026-12-18). This is the semver contract (§2) |
| `clew-model` | MCP 2026-07-28 wire types, 1:1 with the spec's `schema.ts`, plus the tasks extension types. Public API under semver (§2): tools return its content types, built with its static factories |
| `clew-engine` | JSON-RPC core, dispatch, handlers (tools, prompts, resources, completions), the tool parameter model, the journaled replay engine, tasks (runner, leases, cancel, in-memory store, wire mapping), observability |
| `clew-http` | Streamable HTTP transport |
| `clew-stdio` | stdio transport (James, 2026-12-18: in 1.0; §10a). Depends on `clew-engine` only, with no Spring dependency |
| `clew-oauth2` | Slim OAuth2 resource-server support |
| `clew-task-redis` | Redis `TaskStore` |
| `clew-task-jdbc` | JDBC `TaskStore` for PostgreSQL, MySQL 8.0+ and H2, with the schema scripts |
| `clew-task-tck` | Published contract tests that every `TaskStore` must pass |
| `clew-spring-boot-autoconfigure` | Auto-configuration and AOT processors, including the task store selection and the `clew.tasks.redis.*` and `clew.tasks.jdbc.*` properties. `clew-http`, Spring MVC, `clew-task-redis` and `clew-task-jdbc` are optional dependencies: without them the engine still auto-configures and the HTTP transport backs off |
| `clew-streamable-http-spring-boot-starter` | Dependency bundle for an MCP server over Streamable HTTP: api + engine + http + autoconfigure. A later transport gets its own starter |
| `clew-stdio-spring-boot-starter` | Dependency bundle for an MCP server over stdio: api + engine + stdio + autoconfigure, and no web stack (§10a) |
| `clew-bom` | BOM |

Plus `clew-conformance`, a runnable app driven by the official MCP
conformance suite, `clew-task-multinode`, the multi-node tests (§14),
`clew-stdio-it`, a server on the stdio starter driven as a subprocess
over real pipes (§10a, §14), `clew-benchmarks`, the JMH benchmarks of the
request path, and `clew-examples`. None of them is published.

*My call:* OAuth2 is a separate module so the starter doesn't drag in
Spring Security. The starter plus `clew-oauth2` gives the secured setup.

### The statelessness rule

Nothing outside the task store holds state between requests:
- no sessions;
- no sticky routing;
- no in-memory caches that affect correctness.

One documented exception: each node keeps a map from task ID to the task
executions it is running, so its heartbeat can interrupt one that was
cancelled or lost its lease (§9.3, §9.4). It only points at running
threads; losing it loses nothing, because the lease expires and another
node takes over. Plain calls keep no such map (James, 2026-12-18).

The `requestState` token is self-contained. The only configuration nodes
must share is the token encryption key (§8.6) and, for multi-node tasks,
a durable task store (Redis or JDBC).

### Engine ↔ transport contract

The engine knows nothing about HTTP. The contract is re-derived from what
the stateless spec needs, and is intentionally minimal:

- A transport hands the engine one parsed JSON-RPC message plus a
  `RequestContext`: the protocol version, the authenticated principal, and
  transport attributes.
- For a request, the engine gives the transport a **`ResponseSink`**. The
  sink accepts zero or more request-scoped notifications (for example
  `notifications/progress`), then exactly one final response. Nothing is
  accepted after the response.
- For a notification (for example `notifications/cancelled`), there is no
  sink and no response.
- Each request runs on its own virtual thread. Cancelling that request
  interrupts the thread.

The exact Java signatures are the builder's call, within this shape.

## 6. JSON-RPC core

This replaces ripcurl, and lives in `clew-engine`, a few hundred lines in
all:
- message records: request, notification, result, error;
- a dispatcher keyed by method name. The method set is fixed by the spec
  plus registered extensions such as the tasks extension, so this is a
  plain registry, not annotation scanning of arbitrary beans;
- an exception-to-error mapping, done with a sealed `ClewException`
  hierarchy carrying JSON-RPC codes, plus a fallback.

There is no translator registry and no Specular type-argument
reflection.

methodical invokes user handler methods (tools, prompts, resources,
completions). The engine's own protocol methods are plain Java.

## 7. Handlers and the tool parameter model

**Annotations** live in `clew-api` (names are *my call*; the builder may refine them):
- `@ClewTool`
- `@ClewPrompt`
- `@ClewResource`
- `@ClewResourceTemplate`
- `@ClewCompletion`
- `@ClewTask`, which marks a tool as task-capable, using mocapi's decision
  rule (§9.1).

Handlers are discovered as Spring beans at startup, with AOT
pre-computation for native.

**One parameter model.** For each tool, a single `ToolSignature` is
derived once from the method and its full generic types, resolved against
the bean class with Specular. That one model drives both:
- the input JSON Schema, with victools, including correct `$defs` and
  element types for generic collections;
- argument binding, with methodical resolvers reading into the full
  generic type.

They must never derive types independently; that drift was the root cause
of mocapi's two 1.3.0 bugs.

**Required fields.** At every depth of an input or output schema, a record component or bean
property that the binding mapper reads is `required`, under its wire name, as a top-level
parameter is. A field is optional only when it is an `Optional` (or `OptionalInt`, `OptionalLong`,
`OptionalDouble`), has a known `@Nullable`, or has `@JsonProperty(isRequired = OptBoolean.FALSE)`,
on the field, getter, setter or creator parameter as the mapper introspects them, so mixins
count (a mixin's `@Nullable` must be a declaration annotation). An `Optional` or non-primitive
`@Nullable` field also admits `null`, in input and output schemas, so what the mapper writes for
it validates; so does such a top-level parameter, unless it is mirrored into a header, and such a
parameter is optional, binding to the empty `Optional` or `null` when left out or null.
`OptionalInt`/`OptionalLong` are `integer` and `OptionalDouble` is `number`. An output schema lists
a property as required only when the mapper always writes it: the effective `@JsonInclude`,
resolved in Jackson's order (a class's config override beats its annotation), is `ALWAYS`, or it
is a primitive under `NON_NULL`, `NON_ABSENT` or `NON_EMPTY`. Known gaps (`@JsonUnwrapped`, custom
serializers) are in the generator's Javadoc; `@ClewTool(inputSchema)` supplies a schema by hand.

The known `@Nullable` annotations are those in `org.jspecify.annotations`, `jakarta.annotation`,
`javax.annotation` (JSR-305), `org.springframework.lang`, `org.jetbrains.annotations`,
`org.checkerframework.checker.nullness.qual`, `androidx.annotation` and
`edu.umd.cs.findbugs.annotations`. Each is loaded by name once, skipped when absent, and matched
by type (`==`), so clew needs none of them as a dependency and another annotation named
`Nullable` is ignored.

**Server identity.** `clew.server.name`, `title` and `version` name the server; the version falls
back to Boot's `BuildProperties`, then `0.0.0`. `clew.server.instructions` (none by default) is
sent in `server/discover`. Every response, result or error, over JSON or SSE, carries the name,
version and title in `_meta["io.modelcontextprotocol/serverInfo"]`; an error carries it in
`error.data._meta`, because the JSON-RPC error has no `_meta`. Every JSON-RPC body the HTTP layer
writes itself is stamped too; bodyless statuses (403, 406, 413, 415) and a non-object result,
`data` or `_meta` are not.
A handler's own response sent through its sink is stamped as the engine's is.
`clew.server.include-server-info=false` turns the stamp off; with the default, every caller learns
the build version, so set `clew.server.version` or turn the stamp off to disclose less. The server's
icons
(`clew.server.icons[n].*`) appear in `server/discover` only, so a `data:` icon is not repeated on
every response.

**Tool hints and icons.** `@ClewTool` takes `readOnly`, `destructive`, `idempotent` and
`openWorld`, each a `Hint` (`DEFAULT`, `TRUE`, `FALSE`) so that "not stated" stays distinct from
`false`. Only stated hints are sent, as the tool's `annotations`; with none stated, `annotations`
is omitted. A repeatable `@ClewIcon(src, mimeType, sizes, theme)` goes on tool, prompt, resource
and resource-template methods; `theme` is a `Theme` (`DEFAULT` = not stated, `LIGHT`, `DARK`), an
enum like `Hint` so that adding a spec theme later stays compatible. A `src` is an `https:` URI with
a host, no user information and a port, if any, from 1 to 65535, or a
`data:image/<subtype>[;params],<data>` URI with data, of at most 64 KiB in UTF-8; the
`clew.server.icons[n].theme` property binds to the same `Theme`; each size is `<W>x<H>` or `any`; a
handler, and the server, have at most 8 icons. An invalid icon fails startup, with a message
that names the handler or property and never echoes the `src`.

**Schemas at startup, native included** (amended in M9, plan Decision 1). Each tool's
`ToolSignature` and JSON Schema are computed at startup, by the same `ToolSchemaGenerator`, on the
JVM and in a native image. Under Spring AOT, `ClewHandlerAotProcessor` registers the reflection the
generator needs instead: binding hints for every parameter and return type, which cover victools'
and Jackson's field, record-component, getter and constructor reads. Schemas are not computed at
build time, because that would freeze what is only known at run time: the `Environment` (`${...}`
in descriptions, which can differ by profile), the application's `JsonMapper` bean, which AOT does
not create, and `@ClewTool(inputSchema)` files. It would also be a second code path to keep in
step with the generator. Generating at startup costs milliseconds.

**Prompt templates and annotation placeholders.** `clew-api` has `ClewPromptTemplates` and
`ClewPromptTemplate`, and auto-configuration supplies a default engine on Spring's
`PropertyPlaceholderHelper` (`${name}`, `${name:default}`, `\${name}`); an application's own bean
replaces it, which is how another engine, such as Mustache after 1.0, plugs in. A template sees
only the values passed to `render` and inserts each literally, because prompt arguments come from
the client. Separately, the scanner resolves `${...}` in the `title` and `description` of the
handler annotations and in `@ClewParam`'s `description` against the `Environment` at startup, and
never in names, URIs, URI templates, schemas or headers, which are a handler's identity.

**Result mapping.** The mapping from a handler's return value to the
`CallToolResult` (`content` and `structuredContent`) lives in one place,
because the roadmap plans a redesign of exactly this.

**JSON Schema validator (6c).** clew validates tool arguments, structured output and elicitation
answers with networknt `com.networknt:json-schema-validator` 3.0.9 (the latest 3.x; released
2026-11-03), managed in the root pom. A spike checked each criterion:
- *Conformance:* Draft 2020-12 is a built-in dialect. `$defs`, `$ref`, `oneOf`, `const`, `format`,
  `pattern`, `minimum`, `maximum`, `maxLength`, `required` and `additionalProperties` all
  validated, and every violation was reported (nine errors from one bad document).
  `formatAssertionsEnabled(true)` is required, because 2020-12 treats `format` as an annotation.
- *Jackson 3:* it is built on `tools.jackson` and validates a `JsonNode` directly; no conversion.
- *Licence:* Apache-2.0.
- *Footprint:* four small runtime artifacts: `com.ethlo.time:itu`, `jackson-dataformat-yaml`
  with `snakeyaml-engine`, and `slf4j-api`. Joni and GraalJS are optional and absent.
- *No network:* the default `SchemaLoader` never fetches `http(s)` or `file` refs; a remote ref
  fails with `SchemaException`, and a local server saw zero requests. Refs resolve lazily, so
  clew calls `Schema.initializeValidators()` at startup to fail fast. Only
  `SchemaLoader.builder().fetchRemoteResources()` turns fetching on, and clew never calls it.
- *Hostile patterns:* the JDK and Joni engines both hang on `(a+)+$` against 4 MiB of `a` plus
  `!` (over 6 s). clew therefore supplies its own `RegularExpressionFactory` (`BudgetedPatterns`):
  a JDK `Pattern` over a `CharSequence` that counts `charAt` calls, with a budget of 50 million
  reads shared by every pattern of one validation. Exhaustion (or a regex stack overflow) is a
  non-match noted for that call, and the validator reports it as the violation "pattern too costly
  to evaluate", so the call fails closed wherever the pattern sits. The budget is reentrant: a
  nested validation keeps the outer one's. A pattern the JDK cannot compile is collected rather
  than thrown, so networknt logs no ERROR, and rejects the schema at startup. RE2J is linear and
  also passed but lacks lookaround and backreferences, and adds a dependency.
- *Native:* the jar ships `META-INF/native-image` metadata (empty reflection config, resources
  for `draft/.*`, `ucd/.*` and `jsv-messages*.properties`). With the JDK regex engine nothing
  else is needed. Verification in a native image is an M9 carry-over.
- *Maintained:* active 3.0.x releases through November 2026.

**Annotations shape schemas (6c).** victools' Jakarta Validation and Swagger-2 modules are
registered by `AnnotationModules`, each only when its annotation class loads, so neither jar is a
dependency. Jakarta uses `INCLUDE_PATTERN_EXPRESSIONS` only: the `NOT_NULLABLE_*_IS_REQUIRED`
options are off because victools ORs required checks, which would let `@NotNull` override clew's
opt-outs and the result-omission rules. `@Size`, `@Min`, `@Max`, `@DecimalMin`, `@DecimalMax`,
`@Positive`, `@NotBlank`, `@NotEmpty`, `@Email` and `@Pattern` become keywords, and `@Schema`
gives title, description, examples (added by `SwaggerExamples`), bounds, pattern, allowable values
and default. Top-level parameters get the same keywords, applied once in `inputSchema`, because
victools sees only fields and getters. Swagger `requiredMode` and `nullable` add to the required
and nullable rule (victools ORs them); `requiredMode = REQUIRED` on a result field the mapper may
omit makes output validation reject a valid result. `@ClewParam(required = true)` on an
`Optional` or `@Nullable` changes nothing: those win, because an annotation cannot show whether
`required` was written. A known `@Nullable` on a primitive fails startup. `Map<String, V>` is
`additionalProperties`. Schemas describe values as the mapper writes them: enums by the values the
mapper writes, `byte` an integer, `byte[]` base64, `URL` as `uri` and `URI` as `uri-reference`,
`LocalTime`, `Duration` and `Period` without `format`; a mapper writing `java.time` as timestamps
still gets string schemas (a known gap).

**Validation (6c).** `ToolHandlers` compiles one validator per tool at startup, failing startup
naming the tool when the schema is rejected, and checks each `tools/call` after the header check
(-32020) and before binding. A violation is an `isError` result of one text item, a
`<JSON pointer>: <message>` line per violation (at most 20, each cut to 200 characters and made
log-safe), and the tool never runs. It is strict by design: `"42"` for an `int` or `null` for a
non-nullable is rejected, where Jackson would coerce. Unknown keywords (`x-mcp-header`) are
annotations, through a 2020-12 dialect with a silent unknown-keyword factory. A number that
overflows a double (`1e400`) is rejected outright as "number is out of range". One call stops
once one list of errors (its own or a branch's) holds 10,000, or 1,000,000 were built in all.
`clew.tools.validate-input` (default `true`) turns the check off; `clew.tools.validate-output`
(default `false`, for tests and CI) checks structured results and turns a mismatch into an
`isError` result.

## 8. Journaled replay engine

This is clew's core idea, shared by plain calls and tasks.

### 8.1 Model

A handler runs from the top on every round. Each `ctx.elicit(...)` and
`ctx.step(...)` it reaches, in order, is a **journal entry**. An entry
holds:
- its position, the Nth entry reached;
- its kind: elicit or step;
- its name: the step's name, or a generated key for an elicit;
- a SHA-256 fingerprint of what was asked. For an elicit, that's the
  request and its schema. For a step, it's the name and result type;
- the recorded value, once there is one: the client's answer, or the
  step's result as JSON.

### 8.2 Replay semantics

When the handler reaches an elicit or step call:
- **There's an entry at this position and the fingerprint matches.**
  Return the recorded value. Nothing runs.
- **There's no entry yet.**
  - A **step** runs its code, appends its result, and continues.
  - An **elicit** stops the round. The engine returns an
    `InputRequiredResult` for a plain call, or flips the task to
    `input_required`.
- **There's an entry but its fingerprint doesn't match.** The handler took
  a different path, so the round fails with `-32602` and a clear message.

### 8.3 API

```java
<T> T step(String name, Class<T> type, Supplier<T> work);
<T> T step(String name, Class<T> type, Function<StepKey, T> work);   // receives the idempotency key
<T> T step(String name, TypeRef<T> type, Supplier<T> work);          // generic results
<T> ElicitResult<T> elicit(String message, Class<T> type);           // flat-schema elicitation
<T> ElicitResult<T> elicit(String name, String message, Class<T> type, ElicitOptions options);
```

`ElicitResult<T>` is sealed: `Accepted(T value)`, `Declined` or
`Cancelled`. The client's action is recorded in the journal like any
answer, so replay reproduces it exactly. Convenience
`elicitOrThrow(...)` throws a `ClewElicitationDeclinedException`, which
maps to a tool error (*my call*).

**Forms (6c).** `ElicitationShape` turns a flat record into the `requestedSchema` and reads the
answer back. Components are strings, `URI` (`format: uri`, answer absolute), `LocalDate` (`date`),
`OffsetDateTime`, `ZonedDateTime` and `Instant` (`date-time`), booleans, integer and number types,
enums, and `Optional` of those; `List<String>` and `Set<String>` are askable only with choices.
`@ClewParam(title, description)` and the annotations of the tool schemas give the form's keywords,
read from the field, accessor and canonical constructor parameter and filtered to the vocabulary
the MCP form allows (a `pattern`, exclusive bounds and examples are not shown). An answer is
validated against the exact `requestedSchema` sent and against the full tool-style schema of the
type (`argumentSchema`), so what the form cannot show is still enforced; `Set` adds
`uniqueItems` to that internal schema only. `@ClewParam` text resolves placeholders.
`ElicitOptions` (`defaultValue(component, value)`, `choices(component, List<Choice>)`) is passed
to `elicit(name, message, type, options)` and `elicitOrThrow`, merged into the form per call: a
`String` with choices is `oneOf` of `const` and `title`, a `List<String>` or `Set<String>` an
`anyOf` multi-select. A runtime default overrides a static one, and is checked against the type,
the bounds and the choices. Options fail fast with the record and component named. The journal
fingerprint uses the type's options-free schema, so options may differ between rounds and an
answer already recorded stands. Forms are cached per shape in an access-ordered LRU of 16 by
options equality, so options from per-call data cost one compile per distinct value; the full
schema is compiled once per shape.

The result type is mandatory. It's needed to deserialize on replay and to
register native-image hints (§13).

### 8.4 Execution ID and idempotency keys

- Every execution gets an **execution ID** on its first round. A task keeps
  the execution ID of the call that handed off, which differs from the task
  ID: the task ID is the task's bearer capability, and a `StepKey` sent
  downstream must not carry it.
- The execution ID is carried in every later `requestState` token, or in
  the task record.
- `StepKey` = execution ID + step name + position. It's stable across
  rounds, crashes and replayed tokens.
- Handlers pass it to downstream systems as an idempotency key.

### 8.5 Rules documented for users

1. Code must be deterministic **between** journaled points. Wrap anything
   nondeterministic (clock reads, random IDs, external lookups) in a
   `step`.
2. A step can run more than once if a crash lands mid-step, before its
   result is recorded. Use the `StepKey` for side effects.
3. Step results must be JSON-serializable values.
4. If a step throws, nothing is recorded and the exception propagates.
   The next replay runs that step again.

### 8.6 Carriers

**Plain calls: the `requestState` token.**
- The token is an AES-256-GCM-encrypted payload containing:
  - the method and its original params;
  - the principal;
  - the issued-at time;
  - the execution ID;
  - the journal.
- Tampering fails authentication. Expiry is configurable, default
  10 minutes (*my call*).
- The token must match the retried request's method, target and
  principal.
- The engine caps the journal's encoded size, default 64 KiB (*my call*).
  Past the cap, the round fails with a message saying to make the tool a
  task.
- **Keys:** one active key plus optional previous keys for rotation, all
  from configuration. All nodes must share them.

**Tasks: the task store.** The journal lives in the task record (§9). The
client only ever sees the task ID.

Tokens aren't single-use, so a client can resend an old one. The stable
`StepKey` is the protection; the docs say this plainly. Exactly-once side
effects without downstream keys need a task.

## 9. Tasks

clew implements the `io.modelcontextprotocol/tasks` extension as SEP-2663
defines it (spec text: `seps/2663-tasks-extension.md`). The 2025-11-25
experimental tasks this section first described are not wire-compatible
with it and are not supported (SEP-2663).

### 9.1 Decision rule (SEP-2663; James, 2026-12-18)

The server alone decides whether a `tools/call` becomes a task. There is
no per-call `task` hint and no tool-level `taskSupport` field. A legacy
`task` parameter is ignored: it is not an error, and it is not an opt-in.

| Tool | Client declares the extension on this request | Result |
|---|---|---|
| No `@ClewTask` | any | Always synchronous |
| `@ClewTask` | yes | Synchronous until the first step, then `CreateTaskResult` |
| `@ClewTask` | no | Synchronous, steps journaled in the `requestState` token (§8.6) |
| `@ClewTask(required = true)` | no | -32021 with `requiredCapabilities.extensions["io.modelcontextprotocol/tasks"]`, before the handler runs |

**A task begins at its first step (James, 2026-12-18).** Elicits before
the first `ctx.step` are ordinary synchronous rounds (`InputRequiredResult`,
§8). The first step that is not already journaled hands off:
1. clew stores the journal in a new task record;
2. it returns `CreateTaskResult`;
3. a background execution replays the handler from the top.

This is SEP-2663's rule that MRTR exchanges are resolved synchronously
before `CreateTaskResult`. Further details:
- A tool that returns before any step gives an ordinary result (SEP-2663's
  immediate result).
- A `@ClewTask` tool without a `ClewContext` parameter cannot step, so it
  hands off before it runs.
- The task keeps the execution ID of the synchronous phase, so `StepKey`s
  do not change across the handoff.

The tool body never knows whether it is running as a task.

### 9.2 TaskStore SPI

```java
interface TaskStore {
  TaskRecord create(TaskRecord initial);
  Optional<TaskRecord> get(String taskId);      // absent once past its ttl
  ActiveCounts countActive(String owner, Instant now);
  // plus one typed, guarded operation per change: claim, failAbandoned,
  // renewLease, releaseLease, recordJournal, reportStatus, settle,
  // awaitInput, resume(.., owner, ..), cancel(.., owner, ..)
}
```

- Every change is one typed operation with a guard. The store checks the
  guard and applies the effect as one atomic step, or changes nothing, so
  a backend implements each as a single conditional write with no
  read-modify-write loop. Each names the parts of the record it changes
  and leaves the rest as stored.
- A `TaskRecord` holds:
  - the task ID and the execution ID;
  - the request: tool name, arguments, client capabilities, owner (an
    opaque string compared exactly, null for anonymous), attributes (a JSON
    object the store keeps and returns untouched; it carries the caller's
    identity, below),
    takeover policy, created-at and TTL;
  - the phase: status (`working`, `input_required`, `completed`, `failed`
    or `cancelled`), status message, last-updated-at, and the outcome (the
    tool result when completed, the JSON-RPC error when failed). An
    unexpected exception in a task tool completes the task with an
    `isError` "Tool execution failed" result, as a plain call does; only a
    protocol error or a clew-internal failure fails it;
  - the journal;
  - the pending input: the key and request, plus the responses delivered by
    `tasks/update`;
  - the lease (owner node ID and expiry);
  - the attempts, the count `clew.tasks.max-attempts` is checked against.
- Terminal states are final: transitions out of them do nothing.
- Expiry has an absolute deadline (created-at + TTL). A task past it is
  absent: `get` judges it by the store's clock, and `resume` and `cancel`
  by the `now` they are given, on every store. The backend's own TTL is
  garbage collection only.
- `releaseLease` expires a running task's lease at `now`, so a node shutting
  down hands its tasks over at once; the next claim counts an attempt.
- `countActive(owner, now)` returns the owner's and the total count of tasks
  neither terminal nor expired, for the active-task caps (§9.3).
- Owners, lease owners and pending keys compare exactly: no case folding,
  trimming or accent folding. `TaskState` and `TakeoverPolicy` names are
  stored, so they are frozen.
- Evolution: after 1.0 `TaskStore` gains no abstract method. A new operation
  arrives as a `default` method that keeps today's behaviour or throws
  `UnsupportedOperationException`.
- Records: a store builds `TaskRecord`, `TaskRequest`, `TaskPhase`,
  `TaskInput`, `Lease` and `ActiveCounts` through their builders
  (`TaskRecord.builder()` and the rest), which check what the constructors
  check. The builders are the stable construction path; the canonical
  constructors may gain components after 1.0. A component added then has a
  builder default (null or zero), so an existing store keeps compiling; data
  a store need not know about can travel in the attributes instead.
- `create` returns only once a `get` for the task would resolve
  (SEP-2663's strong create).
- Implementations:
  - in-memory (default, single node), in `clew-engine`;
  - Redis, in `clew-task-redis`: one hash per task with a field for each
    part of the record. Every operation is one Lua script that checks its
    guard and writes only the fields it changes. The key expires at the
    task's deadline, as garbage collection only. Active tasks are also kept
    in sorted sets under the key prefix, `<prefix>active` and one per owner
    named by the SHA-256 hex of the owner, scored by expiry. Tasks sit at
    `<prefix>task:<id>`, and the prefix carries a hash tag (`{clew:tasks}:`
    by default; one without is wrapped in braces), so every key of a store
    shares one Redis Cluster slot. Every script declares every key it
    touches: the store reads a task's owner before a script that may end it.
    Standalone, replicated and clustered Redis alike; Redis must not evict
    the keys (`noeviction` or `volatile-*`).
  - JDBC, in `clew-task-jdbc`: one table, keyed by task ID, with a column
    for each part of the record. Every operation is one conditional
    `UPDATE` whose `WHERE` clause holds the guard and which sets only the
    columns it changes; the update count says whether the guard held.
    Every store write runs in its own `REQUIRES_NEW` transaction, so a
    create is visible at once even when the tool method is
    `@Transactional`; `get` is one `SELECT` that sees what is committed,
    outside any transaction, or in a `REQUIRES_NEW` one of its own when
    the calling thread is in a transaction. The store uses the
    `DataSource` under a key of its own, so it never gets the connection a
    Spring transaction of the application holds, JPA's included. The schema (PostgreSQL, MySQL 8.0 or later, MariaDB
    10.6 or later, H2) ships as reference scripts that the application
    applies (Flyway, Liquibase, `spring.sql.init` or by hand); clew never
    runs DDL, and startup fails naming the script if the table is missing.
    Expired rows are deleted after a create, at most once a minute.
  - The engine imposes no storage format. `TaskJson` only writes and reads
    the JSON trees, with exact numbers. A store may hand back decoded
    trees, so compare records by content, never identity.
  - `clew-task-tck` holds `TaskStoreContract`, which a custom store
    extends to prove itself: every guard, exact comparison, races (four of
    them run 200 times each), expiry, the sweep, the active counts and payload extremes. A
    store that cannot hold NUL must refuse it loudly; the engine strips NUL
    from status messages before they reach a store.
- Store selection: `clew.tasks.store` takes `memory`, `redis` or `jdbc`.
  - Unset, a store module activates when it is the only durable store
    module on the classpath.
  - Unset with two durable stores, or with a store whose connection
    factory or `DataSource` is missing, startup fails and names the fix.
  - `memory` always means in-memory.

### 9.3 Execution, leases and takeover

**Starting.** An execution runs on the node that received the triggering
request: `tools/call` for the handoff, or `tasks/update` for a resume. That
node atomically claims a **lease**, and while executing renews it with a
heartbeat. Defaults: a 30 s lease, renewed every 10 s (*my call*). Startup
fails if the heartbeat interval is over half the lease duration.

**Clocks.** Stores receive the node's `now` and judge lease expiry by it, so
node clocks must agree within lease duration minus heartbeat interval (20 s at
the defaults); a node further ahead sees healthy leases as expired. NTP is
recommended. The node computes a task's expiry deadline (creation plus ttl)
and passes it to `PEXPIREAT`; Redis deletes the key when its own clock passes
the deadline, so a Redis clock ahead of the nodes deletes task keys early.
Lease and liveness checks use the node's clock, as does the JDBC expiry sweep.
That clock is the application's `Clock` bean when exactly one exists (or one is
`@Primary`), else the system UTC clock, so tests and skew correction can supply
their own; it must track real time, since Redis judges `PEXPIREAT` by its own
wall clock.

**Time and attempts.** Stores keep receiving the caller's `now`, rather than
using store time (Redis `TIME`, `CURRENT_TIMESTAMP`), so every store defines
"now" the same way and the TCK drives time. Fencing stays lease-based, and
`TaskRecord.attempts` bounds replays: the first execution counts, and so does
every later claim of a task that has run, whether its lease expired after a
crash or was released by a graceful shutdown. A resume after an input round,
and the first claim of a task parked before it ever ran, count nothing.
`clew.tasks.max-attempts` (default 5) fails a task with -32603 "Task exceeded
its attempts" instead of starting it again, so a step that crashes or ends
its node is not replayed for the whole ttl.

**Active-task caps.** `clew.tasks.max-active-per-owner` (default 100, the
anonymous tasks counted as one owner) and `clew.tasks.max-active` (default
10,000) are checked against `countActive` when a task tool hands off, before
`create`. Over either, `tools/call` fails with -32000 "Too many active tasks"
and nothing is stored. Each node reserves a start before the count and
releases it once the create returns or throws, and adds the starts in flight
ahead of it to the count (per owner and in all; nothing is locked across store
calls), so one node never passes a cap; creates racing on other nodes at the
same instant can, by about one per node. Finished tasks are not counted: they
stay, journals included, until their ttl.

**Recording.** After each step or elicit, the journal is persisted to the
store before execution continues.

**Input.** An unanswered elicit inside a task settles `input_required`:
- `tasks/get` shows its `inputRequests` (one at a time; several inputs at
  once are out of scope, James).
- The execution ends and releases its lease.
- `tasks/update` with a response for the pending key atomically moves the
  task back to `working`, claims a lease, and starts a new execution, which
  replays from the journal. Concurrent updates resume exactly once.
- Responses for keys that are not outstanding are ignored, and the update
  is still acknowledged (SEP-2663).

**Takeover.**
- A node that reads a `working` task with an expired lease may claim it,
  atomically.
- Claiming means replaying the handler from the journal under the
  persisted identity.
- Recorded steps and answers return instantly. Real work resumes at the
  first unfinished step.
- Takeover is triggered lazily, by `tasks/get` or `tasks/update` landing
  on any node. 1.0 has no background sweeper (*my call*).

**Running cap.** `clew.tasks.max-running` (default 256) bounds the
executions running on one node.
- A handoff or resume on a node at its cap still creates or resumes the
  task, but stores it `working` with no lease. It starts no execution
  there.
- Lazy takeover then lets any node with room claim the task on its next
  `tasks/get` or `tasks/update`, whatever its takeover policy: nothing ran,
  so nothing was lost. A node with no room leaves it alone.
- The lease is the back-pressure, so no new error code is needed.

**Status updates.** `clew.tasks.status-interval` (default 1 s) limits an
execution to one progress status message per interval. A newer message
replaces one not yet written. The settle writes its own status. A failed
task's status message is its error's message.

**Takeover policy per tool**, set by `@ClewTask(onTakeover = ...)`:
- **`RESUME`** (default): replay from the journal.
- **`FAIL`**: mark the task `failed` with a "node lost" error. For tools
  whose authors don't trust replay. It applies only to a lease that
  expired, where an execution ran and was lost; a task stored with no lease
  is claimed and run. Whether a claim took over an expired lease is read
  from the store's answer (the attempts it counted), not the caller's read,
  which may be stale: a claim that did take one over fails a `FAIL` task
  instead of running it, and is checked against `max-attempts`.

**Identity and ownership** (decided by James):
- **Stored identity.** It is the authenticated token's **issuer plus
  subject**, and it's stored in the `requestState` token and the task
  record. On an unauthenticated server, it's an explicit anonymous
  identity. Access tokens are never stored, and the OAuth2 module never
  persists bearer tokens. A plain servlet `Principal` gives a subject (its
  name) and no issuer.
  - The task's owner is `ClewIdentity.key()`: the JSON array text
    `["<issuer>","<subject>"]`, `[null,"<subject>"]` without an issuer,
    null when anonymous.
  - The task's attributes hold the whole identity under one key, written
    through the wire mapper: `{"identity":{"issuer":...,"subject":...,
    "claims":{...}}}` (issuer null when none, claims in key order). An
    anonymous task has no `identity` attribute.
  - The runner rebuilds the `ClewIdentity` from the attributes, dropping
    null claims, and fails the task (-32603) without running the handler
    if the attribute is malformed or the rebuilt key is not exactly the
    stored owner.
- **Ownership check.** `tasks/get`, `tasks/update` and `tasks/cancel`
  require the caller's issuer and subject to equal the stored ones. A
  mismatch returns exactly the same error as an unknown task (-32602), so
  a task's existence never leaks. On a server without authentication, the
  task ID is the capability, so task IDs are 128-bit random values from a
  secure random source.
- **Plain-call retries.** A retry carrying a `requestState` token must
  come from the same issuer and subject, or it's rejected.
- **Takeover runs with identity only.** A replay on another node has no
  live request and no access token. The handler sees a `ClewIdentity`
  (issuer, subject, and a snapshot of non-sensitive claims chosen by
  configuration). With Spring Security present (§11, method security), the
  run's `SecurityContext` holds an `Authentication` rebuilt from that
  identity by `IdentityAuthentications`, so the method-security proxy
  checks each run as the rebuilt owner and downstream secured beans see
  the owner. It is a conversion hook, not a guard SPI, and carries no
  token. A tool that needs a fresh downstream token can't get one after
  takeover, so it declares `onTakeover = FAIL`.

### 9.4 Cancellation (James, 2026-12-18)

Cancellation exists only for tasks. `tasks/cancel` atomically sets the
status to `cancelled`, which is terminal, and acknowledges. Its behaviour:
- A terminal task gets the same acknowledgement.
- The node holding the lease finds out on its next heartbeat and
  interrupts its own execution.
- There is no cancel signal across nodes, no pub/sub, and no Redis cancel
  channel.

Handlers observe the interrupt the normal Java way. A blocked call throws,
and `ctx.isCancelled()` is available for long loops. Output produced
after cancellation is discarded by construction, because settling into a
terminal record does nothing.

**Plain calls are cancelled by disconnect.** The 2026-07-28 transport
spec says closing the response stream MUST be treated as cancelling the
in-flight request. `clew-http` detects the client disconnecting on the
POST or SSE connection and interrupts that request's thread. Because the
connection is always on the node doing the work, this needs no shared
state. A `notifications/cancelled` POST is accepted and ignored (James,
2026-12-18: the base protocol lets a receiver ignore it, and clew keeps no
registry of in-flight requests). The engine/transport contract therefore
includes a cancel callback from transport to engine.

Tomcat, like other servlet containers, detects a disconnect only when the
next write fails. A handler that writes (progress notifications, SSE) is
interrupted promptly; an idle JSON call is bounded instead by
`clew.http.request-timeout` (default 5 minutes), which interrupts the
handler, with no other way to end it early.

### 9.5 Progress and status

Inside a task, progress updates the record's `statusMessage` through a
store update, with the same monotonicity rules as plain-call progress
notifications. No `notifications/progress` is sent for a task
(SEP-2663: progress is not supported on tasks).

### 9.6 Wire mapping layer (SEP-2663)

Everything specific to the tasks extension's wire format sits in one
package, so the move from extension to core the roadmap anticipates
touches only that package. That includes:
- the extension identifier and the per-request capability check;
- method names: `tasks/get`, `tasks/update` and `tasks/cancel`. The
  removed `tasks/result` and `tasks/list` answer -32601;
- the flat `CreateTaskResult` (`resultType:"task"`, `ttlMs`,
  `pollIntervalMs`, no `requestState`);
- the `DetailedTask` returned by `tasks/get`, with inline `inputRequests`,
  `result` or `error`;
- the empty acknowledgements of `tasks/update` and `tasks/cancel`;
- the error codes.

The `Mcp-Name: <taskId>` routing header for task methods sits in
`clew-http`'s header table.

## 10. Streamable HTTP transport (`clew-http`)

- **One endpoint, POST only.** `GET` and `DELETE` get `405` with
  `Allow: POST`. `Mcp-Session-Id` and `Last-Event-ID` are ignored.
- **Routing headers** are validated against the body before dispatch.
  Missing or mismatched values get HTTP `400` with JSON-RPC `-32020`:
  - `MCP-Protocol-Version` must be `2026-07-28` and match the body's
    `_meta`;
  - `Mcp-Method`;
  - `Mcp-Name` on `tools/call`, `prompts/get` and `resources/read`.
- **Accept and Origin** are checked: a missing JSON or event-stream accept
  gets `406`; Origin is validated per the spec.
- **Lazy response shape.** The response is plain JSON unless the handler
  emits a notification before its result. Then it commits to
  `text/event-stream` for that one POST, with `X-Accel-Buffering: no`, and
  ends the stream after the final response.
- **Threading.** One virtual thread per request, named `clew-request-N`,
  with Micrometer's `ContextSnapshot` (context-propagation, the library
  Spring uses) propagating every registered thread-local context, such as
  the security and observation context.
- **Status mapping.** Unknown method gets `404`. Client errors (-32700,
  -32600, -32602, -32020, -32021, -32022) get `400`; the server's own
  errors get `200`, the error in the body. Once a response has
  committed as SSE, errors are delivered in the stream.
- **`notifications/cancelled`.** Honoured only from an authenticated
  caller (the servlet `Principal`'s name) for a request the same principal
  issued on this node; an anonymous cancel is ignored at DEBUG, since
  request ids are small integers any client could guess. The engine keeps
  an in-flight map keyed by principal and request id (the JSON text of the
  id, so `1` and `"1"` differ) pointing at each running request's thread:
  the one exception to the statelessness rule. An entry is removed however
  its request ends (response, error, abort, timeout, disconnect or cancel).
  An honoured cancel interrupts the thread and the exchange ends with no
  JSON-RPC response: HTTP `204` with an empty body before any output, or
  the end of the stream once it is SSE. A cancel that arrives after the
  response, or names no running request, does nothing.
  "Principal" means `Principal.getName()`: callers whose names are equal
  share one cancel scope, so a deployment whose principal names are not
  unique per user lets those users cancel each other's requests.

## 10a. stdio transport (`clew-stdio`)

The MCP 2026-07-28 stdio transport: newline-delimited JSON-RPC on standard
input and output, for clients that launch the server as a subprocess.
Messages contain no embedded newlines, standard output carries only valid
MCP messages, the server may log to standard error, and the client shuts
the server down by closing standard input. Decisions (James, 2026-12-18):

1. **Activation.** The transport runs when `clew-stdio` is on the
   classpath and the application is not a web application, unless
   `clew.stdio.enabled=false`; adding the starter is the opt-in. The stdio
   starter brings no web stack. Unless `clew-http` is also present, the
   guard defaults `spring.main.web-application-type` to `none` as a default
   property, which the application's configuration overrides. With both
   starters the application is a web application: it serves HTTP only, and
   the guard logs one INFO line saying stdio is off (final review I4; stdio
   and HTTP never both run, and an empty stdin can never close an HTTP
   server). Inside a `@SpringBootTest` context (Spring Boot's test
   bootstrapper marker property) the transport and the guard stay off
   unless `clew.stdio.enabled=true`, because standard input and output
   belong to the test runner there (final review I2).
2. **stdout guard.** An `EnvironmentPostProcessor` (`StdioOutputGuard`, in
   the auto-configuration module) runs before logging and the banner, and
   only when the transport is enabled and present. It captures the real
   standard output once, for the transport, then points `System.out` at
   standard error. Logback's console appender, the Spring banner and user
   `println` calls from then on all reach standard error. No logging
   configuration is shipped or required; Spring Boot 4.2 has no property
   that sends console logging to standard error. Writers that bypass
   `System.out` are out of reach: JVM unified logging (default
   `all=warning:stdout`; run with `-Xlog:disable -Xlog:all=warning:stderr`),
   logback's status messages at its initialization (use
   `logback-spring.xml`, never `debug="true"`), and streams a library kept
   before the guard ran. The README documents these (final review I3).
3. **Concurrency.** The reader loop runs on the `ApplicationRunner`'s
   thread (the main thread), so there is no extra platform thread. Each
   message runs on its own virtual thread named `clew-request-N`, as over
   HTTP, so a slow handler never stalls the reader. Writes are whole lines
   under one lock, flushed per message. A JSON-RPC response from the client
   is dropped with a DEBUG log, since there are no server-initiated
   requests.
4. **Identity.** Every stdio request is anonymous (`ClewIdentity.ANONYMOUS`):
   one process serves the one client that launched it, there is no
   credential to resolve and no HTTP principal, and tasks are owned by the
   anonymous owner. A stdio identity SPI is left until someone asks for
   one.
5. **Cancellation and shutdown.** `notifications/cancelled` is ignored;
   cancel is tasks-only, as everywhere in clew. At standard input's end the
   reader stops and in-flight requests may finish and write their
   responses, which piped use (`echo … | java -jar app`) relies on. After
   `clew.stdio.shutdown-grace` (10 s) every request still running has its
   sink report `cancelRequested()`, has its thread interrupted, and writes
   no response. Then the runner returns and closes the context, so the JVM
   exits without `System.exit`. The set of running requests is the
   transport's only state, and it points only at running threads.
6. **Limits and errors.** `clew.stdio.max-message-bytes` defaults to 4 MiB,
   as over HTTP. A longer line is skipped without being buffered whole and
   answered with -32600 and no id. A line that is not JSON gets -32700 with
   no id. A JSON line that is not a valid request gets -32600 with its id
   when the id is readable (a string or an integer), since over stdio the
   id is the client's only link to the error, and no id otherwise. The
   error never carries `"id": null`: the MCP schema's `RequestId` is a
   string or an integer, and the codec omits a null id. This differs from
   the plan's approved Decision 6 (`id: null`); flagged for James. A blank
   line is ignored. Parsing failures never end the loop.
7. **Headers.** `Mcp-Param-*` headers (SEP-2243) are an HTTP-only
   mechanism. `RequestContext` carries `carriesHeaders`: true for HTTP,
   false for stdio (`withoutHeaders()`). Header requirements are enforced
   only when it is true. Startup's header-safe name checks stay, so one
   handler set serves both transports.
8. **Conformance.** The official suite drives servers by URL only, so it
   cannot test stdio. Coverage comes from `clew-stdio-it`, an unpublished
   module that runs a small app over real pipes. "Conformance over stdio
   where supported" is recorded as not supported by the suite today.

The startup banner listens for `ApplicationStartedEvent`, which comes
before the runners: the stdio runner (ordered last) serves until standard
input ends and then closes the context, so no ready event ever follows it,
later runners run after the close, and so does code after
`SpringApplication.run` in `main`. Writes never block shutdown: sealing
the output does not wait for a write stuck on a client that stopped
reading.

## 11. Slim OAuth2 (`clew-oauth2`)

Shipped in M7 on Boot 4.2.1 and Spring Security 7.2.1.

- Spring Security validates bearer tokens as a resource server and serves the RFC 9728
  protected-resource metadata. clew adds what MCP asks for beyond that:
  - the metadata contents (`resource`, `authorization_servers`, `scopes_supported`,
    header-only bearer methods, no certificate-bound tokens), at `/.well-known/oauth-protected-resource`
    and suffixed with `clew.http.path`;
  - `resource_metadata` and `scope` on the `401` and `403` challenges;
  - an exact audience check, with `exp`, `iss` and `sub` required, and the `exp` and `nbf` windows
    always checked (60 s skew), whatever the application's decoder validates;
  - `Authorization`-header tokens only: a query token is not read, and one in both places is `400`;
  - the caller's `ClewIdentity` from the token, in `RequestContext`;
  - a startup check that fails closed.
- Decisions:
  1. JWT access tokens only. Opaque tokens need introspection, whose audience binding depends on the
     authorization server; an application that wants them writes its own chain, unsupported.
  2. No scope guards. The application's own authorization rules decide which scope a call needs;
     clew advertises scopes. The MCP rule on scope hierarchies binds that application code.
  3. The audience check has no opt-out.
  4. `ClewIdentity.key()` is the ownership key: the JSON array `["<iss>","<sub>"]`
     (`[null,"<sub>"]` with no issuer), null when anonymous.
  5. A task persists the identity, so a takeover sees the same one.
  6. Claims are a snapshot of the names in `clew.oauth2.identity-claims`, in the kinds `String`,
     `Boolean`, `Long`, `Double`, `List<String>` (and `BigInteger` past `Long`); an `Instant`
     becomes epoch seconds. They sit in the task store in plain text until the task expires.
     The kinds are `ClewIdentity`'s contract, not the JWT resolver's: its constructor normalizes
     (`Integer`, `Short`, `Byte` to `Long`, `Float` to `Double`, lists copied immutably) and
     rejects anything else, a blank subject or issuer, and claims without a subject. The JWT resolver and
     the task attributes share that one rule by building identities through that constructor
     (no public per-value helper), so a custom resolver's handlers see the same claims on a plain
     call and in a task.
- The MCP path requires authentication by construction: a filter in the configurer challenges an
  anonymous request to the path or any path below it (`/mcp/`, which a later `UrlHandlerFilter`
  could map onto the endpoint) whatever the chain's rules say. It asks only for an authentication,
  so session login or HTTP Basic on the same chain pass it too, with an issuer-less identity; a
  stateless bearer-only chain for the endpoint is the recommendation. The endpoint path is
  `clew.http.path` below Boot's `DispatcherServletPath`, or `spring.mvc.servlet.path` without one.
  The JWT resolver reads the request principal, or Spring Security's context when there is none.
  Startup fails, naming the fix, when no filter chain is registered or the chain serving the path,
  or the path with a trailing `/`, lacks the configurer. Excluding the
  auto-configuration is the way to run without it.
- `resource_metadata` is built from `clew.oauth2.resource` and the servlet context path, never from
  request headers. `clew.oauth2.resource` may hold no user information, query or fragment.
- Not in 1.0: Dynamic Client Registration, scope guards, opaque tokens, DPoP, and acting as an
  OAuth2 client for upstream APIs (use Spring's OAuth2 client, never the incoming token).

### Method security (M7a)

Handlers honour Spring's own annotations; there are no clew annotations and no guard SPI. Reworked
2026-12-20: the application's `@EnableMethodSecurity` proxy enforces them
([plan](../plans/2026-12-20-clew-method-security-proxy.md), R1 to R15).

| # | Decision |
|---|---|
| 1 | Spring evaluates: its authorization managers and expression handler, with the app's `RoleHierarchy`, `GrantedAuthorityDefaults` and `@bean` references |
| 2 | An expression with any `#variable` is argument-dependent: listed to everyone, checked at call time. Others also filter lists |
| 3 | The proxy checks at call time (R1). Startup fails for an annotation no proxy applies (R2) and for AspectJ mode (R15). clew keeps only its argument-free visibility check, so such an expression runs twice per call, three times per `resources/read` (R3). `@PreFilter`, `@PostFilter` and `@HandleAuthorizationDenied` work, the last lifting only the `@PreAuthorize` visibility check (R7, R9); `@AuthorizeReturnObject` fails startup (R10) |
| 4 | Hidden = the unknown-name error. A denial during a call is -32001 `Forbidden`, no data, through a `ClewExceptionTranslator<AccessDeniedException>` |
| 5 | A live request uses the `SecurityContextHolder`; task runs and stdio use a rebuilt `Authentication`, which the proxy sees on every run (R6) |
| 6 | `IdentityAuthentications` (replaceable) rebuilds from `ClewIdentity`: anonymous, a synthetic `Jwt` (authorities from `clew.oauth2.identity-claims`), or a plain token |
| 7 | Tasks: every run, resume and takeover is checked by the proxy as the rebuilt caller, and a refusal fails the task with -32001 (R6); `@PostAuthorize`, the filters and argument-dependent expressions on `@ClewTask` tools work (R8) |
| 8 | Spring Security absent: open gates, no cost. Present: a gate per handler; the proxy publishes denials inside a call and clew those at call start, through the app's `AuthorizationEventPublisher` (R5) |
| 9 | Lists assemble an array of shared descriptor nodes per caller. No encoded-bytes cache: M9 measured a 200-tool guarded list at 0.14 ms, below one network round trip (M9 plan Decision 19) |
| 10 | A denied completer returns the empty result; stdio lists only what anonymous callers may use |

## 12. Observability

Micrometer observations live in the engine, and no separate module is needed. The engine uses the
Micrometer Observation API directly, with no clew SPI over it (M9 plan Decision 2): its own
contexts (`ClewRequestObservationContext`, a `ReceiverContext` whose carrier is the request's
`_meta`, and `ClewTaskObservationContext`) and conventions. `clew-engine` depends on
`micrometer-observation` only, and stays Spring-free; with no registry it uses
`ObservationRegistry.NOOP` and builds no request context. Autoconfigure passes in Boot's registry.

- **Names** (Decision 3), OpenTelemetry MCP semantic-convention names for the standard thing and a
  `clew.` prefix for clew's own:
  - `mcp.server.operation.duration`: one per request, a SERVER span named `{method} {target}` for
    `tools/call` and `prompts/get`, else the method;
  - `clew.task.round`: one per task execution round, and one around `failAbandoned`;
  - `clew.step`: one per executed step; replayed steps are not observed.
- **Low-cardinality keys**, always present, `none` when they do not apply: `mcp.method.name`
  (registered, else `_OTHER`), `gen_ai.tool.name` and `gen_ai.prompt.name` (registered names
  only), `gen_ai.operation.name`, `error.type`, `rpc.response.status_code`, `network.transport`
  (`tcp` or `pipe`), `rpc.system.name`, `jsonrpc.protocol.version`, and `clew.task.outcome` on
  task observations.
- **High-cardinality keys**: `jsonrpc.request.id` (sanitised, at most 64 characters),
  `mcp.protocol.version`, `mcp.resource.uri`, `clew.task.id` (the short ID only, §9.3) and
  `clew.step.name`. No session attributes, client name or address, or argument and result values.
- **Remote parent**: the `_meta` getter reads the unprefixed `traceparent`, `tracestate` and
  `baggage`, so with a tracer the client's parent wins, over HTTP and stdio.
- **Buckets**: the semconv advisory boundaries (0.01 to 300 seconds) on the request timer, from the
  `clewOperationDurationBuckets` `MeterFilter` bean, which the application replaces by name.
- **Conventions**: a `ClewRequestObservationConvention` or `ClewTaskObservationConvention` bean
  replaces the default, the Micrometer way.
- **MDC** (Decision 4): `mcp.method`, `mcp.request.id`, `mcp.tool`, `mcp.execution.id` and
  `mcp.task.id` (the short ID), set with the observation's values around each request and task
  round and restored afterwards; the engine never clears the MDC. Task rounds set them on the
  runner's thread; the heartbeat thread sets none.

**Operations** (Decisions 12–16), with Boot's own Actuator types in autoconfigure, each only when
its Actuator module is present, each needing no web server (a stdio app reads them over JMX):

- **Health**: the `clewTaskStore` `HealthIndicator`. The in-memory store is always UP and never
  called; any other store is probed through the SPI with `get` of a fresh task ID, so a third-party
  store is covered and the SPI gains no `ping`. Details: `store` only. DOWN names the exception's
  class, never its message. No timeout of its own; off with Boot's
  `management.health.clewtaskstore.enabled`.
- **Info**: `info.clew`, with the protocol version, the server, handler counts (never names), the
  transport, `auth` and `tasks.store`; off with `management.info.clew.enabled`.
- **Audit**: an `ObservationHandler` bean publishes Boot `AuditApplicationEvent`s on the same
  conditions as Boot's `AuditListener` (an `AuditEventRepository` bean, and
  `management.auditevents.enabled`). `MCP_TOOL_CALL`, `MCP_PROMPT_GET` and `MCP_RESOURCE_READ` for
  calls to registered targets (`name`; `outcome` `success`, `tool_error`, `error` with `code`, or
  `incomplete`; `issuer`), and `MCP_TASK_STATE` (`task`, the short ID; `tool`; `state`; `issuer`)
  for state changes, from the observations the engine already makes, each reported only by the node
  whose guarded store write made it. The principal is the subject, or `anonymousUser`. Never
  arguments, request IDs, tokens or claims. Constants are in `ClewAuditEvents`.
- **Denials** are Spring Security's own: a refused call publishes `AuthorizationDeniedEvent`
  through the application's `AuthorizationEventPublisher` (§11, method security), which Boot
  records as `AUTHORIZATION_FAILURE`. The refused call is also audited as an `MCP_*` call with
  `outcome=error`.
- **Audit rides on the observations.** Disabling `mcp.server.operation.duration` or
  `clew.task.round` through `management.observations.enable.*` or a predicate also stops that
  audit; denying the meter (`management.metrics.enable.*`) drops only the metric.

## 13. GraalVM native

Native is a first-class target, not a follow-up.

- **An AOT processor** in autoconfigure (`ClewHandlerAotProcessor`) registers, for each handler
  method the scanner will find:
  - an `INVOKE` hint on the method, since methodical calls it
    reflectively;
  - binding hints for parameter and return types, resolved against the bean's class;
  - a resource hint for a `@ClewTool(inputSchema)` file;
  - a type hint on each superclass and interface that declares a method the handler overrides,
    where method security reads an inherited annotation (Spring registers a bean's interfaces,
    not its superclasses).
- Types a handler names only in its body (elicited records, step result types, error data) are
  the application's to register, with Spring's `@RegisterReflectionForBinding`. Without it, a
  native image fails with GraalVM's own error, which names the type; clew adds no error of its
  own (M9 plan Decision 6).
- Schemas are generated at startup in native too (§7, amended in M9): the binding hints above are
  the reflection the generator needs, so there is no build-time schema path.
- `ClewRuntimeHints` registers clew's own Spring-free types: every type in `clew-model` (found by
  scanning the package), each class name clew probes with `Class.forName` when it is present, and
  the prompt-template pattern `prompts/**`.
- **Upstream readiness is the first spike.** Early in the plan, build a
  minimal native image using methodical 0.14.x and Specular 0.6.x.
  Methodical's own native-hints notes date from 0.3–0.5, when it shipped no
  metadata. Any gaps become upstream fixes for those libraries, handed to
  their stewardship sessions. clew must not paper over them with its own
  hints for library internals.
- Model types get explicit runtime hints, and a hint test asserts registration for every model
  type. Token and journal payloads get hints only once a native run shows they need them (M9
  plan Decision 20).
- Hints are registered through `META-INF/spring/aot.factories`: autoconfigure's lists
  `ClewRuntimeHints` (for the Spring-free modules) and one registrar per package beside the code it
  serves, and `clew-task-jdbc` registers its scripts in its own. Method security needs the
  application's `@EnableMethodSecurity`; Spring then declares `PrePostAuthorizeHintsRegistrar`
  itself, and clew registers only the hint for its method-security probe class.
- **Hints follow failures** (M9 plan Decision 20). The images were built before any other M9 work,
  and every hint answers a failure a native run showed, except the names clew probes with
  `Class.forName`, whose absence fails silently (Decision 8).
- **Third-party gaps are not clew's.** clew ships no hints or build flags for another library's
  internals. A gap is documented with what clew's own test app does about it, and reported
  upstream: Netty's shared-arena shutdown hang under Lettuce (`-H:+SharedArenaSupport` in
  `clew-native-smoke`), and Spring Security's missing hints for `JwtAuthenticationToken`.
- **AOT freezes conditions**: the task store, OAuth2, the transport, `clew.stdio.enabled`,
  `spring.main.web-application-type` and the application's own `@Profile` and
  `@ConditionalOnProperty` handler beans are fixed when the image is built (Decision 10). The stdout
  guard still reads `clew.stdio.enabled` at run time.
- **stdio is native-capable** (Decision 17): clients launch servers as commands, so startup
  matters most there. The stdout guard runs from `spring.factories`, the guard's
  `web-application-type=none` default applies, logs go to standard error only, and the process
  exits 0 when standard input ends. The first response comes in tens of milliseconds.
- **CI** (`native.yml`) runs weekly and on dispatch, never on pull requests or pushes (pull requests
  run the JVM build), each leg through `native-acceptance.sh`. Four legs, each against a native image: the conformance app with the full
  conformance suite (also covering the in-memory task store), `clew-native-smoke` on JDBC and on
  Redis (OAuth2, method security, validation, prompts, tasks and Actuator), and `clew-stdio-it`'s
  subprocess tests.

## 14. Testing

- **Unit tests:** behaviour first, with TDD for every feature. The
  standard is set by the team's quality bar: zero SonarCloud issues and
  mutation testing where the project's tooling supports it.
- **Conformance:** `clew-conformance` is driven by
  `@modelcontextprotocol/conformance` in CI, on both JVM and native. The
  suite drives servers by URL only, so it covers the HTTP transport; the
  stdio transport is covered by `clew-stdio-it`'s subprocess tests instead
  (§10a).
- **Store contract:** `clew-task-tck` runs the same tests against every
  store, and each store module runs them against its real backend in
  Testcontainers. The TCK and the shipped stores build the SPI records
  through their builders, the stable construction path (§9.2), never the
  canonical constructors.
- **Multi-node:** `clew-task-multinode` runs two engines sharing one
  store, over Redis and over PostgreSQL. It proves:
  - takeover after a simulated node death resumes at the first unfinished
    step;
  - cancel on node A interrupts the execution on node B;
  - concurrent `tasks/update` calls resume exactly once;
  - a caller with a different principal on the other node gets the same
    error as for an unknown task.
- **Replay:** tests for fingerprint drift, a replayed old token reusing
  the same `StepKey`, the journal size cap, key rotation, and token
  tampering.

## 15. Clean authorship rule

clew must not contain code copied verbatim from mocapi or ripcurl.
- The inputs are the MCP spec, the conformance suite, and this design
  document.
- mocapi's source, tests, ADRs and design docs may be read as prior art
  (James, 2026-12-18), for example its transports. Ideas and approaches
  carry over; code and comments are written fresh for clew, never pasted
  or transcribed.
- ripcurl source is still not opened.
- Model types are written from `schema.ts` and `schema.json` (§3), not
  copied from mocapi.

## 16. Open items

None. The builder check's questions were answered in §3, §8.3, §9.3,
§9.4 and §13.

## 17. Left to the builder

- Exact Java signatures of the engine/transport contract and context
  APIs, within the shapes above.
- Annotation attribute names beyond those named here.
- Internal package layout.
- Plan ordering. Suggested: model → JSON-RPC core and dispatch → tools
  with the parameter model → HTTP transport → conformance green on JVM →
  journal and elicitation → tasks in memory → durable stores and multi-node →
  OAuth2 → native CI → remaining primitives.

## 18. Brand

clew gets its own brand kit, made with the `oss-brand-kit` skill in the
style of James's other libraries:
- logo;
- wordmark;
- favicon;
- docs-site colours, on the shared jwcarman MkDocs theme.

The thread/labyrinth story is the obvious motif. The kit must exist
before the repo goes public and the docs site is published. It's a
separate deliverable from the code.

## 19. mocapi transition

- mocapi enters maintenance: security and dependency fixes only, as 1.4.x
  under `com.callibrity`, until clew 1.0 ships.
- At clew 1.0, mocapi's README gets one line pointing to clew. No other
  changes are made in the Callibrity repos.
- Ledgerless, James's own project and mocapi's known user, migrates to
  clew after 1.0 and serves as its first real-world user.
- clew's docs have no "coming from mocapi" guide (James, 2026-12-19).

## 20. After 1.0

These are candidates for 1.x, roughly in order (guards moved into 1.0 as milestone 7a, James 2026-12-18; a Who integration stays out of 1.0, James 2026-12-19):
- push notifications for tasks;
- MCP Apps and A2UI, unless scheduled before 1.0;
- more prompt template engines (Mustache first);
- an actuator endpoint;
- store-synced clocks: a `Clock` that tracks Redis or database time, so
  nodes agree on "now" without relying on NTP (James, 2026-12-18);
- opaque-token introspection for `clew-oauth2`, with an audience-checking introspector;
- the March 2027 spec, if adopted, which is additive under the 12-month
  deprecation policy.
