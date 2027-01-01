# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- clew everything's map view draws the map and the thread when a host, such as the MCP Inspector,
  opens `unwind_thread` by itself. It stayed on "Waiting for the map…".

### Documentation

- The Javadoc example of `ClewInteractiveContext` and the one in the elicitation guide booked the
  hotel when the user sent the form with "no" in it. They check the answer now.

## [0.9.0] - 2027-01-01

0.8.0 was never published, so this lists every change since 0.7.0.

### Breaking changes

- `TaskStore` has a new method, `abandoned(now, limit)`, which a store of your own must implement:
  it lists the tasks `claim` would accept. `TaskStoreContract` tests it. The stores clew ships need
  no change, and no new schema.
- A Jakarta Validation constraint on an argument of a prompt, a resource template or a completer
  fails startup when nothing checks it. Until now it was ignored without a word. Annotate the
  bean's class with Spring's `@Validated` and add `spring-boot-starter-validation`, or remove the
  constraint.
- A constraint on a tool's argument or result, an elicited record or an event's payload or input
  that no schema keyword can enforce fails startup (or the elicitation) instead of being ignored.
  That covers `@Past`, `@Future` and constraints with a validator of your own, a constraint that
  doesn't fit the value (`@Pattern` on an `int`, `@Size` on a record), a `@NotNull` inside your own
  generic type, a composed constraint that sets an attribute of another with `@OverridesAttribute`
  (Hibernate's `@Range` does), Hibernate's `@Length`, and a `MULTILINE`, `UNICODE_CASE` or
  `COMMENTS` flag that would change what a `@Pattern` matches, given as a flag or in the expression
  (`(?m)`, `(?x)`).
- A constraint on a private field that the mapper can't tell the property of fails startup:
  `@Size(max = 3) private String n`, set by `setName`. So does one on the map behind a
  `@JsonAnySetter` or `@JsonAnyGetter`. Give the field its property's name or put the constraint on
  the setter's parameter, and mark a field that has nothing to do with the JSON `@JsonIgnore`.
- A constraint on the elements of an array (`List<@Size(max = 4) String[]>`), or on an array's
  brackets (`String @Size(max = 2) [] tags`), fails startup. Use a `List` for the first, and
  write the second as `@Size(max = 2) String[] tags`.
- `@NotNull` on a `@Nullable` property, or on an `OptionalInt`, `OptionalLong` or `OptionalDouble`,
  now makes it required and refuses null. An `Optional` one is still optional.
- A missing argument of a prompt, a resource template or a completer is reported as `No value for
  argument 'city'`, and a null one as `Argument 'city' requires a value`. Both said `Missing
  required argument 'city'`.

### Changed

- [Methodical](https://jwcarman.org/methodical/) now reads arguments, describes types and checks
  them against their schemas, where clew had code of its own. Schemas say the same things, though
  some are laid out differently.
- A `@Pattern` is written `^<regexp>$`, or `^(?:<regexp>)$` when it has an alternative, without the
  lookahead that strict tool schemas refuse. A trailing line break still doesn't match. Text quoted
  with `\Q` and `\E`, which only Java understands, is written out.
- Calls and lists do less work. A call no longer copies its arguments through JSON twice, and a
  list sends JSON written once at startup.

### Added

- `@Digits`, `@AssertTrue`, `@AssertFalse`, a repeated constraint, and a constraint composed of
  others (your own `@Sku` that carries `@Pattern`) are written into schemas, wherever they are.
  `@NotBlank` now refuses text that is only white space.
- A result's schema describes a property written by a getter with no field behind it, such as
  `getTotal()`. Such a getter that can return null needs `@Nullable`, as a field does.
- `@JsonUnwrapped` properties are described by the properties that take their place, and an
  argument's property read by a setter or a constructor parameter with no field of its name is
  listed. The first had a schema that refused valid values, and the second was left out. Like any
  other property a model fills in, the second needs a `@Schema(description)`: on that parameter, or
  on the getter.
- An argument type read with a builder (`@JsonDeserialize(builder = ...)`) is described by the
  properties its builder reads. A property only the builder has needs a `@Schema(description)` on
  the parameter of the builder's method.
- An argument of a prompt, a resource template or a completer that breaks a constraint Spring
  checks is invalid params naming the argument and saying what is wrong with it. Until now the
  client was told only "Internal error".
- Nodes look for lost tasks by themselves, every `clew.tasks.heartbeat-interval`: a task whose node
  crashed or shut down, or that was waiting for a node with room, now goes on without a client
  reading it. Until now it waited for the next `tasks/get` or `tasks/update`. A node starts to look
  once its lifecycle beans and web server have started. A task whose client never comes back is
  therefore finished too; `tasks/cancel`, `clew.tasks.max-attempts` and the task's ttl still end
  one.

### Fixed

- A failing argument with long, nested property names no longer fills the server's memory. Each
  violation names its place by every property name on the way, so a request far below
  `clew.http.max-request-bytes` could build gigabytes of text, and one out-of-range number under
  such names could keep a thread busy for many seconds. Validation now also stops once the
  violations hold 1,000,000 characters, with "too many violations; checking stopped". Tool and
  event arguments, structured results and elicitation answers are all checked this way.
- `@Schema(defaultValue = "3")` on an `int` property is written into a schema as the number `3`,
  and `"true"` on a `boolean` as `true`. Both were written as text.

## [0.8.0] - 2026-12-25 [YANKED]

Never published to Maven Central, and never will be: 0.9.0 replaces it, and has everything it had.

## [0.7.0] - 2026-12-24

### Breaking changes

- An event name that starts with `mcp.` fails startup: the protocol may name events of its own so.
- If you construct an event store yourself: `JdbcEventStore` takes a read timeout before the clock,
  and `RedisEventStore` takes a `RedisMessageListenerContainer` before the key prefix. The stores
  that Spring Boot configures need no change.

### Added

- Push delivery of events (beta): a client that keeps an `events/stream` request open gets each
  stored event over HTTP and stdio, from every store and on every node: at once with Redis and NATS,
  and within about a second with the others. It is on when events are;
  `clew.events.push.enabled=false` turns it off. A stream ends after an hour at most, or when the
  caller's JWT expires; `ClewIdentityResolver.credentialExpiry` gives the time for other
  credentials. Over stdio a client ends one with `notifications/cancelled`. Clients still poll an
  event that a `ClewEventSource` supplies. A client that reconnects soon is served from memory
  (`clew.events.push.buffer-size`, 4 MB for each event name), and at most
  `clew.events.push.max-catch-ups` streams on a node read the store at the same time. New properties
  are under `clew.events.push`, and new meters are `clew.event.streams`, `clew.event.pushed` and
  `clew.event.stream.duration`. See [Events](https://jwcarman.org/clew/guides/events/#push).
- `clew.events.jdbc.read-timeout` limits how long a read of the JDBC event store may take, 30 seconds
  by default.
- `EventStore.subscribe` lets a store tell a node at once that an event was appended on any node. Its
  default does nothing. Redis does it with an empty message on the channel `clew:events:<name>`, and
  NATS on the subject `_clew.appended.clew.events.<name>`; a user with restricted rights needs the
  right to them. See [Events](https://jwcarman.org/clew/guides/events/#push).

## [0.6.0] - 2026-12-23

### Breaking changes

- An application that starts today may fail at startup if a Jakarta Validation constraint sits on a
  type argument where no schema keyword can carry it, in a tool's arguments or only in its result:
  the type argument of your own generic type, a wildcard, or a map key that is not a `String`. The
  error names the parameter or component; move the constraint or remove it. Before, it was ignored.
- Constraints on type arguments that were ignored are now enforced, so a call that breaks one is
  refused. See Fixed.

### Added

- A `@ClewResource` or `@ClewResourceTemplate` method may return a Spring
  `org.springframework.core.io.Resource`. Its bytes are sent as text if they are valid UTF-8, else
  as a base64 blob; its MIME type comes from its file name unless the annotation sets one; and one
  that does not exist is "Resource not found". See
  [Resources](https://jwcarman.org/clew/guides/resources/#a-file).

### Fixed

- A Jakarta Validation constraint on a type argument is now honoured. On a tool parameter,
  `Optional<@Positive BigDecimal>`, `List<@Size(max = 4) String>` and
  `Map<@Size(max = 4) String, @Positive Integer>` now add their keywords to the input schema, and a
  call that breaks one is refused; so do constraints deeper inside a record component's type, and
  one on an array's brackets, `String @Size(max = 4) []`. The guide lists the few that are still
  not read. See [Tools](https://jwcarman.org/clew/guides/tools/#schemas).
- `@Size` and `@NotEmpty` on a `byte[]` now allow for its base64 form. On a tool parameter,
  `@Size(max = 5) byte[]` refused more than 5 characters, so 5 bytes; it is now `"maxLength": 8`. On
  a record component, for a `byte[]` or a `char[]`, they wrote `minItems` and `maxItems`, which mean
  nothing to a string.
- A constraint on a `Map` tool parameter itself, such as `@NotEmpty Map<String, Integer>`, now adds
  `minProperties` or `maxProperties`.
- `Optional<@Size(max = 4) List<String>>` on a record component limits only the list, not the
  length of each string too.
- An elicitation form shows a limit placed inside an `Optional`, such as
  `Optional<@Size(max = 40) String>`. Before, the answer was held to a limit the form did not show.
- An `Optional` inside a list, array or map, such as `List<Optional<BigDecimal>>` or
  `Map<String, Optional<Integer>>`, is described as its value or `null`, at any depth, on a tool
  parameter, a record component and a result. Before, most were described as an `object`, so a valid
  call such as `{"v": [1]}` was refused, and `null`, which is read and written as the empty
  `Optional`, was not allowed.

## [0.5.0] - 2026-12-23

### Added

- The Kafka event store is now tested on Redpanda too, with the same contract as on Kafka. The guide says how to
  stop Kafka's client from logging two lines for every poll.
- `clew-event-nats` (beta): keeps published events in NATS JetStream, one stream for each event. It
  needs NATS 2.11 or later, a `Connection` bean and streams that the application creates; startup
  fails naming each that is missing or does not fit. `clew.events.store=nats` chooses it and
  `clew.events.nats.subject-prefix` names the subjects. See
  [Events](https://jwcarman.org/clew/guides/events/#nats).
- What clew does with its event store is observed, whichever store it is:
  `clew.event.append.duration` for each write, with a span under whatever published the event, and
  `clew.event.trim.duration` for each removal of expired events. Both are tagged with
  `clew.event.name` and, for a failure, `error.type`. See
  [Observability](https://jwcarman.org/clew/guides/observability/#published-events).

## [0.4.0] - 2026-12-22

### Breaking changes

- Two properties are renamed: `clew.replay.active-key` is now `clew.encryption.active-key`, and
  `clew.replay.previous-keys` is now `clew.encryption.previous-keys`. As environment variables they
  are `CLEW_ENCRYPTION_ACTIVEKEY` and `CLEW_ENCRYPTION_PREVIOUSKEYS`. Startup fails while an old
  name is set. Keep the keys themselves: tokens sealed before the upgrade still open.
  `clew.replay.token-ttl` and `clew.replay.max-journal-size` keep their names.
- With `clew-task-jdbc` and JPA, a journaled step or a due status write inside a transaction now
  takes a second connection from the pool: the pool may need to grow. See `clew-task-jdbc` under
  Fixed.
- `clew-api` is split into a package per feature. Only the imports change; the types shared by
  every feature, such as `ClewParam`, `ClewIcon` and `ClewIdentity`, stay in
  `org.jwcarman.clew.api`.
  - `ClewTool`, `ClewToolContext`, `Hint`, `ToolResult`, `ClewTask` and `TakeoverPolicy` move to
    `org.jwcarman.clew.api.tool`.
  - `ClewPrompt`, `ClewPromptContext`, `ClewPromptTemplate` and `ClewPromptTemplates` move to
    `org.jwcarman.clew.api.prompt`.
  - `ClewResource`, `ClewResourceTemplate` and `ClewResourceContext` move to
    `org.jwcarman.clew.api.resource`.
  - `ClewCompletion` and `ClewCompletionContext` move to `org.jwcarman.clew.api.completion`.
  - `ElicitForm`, `ElicitResult` and `ClewElicitationDeclinedException` move to
    `org.jwcarman.clew.api.elicit`.
  - `ClewExceptionTranslator`, `TranslatedError`, `ProtocolError`, `ToolError`,
    `ClewProtocolException` and `ClewToolException` move to `org.jwcarman.clew.api.error`.
  - `ClewApp` and `AppVisibility` move to `org.jwcarman.clew.api.app`.
- `clew-model` carries free-form JSON as Jackson trees instead of maps, and depends on
  `jackson-databind`. These components are now `ObjectNode`: `Tool.inputSchema` and
  `Tool.outputSchema`, `CallToolRequestParams.arguments` and `CallToolRequestParams.inputResponses`,
  `ElicitRequestFormParams.requestedSchema`, `GetTaskResult.result` and `GetTaskResult.error`, and
  `Skill.frontmatter`. `ProgressNotificationParams.progressToken` is now `JsonNode`. The JSON on the
  wire is unchanged.
- `ClewIdentity.claims()` is a `ClewClaims`, read by kind, instead of a `Map<String, Object>`.
  Before: `(String) ctx.identity().claims().get("email")`, null when absent. Now:
  `ctx.identity().claims().getString("email")`, an `Optional`, empty when the claim is absent or of
  another kind; `getBoolean`, `getLong` and `getDouble` are alike, and `getStrings` returns a list.
  A `ClewIdentityResolver` that builds an identity passes `ClewClaims.of(map)` or
  `ClewClaims.NONE`. Change your own SpEL too: `claims()['tier']` still parses and fails only when
  evaluated; write `claims().getString('tier').orElse('')`.
- `ClewExceptionTranslator<E>` takes only an `Exception` type. A translator for `Throwable` or an
  `Error` no longer compiles: clew never translates an `Error`, so one for an `Error` never ran.
  Use `Exception` for a translator that catches everything.

### Added

- MCP Events (`io.modelcontextprotocol/events`, SEP-3415, `ext-events@537c03d`), as a beta that may
  change in any minor version. A record annotated with `@ClewEvent` and published with Spring's
  `ApplicationEventPublisher` is stored, and clients read it with `events/list` and `events/poll`.
  Off until `clew.events.enabled=true`. Push and webhook delivery are not supported yet. See the
  [Events guide](https://jwcarman.org/clew/guides/events/).
  - A client's arguments filter by equality; a `ClewEventPredicate` bean filters in code, a
    `ClewEventAccess` bean decides who may subscribe, and a `ClewEventSource` bean serves events the
    application already keeps.
  - Four stores: in memory, and the new modules `clew-event-jdbc`, `clew-event-redis` and
    `clew-event-kafka`. With `clew-event-jdbc` an event commits with the application's transaction.
    You create the JDBC tables, from the scripts in the module, and the Kafka topics, one for each
    event. Redis must be 7.0 or later.
    `clew-event-tck` has the tests a store of your own must pass.
- `@ClewBeta` marks the API types that may change in any minor version.
- An `events` example (port 8101).
- An application may supply the encryption keys as an `EncryptionKeys` bean, made with
  `EncryptionKeys.of(active, previous)`; the `clew.encryption` properties are then not read.

### Fixed

- **A startup failure could print an encryption key.** Since 0.1.0: when the indexes of
  `previous-keys` had a gap, the startup failure printed a key. It now names the property only. If
  a key of yours is in a log, replace it. An `active-key` given as a list now fails startup too; it
  was ignored, and an ephemeral key was used.
- `clew-task-jdbc`, since 0.1.0: when the application's transaction was JPA's, on the store's
  `DataSource`, the task store worked on that transaction's connection. In a `@Transactional` task
  tool, `ctx.step`, and `ctx.progress` when a status write was due, committed the tool's changes so
  far, so a later rollback did not undo them; a store write that failed rolled them back, and the
  transaction then committed nothing, without an error; and the store read uncommitted changes.
  Applications with only JDBC transactions are not affected. The store now takes its own connection.
- Since 0.1.0, over HTTP and stdio: a handler's thread had the system class loader as its context
  class loader. In an executable jar (`java -jar`) and in a WAR in a servlet container, a library
  that loads classes by name there, such as the Kafka client, failed with "Class ... could not be
  found" or a `ClassNotFoundException`; with DevTools it got a second copy of the application's
  classes. A handler now has the loader of the thread that received the request.
- Since 0.1.0: `tasks/cancel` could interrupt a task while clew was saving its progress. With
  `clew-task-jdbc` that closed the database connection and logged an error with a stack trace; the
  task was still cancelled. The interrupt now waits until the save is done.
- Since 0.1.0: a request whose handler threw an `Error` got no response. Over HTTP the client waited
  for `clew.http.request-timeout`; over stdio, or with that timeout at `0`, without limit. It now
  gets an internal error (-32603) at once. The `Error`, which was printed on stderr as `Exception in
  thread "clew-request-N"`, is now an ERROR log entry: change any alert on that text.

## [0.3.0] - 2026-12-22

### Breaking changes

- `ClewContext` is replaced by per-handler context types: `ClewToolContext` for `@ClewTool`
  (task tools included), `ClewPromptContext` for `@ClewPrompt`, `ClewResourceContext` for
  `@ClewResource` and `@ClewResourceTemplate`, and `ClewCompletionContext` (caller identity
  only) for `@ClewCompletion`. A handler that declares another kind's type fails startup.

### Added

- MCP Skills (`io.modelcontextprotocol/skills`, SEP-2640, ext-skills v0.1.0): every folder holding
  a `SKILL.md` under `skills/` on the classpath is served as a skill, its files at
  `skill://<path>/<file>`, with a manifest of their `sha256` digests and sizes. `skills/list`,
  `skills/get`, `resources/directory/read` and the `server/discover` entry
  `{"directoryRead": true}` appear only when a skill exists. Skill files are read with
  `resources/read` and left out of `resources/list`.
- `clew.skills.locations` (default `classpath*:skills/`) says where skills are found; the default
  ignores dependency jars, and a library's own folder is listed to opt in. `clew.skills.ttl`
  (default `5m`) is how long a client may cache a skill result or file.
- Startup checks every skill: frontmatter that YAML 1.1 and 1.2 hosts read alike (an ambiguous
  unquoted value says to quote it), the Agent Skills name and length rules, file names a URI
  carries unencoded, and at most 512 files and 16 MiB per skill.
- The startup banner has a `skills` row naming the skills by path.
- The everything example has a `labyrinth-guide` skill, with a nested skill, which its
  instructions point to; both apps opt in with `clew.skills.locations`.
- Two focused examples: `apps` (Trailhead trail cards, an MCP Apps view, port 8099) and `skills`
  (Trailhead trip planning, a skill, port 8100).

### Fixed

- A huge decimal in the body value of an integer `Mcp-Param` header (`1e400`, `1e100000000`) is a
  header mismatch like any other wrong value, not a crash or hang.

## [0.2.0] - 2026-12-21

### Added

- MCP Apps: `@ClewApp` links a tool, or every tool of a bean, to a `ui://` view, and writes
  `_meta.ui` on the tool. A view is loaded from `classpath:ui/<path>.html`, or served by a `ui://`
  `@ClewResource`; links, paths and files are checked at startup.
- `AppVisibility.APP` makes a tool only a view calls; `server/discover` advertises the
  `io.modelcontextprotocol/ui` extension once a view is registered.
- A `@ClewApp` tool the model can call fails startup if it returns `void`: it must send content.
- `ToolResult<T>` sends its value as `structuredContent`, with `T`'s output schema, and its own
  text, if set, in place of the JSON; `withMeta` sets the result's `_meta`.
- `ClewContext.supportsApps()` tells whether the client declared the MCP Apps extension.
- `clew.apps.*` properties: view metadata (`views`, `defaults`), `listing`, `versioned-uris`,
  `ttl`, `reload` and `size-warning`. `AppViewMeta` and `withUi` set a method view's metadata.
- The startup banner has an `apps` row naming the views.
- The everything example has a labyrinth map view: `show_map` and `describe_room` draw it, and a
  click lays Ariadne's thread with the app-only `unwind_thread`. CORS for browser hosts is opt-in.
- A tool may return a `Stream` (an `IntStream`, `LongStream` or `DoubleStream` too) or an
  `Iterator`: clew drains it into a list, then maps it as a `List` would be, advertising the same
  schema. A stream is always closed, also when an element fails.
- `@ClewTool(outputSchema = "schemas/x.json")` advertises a classpath resource as the tool's output
  schema instead of the generated one, for any return type with structured content
  (`CallToolResult` and `ToolResult` too); output validation checks results against it. A tool
  that advertises an output schema sends every value but a `CallToolResult` as
  `structuredContent`, text and content blocks included.

### Changed

- clew depends on `swagger-annotations` 3.0.0 (was 2.2.52), the Jackson 3 line, for `@Schema`.
- The everything example's `show_map` sends a text map and the map view's data, not an image;
  `describe_room` sends a sentence and the room's data.
- A tool that returns any `CharSequence` (a `StringBuilder`, say) sends one text block of its
  `toString()`, as a `String` does, instead of a quoted JSON string and `structuredContent`.

### Fixed

- A tool that returns a collection or array of content blocks (`List<ContentBlock>`,
  `TextContent[]`, ...) sends them as the result's `content`, in order, with no
  `structuredContent` or `outputSchema`, as `CallToolResult.of(list)` does. It sent the blocks as
  `structuredContent` without their `type`, breaking its own advertised schema. A tool declared to
  return `Object` gets the same when every element of a non-empty collection is a block.
- A structured result holding NaN or an infinity is a generic tool error with a warning naming the
  tool and where the number is. It was sent as the string `"NaN"`, breaking a number schema.

## [0.1.1] - 2026-12-20

### Fixed

- The startup banner shows clew's version in a native image too, where it showed `dev`: clew reads
  it from its own build-info, kept beside the banner in its jar, with a native-image hint.
- The example apps run Spring Boot's `build-info` goal, so each reports its own version in
  `serverInfo`, where the everything images reported `0.0.0`.

## [0.1.0] - 2026-12-20

### Added

- MCP 2026-07-28 model types for discovery and tools (`clew-model`). The content and result
  types are public API under semver; build them with static factories such as
  `TextContent.of(text)`, `ImageContent.of(data, mimeType)`, `AudioContent.of(data, mimeType)`,
  `EmbeddedResource.of(contents)`, `TextResourceContents.of(uri, text)`,
  `BlobResourceContents.of(uri, blob)`, `CallToolResult.of(blocks...)` and
  `CallToolResult.error(blocks...)`; the results set `resultType` to `ResultType.COMPLETE`. A
  factory takes only the required fields; each optional field has a `with` method that returns
  a copy (`withAnnotations`, `withMeta`, `withMimeType`, `withStructuredContent`). A
  `CallToolResult` a tool returns without a `resultType` is sent with `"complete"`.
- MCP 2026-07-28 model types for prompts, resources and completions (`clew-model`): `Prompt`,
  `PromptArgument`, `PromptMessage`, `GetPromptResult`, `ListPromptsResult`, `Resource`,
  `ResourceTemplate`, `ListResourcesResult`, `ListResourceTemplatesResult`, `ReadResourceResult`
  and `CompleteResult`. Build handler results with `PromptMessage.of(role, content)`,
  `GetPromptResult.of(messages...)` (then `withDescription`, `withMeta`),
  `ReadResourceResult.of(contents...)` (`ttlMs` 0 and `cacheScope` `private` unless changed
  with `withTtlMs` or `withCacheScope`; also `withMeta`) and `CompleteResult.of(values)` (then
  `withTotal`, `withHasMore`, `withMeta`); each sets `resultType` to `ResultType.COMPLETE`.
  `ResourceLink` has `ResourceLink.of(uri, name)` and the withers `withTitle`,
  `withDescription`, `withMimeType`, `withAnnotations`, `withSize`, `withIcons` and `withMeta`.
- A JSON-RPC 2.0 core with strict parsing, method dispatch and the engine/transport contract:
  each request runs on its own virtual thread and is cancelled by interrupt (`clew-engine`).
- `server/discover`, reporting the supported version, the `tools` capability and the server's
  identity under `_meta["io.modelcontextprotocol/serverInfo"]`.
- A primitive's JSON-RPC methods are registered, and its capability advertised in
  `server/discover`, only when it has at least one entry: `tools/list` and `tools/call` on a
  server with no tools get -32601 (method not found).
- A `cursor` on `tools/list`, `prompts/list`, `resources/list` or `resources/templates/list`
  gets -32602 "Invalid cursor": clew never issues one.
- Tools: `@ClewTool` and `@ClewParam` on Spring bean methods, with one parameter model driving
  both the generated JSON Schema (draft 2020-12, with `$defs`) and argument binding;
  `tools/list` (with an `outputSchema` for structured results) and `tools/call`. The default tool
  name is the method name in snake_case (`getWeather` is `get_weather`). An argument's name comes
  from `@ClewParam(name = ...)` or the `-parameters` compiler name only. `@Schema` describes a
  value; `@ClewParam` only names an argument or mirrors it into a header (`name`, `header`).
  Every tool, prompt, resource and resource template needs a non-blank `description`, and every
  model-facing parameter and record component a `@Schema(description = "...")`, or startup fails,
  naming the fix. A `@Schema(description)` on a record's type does not stand in for its
  components: each carries its own.
- User-supplied tool input schemas (`clew-api`): `@ClewTool(inputSchema = "schemas/my-tool.json")`
  names a classpath resource (a path from the classpath root, resolved with the bean class's class
  loader) whose JSON is advertised as the tool's `inputSchema` in place of a generated one, for
  keywords no Java signature produces (`allOf`, `if`/`then`/`else`, `$anchor`). It is read once at
  startup, which fails naming the tool if the resource is missing, is not valid JSON, or its root
  is not `"type": "object"`. Binding still follows the method signature, and the schema must
  agree with it by name: its `properties` name exactly the method's arguments, its top-level
  `required` lists every required argument, and its `x-mcp-header` annotations are exactly those
  of `@ClewParam(header)`; otherwise startup fails. A header property's type must suit its
  parameter's Java type (`string` for a `String`, `char`, enum or another type converted from a
  string such as `UUID` or a `java.time` value; `integer` for `byte` to `long`, their wrappers or
  `BigInteger`; `boolean` for a boolean; an `Optional` judged by its element), or startup fails
  naming the parameter. Other property types are **not** cross-checked, so a schema type that
  disagrees with the parameter's Java type surfaces only at call time, as a bad-argument error
  result. The resource is read by the application's `JsonMapper`.
- SEP-2243 parameter headers (`clew-api`): `@ClewParam(header = "Region")` on a tool parameter
  adds `"x-mcp-header": "Region"` to its schema property, so HTTP clients mirror the argument
  into an `Mcp-Param-Region` header. The suffix must be letters, digits and `-`, unique within the
  tool ignoring case, and the argument's schema type must be `string`, `integer` or `boolean`
  (a header property states its type in place, never through `$ref`); otherwise startup fails, as
  it does for `header` on a prompt, resource template or completer parameter. Before the tool
  runs, every such argument is checked against its header: a header missing while the argument
  has a value, present while it has none (absent or `null`), malformed, or different is JSON-RPC
  -32020 with HTTP 400. Matching follows the advertised schema type (of the generated or the
  supplied schema), so header and bound value cannot differ: a `string` (or enum) argument must
  be a JSON string equal to the header; a `boolean` a JSON boolean with the header exactly `true`
  or `false`; an `integer` a JSON number with an integral value within ±(2^53−1), with the header
  a plain decimal of the same value (`42` or `42.0`; no exponent, `+` or leading zeros). Header
  values in the `=?base64?...?=` form are decoded strictly (padding required, standard alphabet
  only, valid UTF-8); any other value is literal and must be printable ASCII. Any routing header
  sent more than once (an `Mcp-Param-*`, `MCP-Protocol-Version`, `Mcp-Method` or `Mcp-Name`
  header) is -32020 with HTTP 400 on any request or notification, stricter than the spec.
  In a supplied input schema, a header property must state its type as `string`, `integer` or
  `boolean`, suited to its parameter's Java type, and `x-mcp-header` anywhere but directly on a
  top-level property fails startup; an `x-mcp-header` key inside a data keyword (`default`,
  `examples`, `const`, `enum`) is data, not a header, and is allowed.
- The application's Jackson `JsonMapper` binds and generates schemas. Everything user-typed
  uses the application's `JsonMapper` bean (Boot's auto-configured one), or a plain default
  `JsonMapper` when there is none: tool argument binding, structured results, `ToolError`
  details, `ProtocolError` data, every `_meta` value inside a result a handler returns (the
  result's own, each content block's and each resource contents', for tools, prompts, resources
  and completions) and a returned `CallToolResult`'s `structuredContent`, reading a
  `@ClewTool(inputSchema)` resource, and the tool schema
  generator, which asks that mapper's own bean introspection for every property name, so a
  global `PropertyNamingStrategy` (for example `spring.jackson.property-naming-strategy`),
  `@JsonNaming` and `@JsonProperty` appear in the advertised schemas exactly as binding reads
  and writes them. clew's own mapper writes only the MCP wire (the JSON-RPC envelope and the
  `clew-model` records) and the data of errors clew raises itself (the `{"uri": ...}` of
  "Resource not found"), so an application Jackson setting never changes the protocol's field
  names. A tool's text block repeats its structured content's JSON exactly. There is no property for
  this and no override seam: configure Jackson as usual. The mapper's settings are the application's
  own, including ones that change a value's shape:
  with `WRAP_ROOT_VALUE` a structured result is wrapped, so its `structuredContent` does not
  match the generated `outputSchema`.
  Prompt arguments, template variables and completion values are still converted from strings
  by the `StringConverter`, not by Jackson. Known gaps: a custom serializer or deserializer is
  invisible to the schema generator, which still describes the Java type's members; names come
  from serialization introspection, so a property named differently for reading than for
  writing is advertised by its written name; enum constants are the values the mapper writes,
  so one that reads them differently disagrees; `java.time` values are described as strings,
  not the numbers a mapper writing dates as timestamps uses. Annotate the type or supply
  `@ClewTool(inputSchema)`. Two `JsonMapper` beans with neither `@Primary` fail startup.
- Tool input and output schemas leave out the properties the application's `JsonMapper` ignores:
  `@JsonIgnoreProperties` and `@JsonIncludeProperties` on a class or a mixin, config-override
  ignorals (`configOverride(type).setIgnorals(...)`) and `@JsonProperty(access = READ_ONLY)` or
  `WRITE_ONLY`. The input schema follows what binding reads, so a `READ_ONLY` property is not
  asked for; the output schema follows what is written, so a `WRITE_ONLY` property is not
  advertised. A name listed in `@JsonIgnoreProperties` with `allowGetters` or `allowSetters` is
  advertised in neither schema, although the mapper writes it (`allowGetters`) or reads it
  (`allowSetters`).
- Startup messages for tool, prompt and resource names or URIs that are not header-safe say
  that clew requires printable-ASCII names and URIs so `Mcp-Name` values need no encoding.
- `Mcp-Name` values in the `=?base64?...?=` form are decoded before they are compared with
  `params.name` or `params.uri`, as SEP-2243 requires, so a non-ASCII resource URI can be read.
- Startup checks for tools: a `@ClewTool` method that is not public, is static, or is final on a
  proxied bean fails startup, as does a tool name with a control or non-ASCII character or
  with leading or trailing whitespace (it travels in the `Mcp-Name` header). A prototype or scoped
  bean, or a `FactoryBean` product, with `@ClewTool` methods is skipped with a startup WARN naming
  the bean.
- Safe-by-default tool errors: a tool's exception becomes an `isError` result reading "Tool
  execution failed", so internal details never reach the client, unless the tool throws
  `ClewToolException` (message, and optional code and details, sent as written) or a
  `ClewExceptionTranslator` bean maps the exception to a `ToolError`. Create a `ToolError` with
  `ToolError.of(message)` and add the optional fields with `withCode(code)` and
  `withDetails(details)`, which return a copy. `ClewToolException` has four constructors:
  `(message)`, `(message, cause)`, `(toolError)` and `(toolError, cause)`, so a code and details
  travel only inside a `ToolError`:
  `throw new ClewToolException(ToolError.of("Not found").withCode("NOT_FOUND"))`. Throwing
  clew-engine's internal `JsonRpcException` from a tool is not supported.
- User-throwable protocol errors (`clew-api`): `ProtocolError`, a `TranslatedError` permit,
  is a JSON-RPC error with a code, a message and optional data. Create one with
  `ProtocolError.of(code, message)` or `ProtocolError.invalidParams(message)` (-32602), and add
  data with `withData(data)`, which returns a copy. The codes clew owns (-32700, -32600,
  -32601, -32603, -32020, -32021, -32022) are rejected. Throw
  `new ClewProtocolException(protocolError)` (or `(protocolError, cause)`; the cause is logged,
  never sent) from a handler, or return a `ProtocolError` from a `ClewExceptionTranslator`, to
  fail the request with that error. Outside tools (prompts, resources, completions) a
  `ClewToolException` or a translator's `ToolError` means nothing: the client gets -32603
  "Internal error" and a WARN says to throw `ClewProtocolException`.
- Prompts (`clew-api`): `@ClewPrompt(name, title, description)` on a Spring bean method, with
  `prompts/list` and `prompts/get`. An empty `name` means the method name in snake_case, as for
  tools. Each parameter is a prompt argument (named by the parameter or `@ClewParam(name)` and
  described with `@Schema(description)`; a `ClewContext` parameter is not one; an `Optional` or
  `@Nullable` one is optional) of any type the `StringConverter` converts (see below); any
  other type fails startup naming the parameter, and a value that fails to convert gets -32602
  naming the argument (never echoing the value). A
  prompt returns a `String` (one user text message), any content block (one user message), a
  `PromptMessage`, a `List<PromptMessage>` (or a subtype, or `List<? extends PromptMessage>`;
  sent with the prompt's description) or a whole
  `GetPromptResult` (sent as it is, a null `resultType` becoming `complete`); any other return
  type fails startup. `prompts/get` answers -32602 for a missing or non-string `name`, an
  unknown prompt (`Unknown prompt: <name>`), non-object `arguments` or a missing required
  argument (naming it). Prompt arguments are a map of strings, so every argument value must be a
  JSON string, declared or not: any other value, `null` included, gets -32602 naming the
  argument; extra string arguments are ignored. A prompt that throws gets -32603
  "Internal error" and a WARN unless it throws `ClewProtocolException` (or a translator returns
  a `ProtocolError`); a prompt that returns `null`, a list holding `null`, or a
  `GetPromptResult` whose `messages` are `null` or hold `null`, gets -32603 and a WARN; so does a
  result the application mapper cannot write (such as a `_meta` value), on every primitive. The
  `Mcp-Name` header must equal `params.name` on `prompts/get`, as on `tools/call`. Prompt
  methods follow the startup rules of tool methods, and a duplicate prompt name fails startup
  naming both beans. A method carrying two clew handler annotations (say `@ClewTool` and
  `@ClewPrompt`) fails startup naming the bean, the method and the annotations.
- Resources (`clew-api`): `@ClewResource(uri, name, title, description, mimeType)` on a Spring
  bean method, with `resources/list` and `resources/read`, and the `resources` capability
  (`listChanged` false, no `subscribe`) in `server/discover`. `uri` must be an absolute URI of
  printable ASCII (it travels in the `Mcp-Name` header); an empty `name` means the method name
  in snake_case. A resource method declares no parameter or only a `ClewContext`. It returns a
  `String` (text contents) or `byte[]` (base64 blob contents), both carrying the resource's URI
  and `mimeType`, any `ResourceContents`, a `List` of them, or a whole `ReadResourceResult` (sent
  as it is, a null `resultType` becoming `complete`); any other return type fails startup.
  `resources/read` answers -32602 for a missing or non-string `uri`, and -32602 "Resource not
  found" with `data.uri` (SEP-2164) for an unknown URI or a resource that returns `null`; a
  handler returns `null` for a missing resource and throws nothing for it.
  Failures follow the prompt rules: -32603 and a WARN unless the resource throws
  `ClewProtocolException`; a list holding `null` gets -32603 and a WARN. The `Mcp-Name` header
  must equal `params.uri` on `resources/read`. Resource methods follow the startup rules of tool
  methods, and two resources at one URI fail startup naming both beans.
- Resource templates (`clew-api`):
  `@ClewResourceTemplate(uriTemplate, name, title, description, mimeType)` on a Spring bean method,
  with `resources/templates/list`; `resources/read` resolves a URI to a static resource first, then
  to the first matching template. A template uses RFC 6570 `{name}` (one or more characters other
  than `/`, `?` and `#`) and `{+name}` (which also spans `/`, never `?` or `#`); every other
  operator, a modifier or a list fails startup, as does a repeated variable, two adjacent
  expressions (`{a}{b}`), more than one `{+name}`, a literal starting with `%` right after a
  `{name}` (that variable could never hold a percent-escape), a template with no variable (use
  `@ClewResource`) or one without a scheme. A `{name}` value cannot contain the first character of
  the literal that follows it (in `{y}-{m}`, `y` cannot contain `-`; clients percent-encode it, as
  with `/`), which keeps matching free of catastrophic backtracking, and a requested URI over 2048
  characters matches no template ("Resource not found"). Variable values are percent-decoded (`%XX`
  as UTF-8, `+` stays literal); a malformed escape matches nothing, so the client gets "Resource not
  found", never an internal error. Templates are tried by most literal characters, then fewer
  `{+name}` variables, then registration order; two templates that differ only in their variable
  names fail startup naming both. The method's parameters (besides a `ClewContext`) must be exactly
  the template's variables, each described with `@Schema(description)` and converted from its string
  by the `StringConverter`. Contents built from a `String` or `byte[]` carry the requested URI.
  `resources/list`, `resources/templates/list` and `resources/read` are registered, and the
  `resources` capability advertised, when there is any resource or template.
- Completions (`clew-api`): `@ClewCompletion(prompt | resourceTemplate, argument)` on a Spring
  bean method completes one argument of a `@ClewPrompt` or one variable of a
  `@ClewResourceTemplate` (named by its URI template exactly as written), with
  `completion/complete` and the `completions` capability (an empty object) in `server/discover`,
  both present only when at least one completer exists. Exactly one of `prompt` and
  `resourceTemplate` must be set; a completer of a prompt or template that does not exist, of an
  argument it does not have, with a parameter (other than a `ClewContext`) that is not one of its
  arguments, or of an argument another completer already completes (naming both beans) fails
  startup. The parameter named `argument` receives the partial value; the others receive
  `context.arguments`, which clients need not send, so each must be `Optional` or carry a known
  `@Nullable` on a reference type (a required or primitive one fails startup naming it); all are
  converted by the `StringConverter`. A completer returns a
  `List<String>` or a `CompleteResult` (sent as it is, a null `resultType` becoming `complete`);
  more than 100 values are cut to the first 100 with `hasMore: true` and `total` the number there
  were (or the result's own larger `total`). A known argument without a completer gets an empty
  list; an unknown reference type, prompt, template or argument gets -32602 (a `ref/resource`
  naming a static resource: "Resource '<uri>' has no arguments to complete"), as do malformed
  `ref`, `argument` or `context` params and a non-string context argument. Failures follow the
  prompt rules: -32603 and a WARN unless the completer throws `ClewProtocolException`; returning
  `null`, or a list holding `null`, gets -32603 and a WARN. `completion/complete` carries no
  `Mcp-Name` header.
- `StringConverter` (`clew-engine`, a supported override seam): converts prompt arguments, resource
  template variables and completer arguments from their strings. The engine's
  `DefaultStringConverter` handles `String`, primitives and wrappers, enums (by constant name),
  `UUID`, `URI`, `BigInteger`, `BigDecimal`, the `java.time` value types (ISO-8601) and an
  `Optional` of any of them. Under Spring Boot the auto-configured converter is Spring's: Boot's
  `ApplicationConversionService` with every `Converter`, `GenericConverter` and `Formatter` bean
  added, so an application type with a converter works as for a `@PathVariable`. Spring's conversion
  is used as it is, so it is looser than the default (`yes`/`on`/`1` booleans, trimming,
  comma-separated collections). A `StringConverter` bean of your own replaces it.
- A tool that declares a structured result (and so an `outputSchema`) but returns `null` is
  reported as "Tool execution failed" with a WARN naming the tool, since an empty result would
  not match its schema. So is a returned `CallToolResult` whose `content` is `null` or holds a
  `null` block, since the spec requires the content.
- `ServerCapabilities.Completions` (`clew-model`): the `completions` capability is a record,
  built with `ServerCapabilities.Completions.of()` and written as `{}`.
- Every client-supplied string an error message echoes (an unknown tool, prompt, method, protocol
  version or reference, an argument name, a repeated `Mcp-Param-*` header) is stripped of control
  characters and cut to 100 characters first.
- The Streamable HTTP transport (`clew-http`): one `POST` endpoint answering with JSON, or with
  SSE once a handler sends a notification; MCP routing headers validated against the body.
  Error responses omit an unknown `id` and echo the request's `id` once the message has parsed.
  A plain JSON error is HTTP 400 for client errors (-32700, -32600, -32602, -32020, -32021,
  -32022), 404 for an unknown method (-32601) and 200 for the server's own errors.
- One edge per transport for an exception that leaves the engine: over HTTP it goes to Spring MVC,
  and an exception handler on clew's controller alone answers it with -32603 and the request's
  `id`; over stdio the request thread writes that -32603 line. Once an HTTP response has switched
  to SSE, that -32603 is the stream's last event and the stream ends normally. Both log it once at
  ERROR, and neither answers a cancelled request. An `Error` is never caught: it ends its thread,
  and a task it leaves is left to its lease.
- Request envelope checks on the Streamable HTTP transport, all before dispatch: every request
  must carry `_meta` with `io.modelcontextprotocol/protocolVersion` and
  `io.modelcontextprotocol/clientCapabilities` (an object; `clientInfo` stays optional), and a
  `progressToken`, when present, must be a string or an integer; otherwise the client gets
  -32602 with HTTP 400 and the request's `id`. A notification whose `MCP-Protocol-Version`
  header names an unsupported version gets -32022 with HTTP 400 and no `id`. Every rejection
  before dispatch is HTTP 400, whatever its JSON-RPC code. A body whose `Content-Type` is
  missing or not `application/json` (parameters such as `charset` are allowed) gets HTTP 415,
  checked after `Accept` (406) and `Origin` (403) and before the body limit (413).
- Cancellation of a plain call: the call is cancelled when its stream closes (the client
  disconnects or the exchange fails) or when `clew.http.request-timeout` passes. Either way the
  handler's thread is interrupted and nothing more is written to the client. A
  `notifications/cancelled` is accepted with HTTP 202 like any other notification and ignored at
  DEBUG; the call it names runs on and answers as usual.
- A non-HTTP engine caller gets -32022 for an unsupported protocol version even when
  `clientCapabilities` is also missing.
- Progress notifications (`clew-api`): declare a `ClewContext` parameter on a handler method
  (it is never an argument and never in the input schema; one with `@ClewParam`, or wrapped in
  another type such as `Optional<ClewContext>`, fails startup) and call
  `ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"))`. `Progress.of(progress)`
  takes the required value; `withTotal(total)` and `withMessage(message)` return a copy. A
  non-finite value, or a total not greater than zero, is an `IllegalArgumentException`. When the
  request's `_meta` has a `progressToken`, each report is sent as `notifications/progress` with
  that token as it came (string or integer), switching the response to SSE; without one,
  `progress` does nothing and the response stays plain JSON. A value not greater than the last
  one sent is dropped with one WARN per request, never failing the handler, and a report after
  the request was cancelled is dropped at DEBUG. Call `progress` only on the handler's own
  thread: any other thread gets `IllegalStateException`. `ctx.isCancelled()` is true once the
  call was cancelled (even if the handler swallowed the interrupt) or the handler's thread is
  interrupted. Clew implements
  `ClewContext`; users must not, since later versions add methods to it.
- Steps and elicitation (`clew-api`): `ctx.step(name, type, work)` runs or replays a journaled step,
  with `work` a `Supplier`. `ctx.stepWithKey(name, type, key -> ...)` is the same step with `work`
  a `Function<StepKey, T>` that receives the step's stable key (`StepKey.value()` is
  `executionId/position/name`, for downstream idempotency keys). A generic result type is given
  as Specular's `org.jwcarman.specular.TypeRef` (`new TypeRef<List<Order>>() {}` or
  `TypeRef.listOf(TypeRef.of(Order.class))`) to either method.
  `ctx.elicit(name, message, type)` returns an `ElicitResult` (`Accepted`, `Declined` or
  `Cancelled`), and `.orElseThrow()` on it returns the accepted value or throws
  `ClewElicitationDeclinedException` (tool error code `ELICITATION_DECLINED` or
  `ELICITATION_CANCELLED`), so a declined elicitation is a tool error. A prompt, resource or
  completer that throws it gets -32603, logged at DEBUG rather than WARN. A name must match
  `[A-Za-z0-9_.-]{1,64}`, else `IllegalArgumentException`. Every argument is required, and the calls
  work only on the handler's own thread (`IllegalStateException` otherwise). The `ClewContext`
  Javadoc states the replay rules. `tools/call` supports both: an elicit with no answer yet returns
  an `InputRequiredResult` carrying a sealed `requestState` token, and a retry with the token and
  the client's `inputResponses` replays the tool. `prompts/get` and `resources/read` work the same
  way; `completion/complete` cannot ask, so an elicit there is an internal error (-32603) and a
  WARN, while a step runs and is never journaled. A client that has not declared the elicitation
  capability gets -32021 when an elicit must reach it, which is HTTP 400 unless the response has
  already switched to SSE (for example after progress), in which case the error arrives as an SSE
  event; a recorded answer needs no capability.
- `ElicitResult.accepted()` (`clew-api`) returns the accepted value as an `Optional`, which is
  empty when the user declined or cancelled; `ElicitResult` is sealed, so a switch over its three
  results needs no default branch.
- Journaled replay rules (`clew-api`, stated in the `ClewContext` Javadoc). Code between journaled
  calls must be deterministic: wrap clock reads, random IDs and lookups in a step. A step can run
  more than once if a crash lands before its result is recorded, so a side effect passes
  `StepKey.value()` downstream as an idempotency key. A step's result must be JSON-serializable
  (the application's `JsonMapper` writes it into the journal, and every round, the first
  included, gets the copy read back, with its numbers exact: a `BigDecimal` keeps its digits and
  its scale), and steps cannot nest. If a step's work throws, nothing is
  recorded and the next round runs it again. Catching a step's failure and then making another
  step or elicit diverges on the next round, with one WARN; fall back inside the step's work. A
  round that reaches a different call from the one recorded at its position, or returns before
  every recorded call, fails with -32602. An elicit's type is a flat record of strings, URIs,
  dates, booleans, numbers, enums, enum lists or sets, or `Optional` of those, and each elicit in an
  execution needs a distinct name (in a loop, build one from the index).
  Elicitation works in `tools/call`, `prompts/get` and `resources/read` only.
- `requestState` tokens: the journal travels to the client as an opaque token sealed with
  AES-256-GCM, bound to the request's method, target, arguments and principal, valid for the TTL (10
  minutes by default) and capped at 64 KiB of journal by default. A token is reusable within its TTL
  and is not single-use: a client that sends it again replays the execution again, and a step not
  yet recorded in it runs again, so the stable `StepKey` is the protection; exactly-once side
  effects without downstream idempotency keys need a task. Keys rotate through
  `clew.replay.previous-keys` (a token sealed under a previous key still opens). The arguments are
  compared as JSON trees, strictly: `1` and `1.0` differ, and so do a `null` and a missing property;
  a number too large for a `double` is the string `"Infinity"` in every round, so it still matches
  on retry. A token that is not a string or does not open gets -32602 "Invalid requestState"; one
  that opened but expired, or belongs to another request, gets -32602 "requestState has expired" or
  "requestState does not match this request". A token or a key is never logged.
- Context propagation: each request runs on a virtual thread named `clew-request-N` inside a
  Micrometer context-propagation snapshot of the servlet thread, so registered thread-local
  context (the security context, the current observation, MDC) reaches tool methods.
- HTTP security defaults: with no configured allowlist only a missing or loopback `Origin` is
  accepted, request bodies are limited to 4 MiB, and requests time out after 5 minutes.
- Spring Boot auto-configuration and `clew-streamable-http-spring-boot-starter`, the one
  dependency to add for a server over Streamable HTTP. Both clew starters depend on
  `spring-boot-starter`, as Boot's own starters do; the HTTP one also brings
  `spring-boot-starter-webmvc` (Spring MVC on Tomcat). In `clew-spring-boot-autoconfigure`,
  `clew-http` and Spring MVC are optional: without them the engine still starts. Seven
  beans are supported overrides: a user bean replaces clew's `ToolRegistry`, `ExceptionTranslators`,
  `StringConverter`, `TaskStore`, `ClewPromptTemplates`, the HTTP transport's `ClewIdentityResolver`
  or (with Spring Security) `IdentityAuthentications` (the first three live in internal packages,
  `org.jwcarman.clew.engine.tool` and `org.jwcarman.clew.engine.handler`; their Javadoc says what
  users may rely on). The transports' settings come from their properties only. clew's other beans
  are internal and not extension points: a plain user bean of another clew type fails startup, and
  a `@Primary` one is unsupported.
  Every package outside `clew-api` and `clew-model` is documented as internal. The properties:
  - `clew.server.name`, `clew.server.version`, `clew.server.title`: the server identity;
  - `clew.http.path`: the endpoint path (default `/mcp`);
  - `clew.http.allowed-origins`: the exact `Origin` values to accept, each `scheme://host` with
    an optional `:port` and nothing else, in lower case and without the scheme's default port, as
    a browser sends it; a host with a trailing dot or any other entry fails startup with a
    message that starts `clew.http.allowed-origins: ` (default: loopback only);
  - `clew.http.max-request-bytes`: the request body limit (default 4 MiB, at most
    2147483646 bytes);
  - `clew.http.request-timeout`: the per-request timeout (default 5 minutes, `0` for none). It
    overrides `spring.mvc.async.request-timeout` for the endpoint, and a response that switches to
    a stream gets the time left of it, not a fresh timeout;
  - `clew.replay.active-key`: the key that seals `requestState` tokens, standard base64 of exactly
    32 bytes (generate one with `openssl rand -base64 32`). When it and `clew.replay.previous-keys`
    are both unset (absent, not merely empty), an ephemeral key is generated at startup and a
    handler that takes a
    `ClewContext` logs one WARN: requests waiting for input then do not survive a restart or work
    across nodes. Configure a key for more than one node, or for restarts that must not strand
    waiting requests, and rotate it periodically: make the new key active and keep the old one in
    `previous-keys` for one `token-ttl`;
  - `clew.replay.previous-keys`: keys that still open tokens sealed before a rotation; they need
    an active key, and a key that is blank, not base64, not 32 bytes or repeated fails startup with
    a message that starts with the property and never shows the key. A blank active key
    (`clew.replay.active-key=`) fails startup with `clew.replay.active-key: must not be blank`;
    only an unset one gives the ephemeral key;
  - `clew.replay.token-ttl`: how long a `requestState` token stays valid (default 10 minutes, must
    be positive);
  - `clew.replay.max-journal-size`: the largest journal a round may build (default 64KB, must be
    positive, at most 2147483647 bytes).
- A conformance app and script that run the official MCP conformance suite (0.2.0) against clew
  on the JVM. Scenarios that need deprecated features (sampling, roots, logging) are listed in
  `expected-failures.yaml` with their reasons; see the module's README.
- A startup banner, logged once at INFO when the application has started (before its runners, so
  with or without a web server, and over stdio), as a single log event: a header line with the
  clew version, the MCP version and the transport (`Streamable HTTP at /mcp`, `stdio`, or
  `engine only` without a transport), then one row each
  for tools, prompts, resources, templates and completions with the count and, when there are
  ten or fewer, their names in registration order, and a replay row (`ephemeral key`, or `N keys
  configured`; a key and its ID are never printed). The clew version is the jar's
  `Implementation-Version`, or `dev` when the jar carries none. A completion is named
  `<prompt name or URI template>:<argument>`. Rows for the pluggable pieces follow: `task store`
  with task tools (the store's class, `(not durable)` for the in-memory default), `identity`
  over HTTP (`OAuth2 resource server (JWT)`, `Spring Security principal`, `anonymous (no Spring
  Security)` or the application's resolver), `observation` (`on` only when an
  `ObservationRegistry` with a handler is in play), and `prompt engine`, `tool registry`,
  `translators` and `converter` only when the application replaced clew's bean. No row shows a
  secret, key, issuer or URL. A child context's started event does not log it again. Set
  `clew.banner.enabled=false` to silence it. The ephemeral-key warning stays a separate WARN.
- Each handler registration logs one DEBUG line from the handler scanner, `Registered tool
  'get_weather' → com.example.Weather.weather` (likewise for a prompt, resource, resource template
  and completion), so a large server stays quiet by default.
- Durable tasks, the `io.modelcontextprotocol/tasks` extension (SEP-2663), on one node or
  many.
  `@ClewTask` goes beside `@ClewTool` on a method (alone it fails startup, naming the method);
  `required` (default `false`) and `onTakeover` (a `TakeoverPolicy`, default `RESUME`) are its
  options. The server alone decides whether a call becomes a task; a legacy `task` request
  parameter is ignored. For a client that declares the extension on the request, a task tool runs
  synchronously until its first `ctx.step`, and the handoff happens at that step: the client gets
  a `CreateTaskResult` (`resultType` `task`, `ttlMs`, `pollIntervalMs`) and the handler continues
  in the background from the top, with the journal replayed. An elicit before the first step is an
  ordinary `input_required` round with a `requestState` token, and no task exists yet. A tool that
  returns before any step gives an ordinary result and no task, and one without a `ClewContext`
  parameter becomes a task before it runs. The task keeps the call's execution ID, so `StepKey`s
  are the same across the handoff. A client that did not declare the extension gets an ordinary
  call, or -32021 with the extension in `requiredCapabilities` before the handler runs when the
  tool is `required`.
- Task outcomes. A returned value, a `ClewToolException`, a translated exception, an argument
  error and any other unexpected exception complete the task with a `CallToolResult`. An
  argument error is an `isError` result with the argument's own message (logged at DEBUG), and
  an unexpected exception is an `isError` result whose text is "Tool execution failed" (logged
  at WARN), the same as for a plain call. A `ClewProtocolException`, a replay divergence
  (-32602), a journal over `clew.tasks.max-journal-size` (-32603) and a lost node under `FAIL`
  fail the task with that error. Status messages, a failed task's included, are stored without
  NUL characters, which PostgreSQL text cannot hold; the error keeps them.
- `tasks/get`, `tasks/update` and `tasks/cancel`. `tasks/get` returns the task's status and
  status message, with `inputRequests` while it is `input_required`, `result` when `completed`
  and `error` when `failed`. A task is `working`, `input_required`, `completed`, `failed` or
  `cancelled`, and the last three are final. `tasks/update` delivers `inputResponses`: the answer
  to the pending prompt resumes the task exactly once however many updates race, an answer to any
  other key is ignored, and the update is acknowledged either way. A task asks for one input at a
  time and keeps only the answer to the pending prompt. `tasks/cancel` sets a `cancelled` status
  and acknowledges; a final task is acknowledged unchanged. When the cancel reaches the node
  running the task, that node interrupts the execution at once; any other node running it sees
  the cancellation within one heartbeat. Either way `ctx.isCancelled()` turns true and anything
  the execution produces afterwards is discarded. `tasks/cancel` is the only way
  to cancel: `notifications/cancelled` is ignored. All three methods require the extension on the
  request (else -32021), and a task ID that is malformed (not the 22 base64url characters clew
  makes; refused before the store is asked), unknown, expired or owned by another principal gets
  the same -32602 "Task not found". `tasks/result` and `tasks/list` are not methods (-32601).
  Progress reported inside a task becomes its status message, not a notification, written at
  most once per `clew.tasks.status-interval`; a report within the interval is dropped, and so is
  one made while a resumed or taken-over handler replays its journal, so the status never goes
  back. A status write the store fails on is dropped with one WARN and counts toward the interval.
  A failed task's status message is its error's message.
- Takeover. The node running a task holds a lease that a heartbeat renews. The heartbeat never
  waits on one task's store call: a renewal that finds a write of the task in flight is made by
  that write before it lets go, so a task that writes all the time keeps its lease. A `tasks/get` or
  `tasks/update` that reads a `working` task whose lease has expired claims it atomically (there is
  no background sweeper). `onTakeover = RESUME` replays the handler from the journal, so recorded
  steps and answers return at once and work continues at the first unfinished step; `onTakeover =
  FAIL` fails the task with "Task execution was lost", for tools whose work must not be replayed
  after the node running it is lost; it applies only to a task whose lease expired. A takeover is
  logged at INFO and a failure by `FAIL` at WARN, naming the task's short ID, its tool, the previous
  lease's owner and how long ago that lease expired. A node that does not have the task's tool (a
  rolling deploy that adds a tool) runs nothing of it: `tasks/get` answers with the task as stored
  and claims nothing, and `tasks/update` stores the answer with no lease, as a full node does, so
  the next read on a node that has the tool claims and runs it. A `FAIL` task whose lease expired is
  failed by any node, with the tool or without it. A `tasks/update` reaching a node where an earlier
  execution of the task is still alive, but has lost its lease, resumes the task there and stops the
  earlier execution, whether or not that node's heartbeat has noticed the loss. Steps are what a
  takeover skips, so put side effects in steps and pass `StepKey.value()` downstream as an
  idempotency key; a step can still run twice if the node is lost before its result is recorded. A
  runner that closes (a graceful shutdown) releases the leases of its `RESUME` tasks, so the next
  read on any node takes them over at once, and that takeover counts an attempt; a `FAIL` task keeps
  its lease until it expires and is then failed, since its work must not be replayed. Under Spring
  Boot the runner closes as the context stops, after the web server and before the Redis connection
  factory, so the store can still release the leases.
- Store failures. A store operation may throw any `RuntimeException`, and clew treats its outcome
  as unknown: a journal write or a settle is retried while the lease lasts, a claim, resume or
  renewal is read back, a status update is dropped, a task created but unable to start is failed,
  and anything else still unknown is left to the lease. A `get` or `create` that throws reaches
  the transport, which answers -32603.
- Attempt limit. A task is started at most `clew.tasks.max-attempts` times: its first execution
  counts, and so does every start after it has run, whether its node crashed (the lease expires) or
  shut down gracefully (the lease is released): both count. A start past the limit fails the task
  with -32603 "Task exceeded its attempts", under the lease it just took, instead of running it,
  logged at WARN; a step that crashes its node, ends it gracefully or always outlives its lease is
  not replayed for the task's whole ttl. Input rounds do not count: a task resumed after the client
  answers, and a task parked on a full node before it ever ran, start without an attempt.
- Task request context. After the handoff a task runs on a background virtual thread with no request
  context: no Spring `SecurityContext`, no request attributes and no MDC, on every node, the node
  that created the task included. The handler starts again from the top there, so its code before
  the first step runs a second time without that context. No access token is stored, so a tool
  that needs the caller's credentials is not a task tool. Tool arguments come from the client, so
  they are never proof of identity, and they are stored with the task until its ttl.
- Task identity. A task's owner is the caller's `ClewIdentity.key()` (null when anonymous), and
  only the owner may `tasks/get`, `tasks/update` and `tasks/cancel` it. Its attributes carry the
  whole identity as `{"identity":{"issuer":...,"subject":...,"claims":{...}}}`, and the handler's
  `ctx.identity()` is rebuilt from them on every node, claims included (null claims are dropped).
  A task whose rebuilt key is not exactly its owner fails with -32603 before its handler runs.
  An integral claim comes back as a `Long` and `2.0` as a `Double`, on every store.
- `ClewIdentity` claim kinds. Its constructor holds each claim as a `String`, `Boolean`, `Long`,
  `Double` or immutable `List<String>`: `Integer`, `Short` and `Byte` become `Long`, a
  `BigInteger` that fits a `Long` becomes one, `Float` becomes `Double`, and any other value, a
  non-finite number or an integer beyond `Long` included, is an `IllegalArgumentException` naming
  the claim. It also rejects a blank subject or
  issuer, and claims without a subject. Clew's JWT resolver and task stores go by the same
  constructor, so a custom `ClewIdentityResolver` gives handlers the same claims on a plain call
  and in a task.
- `clew-oauth2`, an OAuth2 resource server for the HTTP transport, built on Spring Security's. Every
  request needs a bearer JWT whose `aud` contains `clew.oauth2.resource` exactly (no case folding,
  no trailing-slash matching), with an `exp` and a non-blank string `iss` and `sub`. clew checks
  `exp` and `nbf` itself (60 seconds of skew), whatever the decoder validates. A token that is
  expired, not yet valid, badly signed, unsigned, for another audience or missing one of those
  claims gets 401 `invalid_token`. Which issuers are trusted is the `JwtDecoder`'s business. Only
  the `Authorization` header carries a token, through Spring's default resolver: one in
  `?access_token=` is not read (a request with only that is a 401), and when both the header and the
  query carry one, the header's is used. Protected resource metadata (RFC 9728) is served at
  `/.well-known/oauth-protected-resource` and at that URL suffixed with `clew.http.path`, with
  `resource`, `authorization_servers`, `scopes_supported`, `bearer_methods_supported: ["header"]`
  and `tls_client_certificate_bound_access_tokens: false`. The 401 challenge names the metadata URL
  in `resource_metadata`, built from `clew.oauth2.resource` as RFC 9728 §3.1 says
  (`https://host/.well-known/oauth-protected-resource` followed by the resource's path), or, under a
  servlet context path, the URL the application serves below it
  (`https://host/app/.well-known/oauth-protected-resource/mcp`), where clients that build the §3.1
  URL themselves need a proxy mapping it (the context path is the servlet context's, never
  `X-Forwarded-Prefix`); and the scopes in `scope`. A 403 is `insufficient_scope`, with both. The
  caller's `ClewIdentity` is the token's `iss` and `sub`, with the claims named in
  `clew.oauth2.identity-claims` that are strings, numbers, booleans or lists of strings; `exp`,
  `iat` and `nbf` are epoch seconds. The `clew.oauth2` auto-configuration is
  `org.jwcarman.clew.autoconfigure.security.ClewOAuth2AutoConfiguration`. Opaque tokens are not
  supported. `clew-oauth2` brings Spring Boot's security and resource-server auto-configuration at
  runtime.
- OAuth2 auto-configuration, with `clew-oauth2` on the classpath:
  - `clew.oauth2.resource` (required): an absolute `https` URI, or `http` on `localhost` or
    `127.0.0.1`, with no user information, query or fragment;
  - `clew.oauth2.authorization-servers`: `spring.security.oauth2.resourceserver.jwt.issuer-uri`
    when unset; at least one is required;
  - `clew.oauth2.scopes`: advertised in the metadata and the challenges; each without whitespace,
    quotes or backslashes;
  - `clew.oauth2.identity-claims`: none by default.

  A value that breaks its rule fails startup, naming the property, and so does a `clew.http.path`
  that holds a quote, a carriage return or a line feed. The application's
  `JwtDecoder` checks signatures and issuers; without one, startup fails naming
  `spring.security.oauth2.resourceserver.jwt.issuer-uri` and `jwk-set-uri`. While the application
  has no `SecurityFilterChain`, a default one opens the metadata URLs and authenticates everything
  else; an application with its own chain applies `http.with(clewOAuth2Configurer,
  withDefaults())` and exempts `clew.http.path` from CSRF protection, or a request with no token
  gets 403 instead of the 401 challenge. The MCP endpoint requires authentication whatever the
  chain's authorization rules say: an anonymous call to it, or to any path below it such as
  `/mcp/`, gets the 401 challenge even under `permitAll()` or with no rules; the default chain's
  CSRF exemption covers the same paths. Any other
  authentication on that chain (session login, HTTP Basic, remember-me) passes too, and gives
  an identity with no issuer; prefer a stateless chain for the endpoint. Startup fails, naming
  the fix, when no Spring Security filter chain is registered or when the chain that serves the
  endpoint (`clew.http.path` below Spring Boot's `DispatcherServletPath`, or
  `spring.mvc.servlet.path` without one), or the endpoint with a trailing `/`, does not apply the
  configurer; a chain whose matcher cannot be evaluated at startup is named as the cause.
  Excluding the auto-configuration is the only way to run without it.
- Behind a proxy, `clew-oauth2` takes nothing from request headers for `resource_metadata`.
  Set Boot 4.2's `server.request.header.forwarded.*` properties (`strategy`, and `use-prefix` for
  `X-Forwarded-Prefix`) so the application routes the request as the client sent it. Map the
  host-root well-known URL to the served one for clients that ignore the header.
- Caller identity from a token. The `ClewIdentity` has the token's `iss` and `sub` and a snapshot of
  the claims named in `clew.oauth2.identity-claims`, each a `String`, `Boolean`, `Long`, `Double`
  or `List<String>`; an `Instant` such as `exp` becomes its epoch second as a `Long`; other values,
  an integer beyond `Long` among them, are left out. The caller is the request's principal or,
  without one, the authenticated `Authentication` in Spring Security's context. A task keeps that
  snapshot as of its creation, in plain text in the store until it expires; the token is never
  stored.
- Keycloak 26 is tested end to end. It ignores the RFC 8707 `resource` parameter, so add an audience
  mapper to the client with `clew.oauth2.resource` as the audience; set `KC_HOSTNAME` so `iss` is
  stable; keep the `basic` client scope, which carries `sub`. Its tokens have `typ` `JWT`, not
  `at+jwt`, which clew accepts.
- Task limits. A node runs at most `clew.tasks.max-running` task executions at once. A task
  created or resumed on a full node is stored with no lease and does not run there; the next
  `tasks/get` or `tasks/update` on any node with room claims and runs it, whatever its
  `onTakeover`, since nothing ran that could have been lost. A full node claims nothing.
- Active-task caps. A task is active until it is completed, failed, cancelled or past its ttl.
  `clew.tasks.max-active-per-owner` caps one owner's active tasks, every anonymous caller counted
  as one owner, and `clew.tasks.max-active` caps them across the cluster. Both are checked when a
  task tool hands off, before the task is created: over either, `tools/call` fails with JSON-RPC
  error -32000 "Too many active tasks" and nothing is stored. A node adds the task starts it has
  in flight to the count, with no lock across store calls, so calls on one node never pass a cap;
  calls racing on other nodes at the same instant can, by about one per node. The caps bound
  active tasks only: finished tasks are not counted and stay until their ttl, journals (up to
  1 MiB by default) included, and the in-memory `TaskStore` keeps every task until its ttl. Put
  task tools behind authentication or rate limiting all the same.
- Expired tasks are absent. A task past its ttl is unknown to `tasks/get`, `tasks/update` and
  `tasks/cancel` on every store, whether or not the store has deleted it yet.
- Task discovery and routing. `server/discover` advertises
  `extensions["io.modelcontextprotocol/tasks"]` when at least one task tool is registered, and
  the three task methods are registered only then. A task method's `Mcp-Name` header is the task
  ID (`clew-http`).
- `TaskStore` (`org.jwcarman.clew.engine.task`, public SPI), eleven methods: `create`, `get` and one
  typed, guarded operation per change (`claim`, `renewLease`, `recordJournal`, `reportStatus`,
  `settle`, `awaitInput`, `resume`, `cancel`), and `countActive`. Each checks its guard and applies
  its effect as one atomic step, or changes nothing, so a backend can implement it as a single
  conditional write; the Javadoc states every guard and effect. A store never mutates the JSON trees
  it is given. `create` is visible to the next `get` before the client receives its
  `CreateTaskResult`. `InMemoryTaskStore` is the default and is single-node: tasks are lost on
  restart and not shared between nodes. Declare a `TaskStore` bean to replace it
  (`@ConditionalOnMissingBean`). `get` returns a task past its ttl as stored, and the caller
  judges expiry; `resume` and `cancel` refuse an expired task by the `now` they are given.
  `countActive(owner, now)` returns `ActiveCounts`, the owner's and the total count of tasks that
  are neither terminal nor expired, read together, for the active-task caps. Task IDs are 128-bit
  random values. A task ID is the task's bearer capability, so logs name a task by its first 8
  characters only; so does the `"Task already exists: <short id>"` that `create` throws for an ID
  that exists. A task's owner (`TaskRequest.owner`, null for anonymous) is an opaque string that
  `resume` and `cancel` compare exactly. `TaskRequest` carries `attributes`, a JSON object (empty
  when unused, never null) that a store keeps and returns untouched. `TaskRecord.attempts` is what
  `clew.tasks.max-attempts` checks: `claim` adds one when it replaces an expired lease, a crashed
  one or a released one, and none when the task has no lease. A node shutting down gracefully
  releases a lease by renewing it (`renewLease`) to the same owner and a deadline of now, so the
  next claim takes it at once and counts an attempt. The names of `TaskState` and `TakeoverPolicy`
  are stored, so they are frozen, and a test pins them. After 1.0, `TaskStore` gains no abstract
  method: a new operation arrives as a `default` method that keeps today's behaviour or throws
  `UnsupportedOperationException`.
- Builders for the task store records. `TaskRecord`, `TaskRequest`, `TaskPhase` and `TaskInput` each
  have a `builder()` (and `TaskRequest` a `toBuilder()`) that checks what the constructor checks;
  `Lease` and `ActiveCounts` are built through their constructors. They are the stable way for a
  store to build the records: the canonical constructors may gain components after 1.0, and a
  component added then has a builder default (null or zero), so an existing store keeps compiling.
- Clock bounds for tasks. Each node judges a lease by its own clock, so the nodes' clocks agree
  within `clew.tasks.lease-duration` minus `clew.tasks.heartbeat-interval` (20 seconds at the
  defaults), and startup fails when the heartbeat interval is over half the lease duration.
  Redis deletes a task key when its own clock passes the expiry the node computed; the stores
  judge a read's expiry, and the JDBC store sweeps expired tasks, by the node's clock.
- A pluggable clock. Every time clew reads (replay tokens, leases, task timestamps, and the
  stores' expiry checks and sweeps) comes from the application's `java.time.Clock` bean when
  exactly one exists (or one is `@Primary`), and from the system UTC clock otherwise. clew
  registers no `Clock` bean of its own, so a test can fix or advance task time and a
  skew-correcting clock can be supplied. The clock must track real time: Redis judges a task
  key's `PEXPIREAT` by its own wall clock, so a clock far behind deletes keys at once and one far
  ahead keeps them.
- Task configuration, twelve properties:
  - `clew.tasks.ttl`: how long a task lives, from creation (default `1h`, positive, at most 365
    days);
  - `clew.tasks.poll-interval`: the `pollIntervalMs` clients are told (default `1s`, positive);
  - `clew.tasks.lease-duration`: how long a lease lasts without renewal (default `30s`,
    positive);
  - `clew.tasks.heartbeat-interval`: how often the node renews its leases and notices
    cancellation (default `10s`, positive, at most half the lease duration);
  - `clew.tasks.max-journal-size`: the largest journal of a task (default `1MB`, positive, at most
    2147483647 bytes);
  - `clew.tasks.node-id`: this node's identity in leases (default: 16 random hex characters
    chosen at startup, not blank, at most 255 characters). Node IDs must be unique across the
    cluster, since a lease is told apart from another node's by its owner;
  - `clew.tasks.max-running`: the most task executions the node runs at once (default `256`, at
    least 1);
  - `clew.tasks.status-interval`: the least time between two status message writes of one
    execution (default `1s`, positive);
  - `clew.tasks.max-attempts`: the most times a task is started; crashes and graceful restarts
    count, input rounds do not (default `5`, at least 1);
  - `clew.tasks.max-active`: the most active tasks across the cluster (default `10000`, at least
    1);
  - `clew.tasks.max-active-per-owner`: the most active tasks of one owner (default `100`, at
    least 1);
  - `clew.tasks.store`: `memory`, `redis` or `jdbc` (see the store modules below).

  A value that fails these rules fails startup with a message naming the property. An app with no
  task tool starts no heartbeat thread and no runner. The heartbeat runs on a scheduler clew
  builds from Boot's `SimpleAsyncTaskSchedulerBuilder`, on a daemon thread named
  `clew-heartbeat-N`; the scheduler logs whatever a tick throws, an `Error` included, and runs the
  next tick as scheduled.
- A tool parameter that is a record, or an `Optional` of one, is checked at startup: the
  application's `JsonMapper` must supply every component, by name, from a creator parameter, as it
  does through the canonical constructor. Only the argument itself is checked, not records nested
  in other types, and a tool with a custom `@ClewTool(inputSchema)` is not checked. Startup fails
  naming the tool, the parameter, the record and the missing components.
- The startup banner has a `tasks` row, after `completions`, with the count and, when there are
  ten or fewer, the names of the task tools; it is absent when there are none.
- The conformance run has a third pass, the ten scenarios of the tasks extension, with
  `expected-failures-tasks.yaml` (43 checks pass; the one failing check is listed with its
  reason), and `TasksIT` runs the task lifecycle over HTTP.
- `clew-task-redis`: a Redis `TaskStore` (`org.jwcarman.clew.task.redis.RedisTaskStore`, public
  API) that shares tasks between nodes and keeps them across restarts. Each task is one hash at
  `<prefix>task:<taskId>` with a field for every part of the task; every operation is one Lua script
  that checks its guard and writes only the fields it changes, so a lease renewal does not
  rewrite the journal. Redis expires a task's key at its creation time plus its ttl, as garbage
  collection only: `get` returns a task past its ttl until Redis deletes it, and the engine
  judges expiry. The active tasks are kept in sorted sets beside the tasks,
  `<prefix>active` and one per owner at `<prefix>active:<SHA-256 hex of the owner>`, scored by
  expiry, joined on create and left on every terminal transition; the owner's text never appears
  in a key. A count drops the members expired by the counting node's clock, and its counts never
  go below zero or put the total below the owner's. Redis must not evict the store's keys
  (`noeviction`, or a `volatile-*` policy). The store runs on standalone, replicated and clustered
  Redis: the prefix carries a hash tag, so all of a store's keys share one Redis Cluster slot, and
  every script declares every key it touches. With `clew-task-redis` on the classpath and a
  `RedisConnectionFactory` bean, it is the task store. `clew.tasks.redis.key-prefix` sets the key
  prefix (default `{clew:tasks}:`; a prefix without a non-empty `{...}` is wrapped in braces).
  Without a connection factory, startup fails naming the cause unless `clew.tasks.store=memory`.
- `clew-task-jdbc`: a JDBC `TaskStore` (`org.jwcarman.clew.task.jdbc.JdbcTaskStore`, public API)
  that shares tasks between nodes and keeps them across restarts. Each task is one row with a column
  for every part of the task; times are epoch milliseconds and the JSON trees are text. Every
  operation is one conditional `UPDATE` whose `WHERE` clause holds its guard and which sets only the
  columns it changes, so a lease renewal does not rewrite the journal. Each write runs in a
  transaction of its own, so a task created inside an application transaction is kept even if that
  transaction rolls back; `get` is one `SELECT` outside any transaction, the caller's suspended. The
  store never runs DDL. The `owner` column holds the task's owner, `owner_hash` the lowercase hex
  SHA-256 of its UTF-8 bytes (null when anonymous), `attributes` its attributes as JSON text, and
  `attempts` the count `clew.tasks.max-attempts` checks. Concurrent creates of one ID that deadlock
  on MySQL or MariaDB (InnoDB, SQLState 40001) are tried again, at most five times in all, so the
  losers fail as "Task already exists" rather than with a deadlock. `get` returns a task whose ttl
  is up as stored, and expired rows are deleted after a task is created, at most once a minute; a
  failed sweep is logged and does not fail the create. Three indexes serve the queries that scan:
  one on `expires_at` for the sweep, one on `(state, expires_at)` for the active-task total, and one
  on `(owner_hash, state, expires_at)` for one owner's count, which compares the owner as well. With
  `clew-task-jdbc` on the classpath and a `DataSource` bean, it is the task store.
  `clew.tasks.jdbc.table-name` sets the table (default `clew_task`; an identifier, optionally
  schema-qualified). Without a `DataSource`, startup fails naming the cause unless
  `clew.tasks.store=memory`.
- The JDBC task table is the application's to create. `clew-task-jdbc` ships one reference script
  each for PostgreSQL, MySQL 8.0 or later, MariaDB 10.6 or later and H2, as
  `org/jwcarman/clew/task/jdbc/schema-<platform>.sql`, to apply with Flyway, Liquibase,
  `spring.sql.init` or by hand. Each can run on every startup: it does nothing if the table
  exists (the PostgreSQL and H2 scripts also add a missing index).
  MariaDB uses `utf8mb4_nopad_bin` and MySQL `utf8mb4_0900_bin`, so both compare exactly, as
  PostgreSQL and H2 do. For another table name, edit the script and set
  `clew.tasks.jdbc.table-name` to match. The JDBC store is created after Spring Boot's database
  initialization, and startup fails if its table does not exist, naming the script for the
  detected database and `clew.tasks.jdbc.table-name`. `clew-task-jdbc` brings no migration tool.
- Task store selection. `clew.tasks.store` (`memory`, `redis` or `jdbc`, in any case) picks the
  store. Unset, the Redis store is used if `clew-task-redis` is on the classpath (Redis wins over
  JDBC when both are), else the JDBC store if `clew-task-jdbc` is, else the in-memory store. A
  named durable store whose module is absent fails startup, naming the dependency; a durable
  module without its `RedisConnectionFactory` or `DataSource` fails with Spring's missing-bean
  message; a blank value fails. The store modules are optional dependencies of the
  auto-configuration: add `clew-task-redis` with Spring Boot's Redis starter, or `clew-task-jdbc`
  with its JDBC starter. `clew.tasks.store=memory` always means the in-memory store.
- `clew-task-tck`: `TaskStoreContract`, JUnit 5 tests that every `TaskStore` must pass, for
  anyone who writes a custom store. A test class extends it, supplies a store and implements
  `sweep()`, which runs the store's deletion of expired tasks (or nothing, where the backend
  expires them). Beside every guard, it pins exact comparison of owners, lease owners and pending
  keys (case, a trailing space, accent encoding), four races run 200 times each (cancel against
  settle, cancel against resume, claim against a stale renewal, concurrent creates of one ID),
  expired tasks being absent, a sweep that keeps live tasks, the active counts, a 1 MiB journal,
  and status messages with supplementary and control characters; a store that cannot hold NUL
  must refuse it with an exception, never store it altered.
- `TaskJson` (`org.jwcarman.clew.engine.task`, public) writes the JSON trees of a task as text and
  reads them back with their exact numbers, for store implementations. `TaskRequest`,
  `TaskPhase` and `Lease` keep instants and the ttl to the millisecond.
- Prompt templates (`clew-api`): `ClewPromptTemplates` (`compile(text)`, `load(path)`) and the
  immutable, thread-safe `ClewPromptTemplate` (`render(values)`). Clew's auto-configuration
  supplies the default engine as a bean; declare your own `ClewPromptTemplates` bean to replace
  it. The syntax is Spring's: `${name}`, `${name:default}` (the default may be a placeholder),
  and `\${name}` for a literal `${name}`; a placeholder whose name would be built from a value,
  as in `${${key}}`, counts as missing. A value without a default that is absent or `null`
  throws `IllegalArgumentException` with the message `Prompt template value 'name' is missing`;
  text that is not a well-formed placeholder is literal. A template sees only the values passed
  to `render`, never the `Environment` or system properties, and inserts each value literally:
  one containing `${...}` is not expanded. `load` reads a UTF-8 resource from the root of the
  application's class loader and throws `IllegalArgumentException` naming the path when it is
  missing or not valid UTF-8.
- Configuration placeholders in handler metadata: `${...}` in the `title` and `description` of
  `@ClewTool`, `@ClewPrompt`, `@ClewResource` and `@ClewResourceTemplate`, and in the `title` and
  `description` of `@Schema` on a model-facing parameter or record component, resolves against the
  Spring `Environment` at startup, with `\${` for a literal (in a Java string literal, write
  `\\${`). A placeholder that cannot be resolved fails startup, naming the handler and the
  attribute. Names, URIs, URI templates, `inputSchema` and headers are not resolved: a name
  containing `${x}` is advertised literally, a `@ClewResource` URI containing `${x}` is rejected as
  not absolute, and in a `@ClewResourceTemplate` URI template `${x}` is a literal `$` followed by
  the variable `{x}`, so startup fails for want of a parameter `x`.
- Required fields in tool schemas: every record component or bean property the binding mapper
  reads is `required`, at every depth and under its wire name. A field is optional when it is an
  `Optional` (`OptionalInt`, `OptionalLong`, `OptionalDouble`) or has a known `@Nullable`
  (JSpecify, Jakarta, JSR-305, Spring, JetBrains, Checker Framework, AndroidX or SpotBugs, matched
  by type, so another annotation named `Nullable` is ignored), on the field, getter, setter or
  creator parameter. An `Optional` or non-primitive `@Nullable` field, or top-level parameter not
  mirrored into a header, also admits `null`; `OptionalInt` and `OptionalLong` are `integer`,
  `OptionalDouble` is `number`. A handler parameter of any `Optional` kind, or a non-primitive
  `@Nullable` one, is optional: left out or sent as `null`, it receives the empty `Optional` or
  `null`. A result's schema lists a property as required only when the mapper always writes it,
  by Jackson's inclusion rules.
- `clew.server.instructions`: what `server/discover` tells clients about using the server. None
  by default; a blank value counts as none.
- `serverInfo` on every response: results and errors, over JSON and SSE, carry the server's name,
  version and title in `_meta["io.modelcontextprotocol/serverInfo"]` (in `error.data._meta` for
  an error), including a response a handler sends through its sink.
  `clew.server.include-server-info=false` turns it off. The version comes from
  `clew.server.version`, else Spring Boot's `BuildProperties`, else `0.0.0`.
- Tool hints: `@ClewTool` takes `readOnly`, `destructive`, `idempotent` and `openWorld`, each a
  `Hint` (`DEFAULT`, `TRUE` or `FALSE`). Only stated hints are sent, as the tool's `annotations`.
- Icons: a repeatable `@ClewIcon(src, mimeType, sizes, theme)` on tool, prompt, resource and
  resource-template methods, and `clew.server.icons[n].*` for the server (sent in
  `server/discover`). `theme` is a `Theme` (`DEFAULT`, `LIGHT` or `DARK`), for the property too.
  A `src` is an `https:` URI with a host, no user information and a valid port, or a non-empty
  `data:image/...` URI of at most 64 KiB in UTF-8; at most 8 icons per handler and for the server;
  an invalid icon fails startup.
- `clew-benchmarks`, never published: JMH benchmarks of `tools/call` and `tools/list` through
  `ClewEngine.handle`, reporting average time per call, with fifty and two hundred tools behind
  method-security gates. A workflow runs them on every push to `main` that changes more than docs,
  comments on a 20% slowdown and fails on a 50% one.
- Jakarta Validation and Swagger `@Schema` annotations on a tool's parameters and on its argument
  and result types shape its schemas: `@Size`, `@Min`, `@Max`, `@DecimalMin`, `@DecimalMax`,
  `@Positive`, `@NotBlank`, `@NotEmpty`, `@Email` and `@Pattern` become keywords. `@Schema` gives
  title, description, examples, inclusive and exclusive bounds, `multipleOf`, `minLength`,
  `maxLength`, `format`, pattern, allowable values and default, and `@ArraySchema` gives
  `minItems`, `maxItems` and `uniqueItems`, alike on a parameter and on a component. `@Pattern`
  and `@Email(regexp)` keep Jakarta's whole-value meaning: the pattern is written
  `^(?:<regexp>)$(?![\s\S])`, whose lookahead ends the input under JDK and ECMA-262 regex alike
  (the JDK's `$` alone also matches before a final newline), with `CASE_INSENSITIVE`, `MULTILINE`
  and `DOTALL` as `(?i:`, `(?m:` and `(?s:`; `UNIX_LINES`, `COMMENTS` or `CANON_EQ` fail startup
  naming the tool; a flag's modifier group is ES2025 syntax, which older ECMA engines (Node 22 and
  below) reject. A `@Schema(pattern)` stays unanchored, as OpenAPI means it. The annotations
  are metadata only: no Bean Validation provider runs, and `@NotNull` leaves `required` to clew.
  Without Jakarta Validation on the classpath, only `@Schema` adds keywords.
  `@Schema(requiredMode)`, `nullable` and `required`, and `@JsonProperty(isRequired)` are refused
  at startup, naming the member: the Java type alone decides what is optional.
- `Map<String, V>` schemas describe `V` under `additionalProperties`.
- A known `@Nullable` on a primitive parameter, record component or field fails startup, naming
  the tool and the member. A result field follows what the mapper writes: omitted when the mapper
  may omit it, required but nullable when it always writes it.
- Tool schemas describe values as the application's `JsonMapper` writes them: an enum by the
  values it writes for its constants (so `@JsonValue`, `@JsonProperty` and `@EnumNaming` count),
  `byte` as an integer, `byte[]` as a base64 string, `char[]`, `Locale`, `YearMonth`, `MonthDay`
  and `ZoneOffset` as strings, `Year` as an integer, `URL` as a `uri` and `URI` as a
  `uri-reference`. `LocalTime`, `Duration` and `Period` carry no `format`, since they may lack
  an offset or be negative, and a `JsonNode` argument accepts any value. A mapper that writes
  `java.time` values as timestamps still gets string schemas for them.
- Every `tools/call` is checked against the tool's advertised input schema, generated or
  supplied, after the `Mcp-Param-*` header check and before binding. The check is strict: JSON a
  lax client relies on Jackson to coerce (`"42"` for an `int`, `null` for a non-nullable) is
  rejected. A call that breaks it gets an `isError` result with one text item, a
  `<JSON pointer>: <message>` line per violation (at most 20, then `…and N more`; each cut to 200
  characters and made log-safe), and the tool never runs. `clew.tools.validate-input=false`
  turns it off. Each schema is compiled once at startup, and one the validator rejects (a bad
  `pattern`, a `$ref` it cannot resolve) fails startup naming the tool. References are never
  fetched: a remote or file `$ref` fails startup. Patterns run as written with the JDK's regex
  engine; the tools guide covers client-supplied regexes and the networknt format checks that can
  overflow the stack on very long values. `format` is asserted (an invalid `format: regex` value
  is a violation), and a number too large for a double (`1e400`) is "number is out of range";
  non-finite numbers are rejected.
  A call stops once one list of errors (its own, or one `anyOf`, `oneOf`, `not` or `if` branch's)
  holds 10,000, or once 1,000,000 errors were built in all (discarded branches included), with
  "too many violations; checking stopped" followed by those found, so a huge failing argument
  costs bounded memory and time while a large valid one passes.
- `clew.tools.validate-output=true` (off by default; meant for tests and CI) checks each
  structured result against the tool's output schema: a mismatch becomes an `isError` result,
  "Tool result does not match its output schema", and a warning names the tool.
- Elicitation forms carry titles, descriptions, bounds, formats and defaults: the Jakarta and
  Swagger annotations that shape tool schemas (`@Size`, `@Min`, `@Max`, `@Email`, `@Schema`) become
  `title`, `description`, `minLength`, `maxLength`, `minimum`, `maximum`, `minItems`, `maxItems`,
  `format` and `default`. The `@Schema` text resolves placeholders as tool descriptions do. A record
  that is only elicited needs no `@Schema(description)`. A form shows only the vocabulary the MCP
  elicitation form allows, but an answer is also validated against the exact `requestedSchema` sent
  and against the full tool-style schema of the record, so a pattern or exclusive bound the form
  cannot show still holds.
- Elicited records may hold `URI` (`format: uri`, answer must be absolute), `LocalDate` (`date`)
  and `OffsetDateTime`, `ZonedDateTime` or `Instant` (`date-time`) components. An `OptionalInt`,
  `OptionalLong`, `OptionalDouble` or `@Nullable` component is left out of `required`, as for tool
  parameters.
- `ElicitForm` (`clew-api`) builds defaults and choices at run time:
  `ctx.elicit(name, message, type, form -> form.defaultValue("count", 3).choose("city",
  List.of("cle"), value -> value, "Cleveland"))`. `choose(component, items, value, title)` and
  `choose(component, items, value)` take a function from each item to its value and its title.
  Choices on a `String` become `oneOf` with `const` and `title`; on a `List<String>` or
  `Set<String>` (askable only with choices) they become a multi-select of `anyOf`. Enum constants
  are titled by `@Schema(title)`. An answer outside the choices is rejected, and a `Set` rejects
  duplicates. The form may differ between rounds. A record component that does not exist, choices
  on another type, or a default that does not fit its type, bounds or choices fail with the
  record and component named.
- `clew-stdio` and `clew-stdio-spring-boot-starter`: the MCP stdio transport, newline-delimited
  JSON-RPC on standard input and output, for clients that launch the server as a subprocess. The
  same handlers serve it and HTTP. Adding the starter turns it on; `clew.stdio.enabled=false`
  turns it off. It brings no web stack (it does bring Logback, through `spring-boot-starter`) and
  defaults `spring.main.web-application-type` to `none`.
  A web application (for example one with both clew starters) serves HTTP only and logs one INFO
  line saying stdio is off. In a `@SpringBootTest` it stays off unless `clew.stdio.enabled=true`.
- The stdout guard: before logging starts, clew captures the real standard output for the stdio
  transport and points `System.out` at standard error, so console logs, the banner and stray
  `println` calls reach standard error. JVM logging and logback status messages bypass it; the
  Transports guide lists the `-Xlog` options and logging-file name that keep them off standard
  output.
- `clew.stdio.max-message-bytes` (`4MB`): a longer line is skipped without being buffered whole
  and gets -32600 with no id. A line that is not JSON gets -32700 with no id; an invalid request
  gets -32600 with its id when the id is a string or an integer. A blank line is ignored, and a
  JSON-RPC response from the client is dropped.
- `clew.stdio.shutdown-grace` (`10s`): when standard input ends, requests still running may
  answer for this long, then are cancelled; the context then closes and the JVM exits.
- Every stdio request is anonymous (`ClewIdentity.ANONYMOUS`) and carries no `Mcp-Param-*`
  headers, so header requirements apply only to transports that carry headers.
- `clew-stdio-it`, never published: a server on the stdio starter, driven as a subprocess over
  real pipes.
- Spring method security on handlers (`clew-spring-boot-autoconfigure`), enforced by the
  application's `@EnableMethodSecurity` proxy: `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`,
  `@PostFilter`, `@Secured`, JSR-250 and `@HandleAuthorizationDenied` on tools, prompts,
  resources, templates and completers. Startup fails, naming the handler and the
  `@EnableMethodSecurity` flag to set, for an annotation no proxy on its bean applies. Lists
  leave out what the caller may not use, and a hidden handler gives the unknown-name error. A
  denial during a call is -32001 `Forbidden` (`ErrorCodes.FORBIDDEN`). Each task run is checked
  as its rebuilt caller. Startup fails for `@AuthorizeReturnObject` on a handler, for
  `SecurityContextHolder` strategy `MODE_GLOBAL`, and for two `JwtAuthenticationConverter` beans.
- `IdentityAuthentications`, a replaceable bean that rebuilds a Spring `Authentication` from a
  `ClewIdentity` for task runs and stdio: anonymous, a synthetic `Jwt` converted by the
  application's `JwtAuthenticationConverter` (authorities from `clew.oauth2.identity-claims`), or a
  plain token.
- Example apps under `examples/`: http, tasks, secured, stdio, observability and everything, each
  with a README and requests. observability shows clew's spans, metrics and logs on a Grafana
  dashboard. everything shows every clew feature in one server, over HTTP and stdio.
- clew everything as two native multi-arch container images (linux/amd64 and linux/arm64),
  `ghcr.io/jwcarman/clew-everything` (HTTP) and `ghcr.io/jwcarman/clew-everything-stdio`, built,
  tested and published with build provenance after each release.
- Micrometer observations in the engine, with no clew API: `mcp.server.operation.duration` per
  request (a SERVER span), `clew.task.round.duration` per task execution round and
  `clew.step.duration` per executed step, named and keyed by the OpenTelemetry MCP semantic
  conventions. Spans are `{method} {target}`, `clew.task.round {tool}` and `clew.step {step}`. A
  task ID is only ever the short one. The engine uses Boot's `ObservationRegistry`, and observes
  nothing without one.
- Keys appear only when they apply, so the keys of a meter vary by operation: `rpc.status_code`
  for any error response, a bounded `mcp.protocol.version`, and `network.protocol.name` and
  `network.protocol.version` over HTTP. Micrometer's own `error` tag is dropped from clew's meters.
  In Prometheus, a missing label matches `error_type=""`.
- Span status and `error.type`: a caller error (-32700, -32600, -32601, -32602, -32002) is no
  error. Any other JSON-RPC error is `error.type` the code with status ERROR, described by its
  message. An `isError` result is `_OTHER`, a timeout `timeout`, a disconnect `_OTHER`.
- A client's `traceparent`, `tracestate` and `baggage` in `_meta` make its span the parent, and
  the HTTP server span is linked. Without them the HTTP span is the parent and nothing is linked.
- `clew.observability.record-client-address` (off by default) puts `client.address` and
  `client.port` on spans, never on metrics.
- Notifications and requests rejected before dispatch are not observed. For OTLP in seconds, set
  `management.otlp.metrics.export.base-time-unit=seconds`.
- `GlobalObservationConvention<ClewRequestObservationContext>` and
  `GlobalObservationConvention<ClewTaskObservationContext>` beans replace the default names and
  keys; `DefaultClewRequestObservationConvention` and `DefaultClewTaskObservationConvention` are
  the defaults to extend. Two `ObservationRegistry` or two `Clock` beans fail startup.
- The `clewOperationDurationBuckets` `MeterFilter`: the semconv advisory buckets, 0.01 to 300
  seconds, on the request timer. A bean of that name replaces it, and Boot's `slo` property wins.
- MDC keys `mcp.method.name`, `jsonrpc.request.id`, `gen_ai.tool.name`, `clew.execution.id` and
  `clew.task.id`, set around each request and task round and restored afterwards, over HTTP and
  stdio.
- Audit events, with an `AuditEventRepository` bean: `MCP_TOOL_CALL`, `MCP_PROMPT_GET`,
  `MCP_RESOURCE_READ` for calls to registered targets, with `outcome` `success`, `tool_error`,
  `error` or `incomplete`. They hold no arguments, tokens or claims, and they ride on the request
  observation. A denial is Spring Security's own `AUTHORIZATION_FAILURE`. `ClewAuditEvents` holds
  the names.
- GraalVM native images, over HTTP and stdio: clew registers the hints for handler methods and
  their parameter and return types, `@ClewTool(inputSchema)` files, model types, `prompts/**`
  templates and the JDBC scripts. Schemas are still generated at startup. Types a handler names
  only in its body take Spring's `@RegisterReflectionForBinding`.
- Method security in a native image: Spring AOT builds the `@EnableMethodSecurity` proxies, and
  clew registers each superclass and interface that declares a handler method, so an
  inherited annotation is found for lists as on the JVM.
- Under Spring AOT, the handler scan reads only the beans AOT marked as holding handlers.
- A native CI workflow: the MCP conformance suite, a secured smoke app on JDBC and on Redis, the
  stdio subprocess tests, and clew everything over HTTP and stdio, each against a native image,
  run weekly.

[Unreleased]: https://github.com/jwcarman/clew/compare/0.9.0...HEAD
[0.9.0]: https://github.com/jwcarman/clew/releases/tag/0.9.0
[0.8.0]: https://github.com/jwcarman/clew/releases/tag/0.8.0
[0.7.0]: https://github.com/jwcarman/clew/releases/tag/0.7.0
[0.6.0]: https://github.com/jwcarman/clew/releases/tag/0.6.0
[0.5.0]: https://github.com/jwcarman/clew/releases/tag/0.5.0
[0.4.0]: https://github.com/jwcarman/clew/releases/tag/0.4.0
[0.3.0]: https://github.com/jwcarman/clew/releases/tag/0.3.0
[0.2.0]: https://github.com/jwcarman/clew/releases/tag/0.2.0
[0.1.1]: https://github.com/jwcarman/clew/releases/tag/0.1.1
[0.1.0]: https://github.com/jwcarman/clew/releases/tag/0.1.0
