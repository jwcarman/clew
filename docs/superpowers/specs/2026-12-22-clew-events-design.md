# clew Events extension design

Status: approved 2026-12-22 · Date: 2026-12-22 · Author: James Carman · Target: 0.4.0 (beta, opt-in) ·
Reviewed: builder check, Fable (2026-12-22)

## 1. Intent and why

The Events extension (`io.modelcontextprotocol/events`, SEP-3415 Final, `modelcontextprotocol/ext-events`, Beta)
lets a client ask a server "what happened since my cursor?" and get typed event occurrences back. An agent can then
react to things that happen in the application (an incident opened, an order shipped) instead of re-reading state
with tools.

James wants it in 0.4.0 to keep clew at the state of the art. It is a **deliberate exception** to clew's "stable or
final specs only" rule: the SEP is Final but the extension is Beta. So it ships **opt-in and labelled beta**, it may
change between minor releases, and it implements one pinned spec commit:
`modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32` (2026-12-11; the repository has no tags).

Who uses clew: Spring Boot teams putting MCP in front of their own application. Their events are mostly "something
happened in my app", and their code already has the spot where it happens. So the design is built around **hosted
events**: the app publishes, clew stores, serves, filters and pages. Apps that already own a real change feed (an
outbox, a Kafka topic, Gmail history) can serve it themselves through a **source bean**, with the same declaration.

**Success:** a developer writes a payload record, an optional subscription record, and one `publishEvent` call. An
Events client lists the event, polls it with arguments, resumes from its cursor across restarts (with a durable
store and a configured key), and sees only what it may see. Startup fails, naming the fix, for anything a client
would trip over.

## 2. Goals, non-goals, anti-goals

**Goals (0.4.0)**
- Poll delivery: `events/list` and `events/poll`, exactly as the pinned spec defines them, with its error codes.
- One declaration style for every event: a payload record with `@ClewEvent`, plus an optional input record.
- Hosted events: Spring's `publishEvent` bridged into an `EventStore`, with four stores: in-memory (default),
  JDBC, Redis and Kafka, and a TCK all four pass.
- Automatic equality filtering from the input record; a `ClewEventPredicate` bean for custom filtering.
- App-managed events through a `ClewEventSource` bean.
- Access control with an optional `ClewEventAccess` bean, whose `allows` Spring's `@PreAuthorize` can guard, for
  every kind of event.
- Every Events API type marked `@ClewBeta`.
- Sealed cursors; `maxAgeMs` honoured by seeking in the store.
- Reorganize `clew-api` into feature packages first (§5.1).
- Native images, a guide, an example, startup banner, OpenTelemetry.

**Non-goals (0.4.0)**, see §9
- Push (`events/stream`) and webhook delivery (`events/subscribe`). Push comes in a later 0.4.x or 0.5.0; webhook
  waits for the extension to reach Stable.
- `notifications/events/list_changed` (needs `subscriptions/listen`, which clew does not have) and the discover
  entry's `listChanged`.
- `Mcp-Param-*` header mirroring of event arguments (`x-mcp-header` on input components).
- Event types with no replay (`cursor: null` responses) and lifecycle hooks (`onSubscribe`/`onUnsubscribe`).
- A per-poll `transform` hook (reshaping the payload per subscriber).
- A clew-specific publish API (§5.4 says why).
- Pagination of `events/list`: one page, as clew's other lists.

**Anti-goals**
- **Two ways to declare an event.** The earlier sketch (an annotated method returning a batch for app-managed events,
  an annotated record for hosted ones) is dropped: one declaration, two places the events can come from.
- **Silent loss nobody can see.** Events published to a type clew does not host, an unreadable stored event, a
  cursor that cannot be opened: each is logged or reported (`truncated: true`), never dropped without a trace.
- **Serving an event a caller may not see.** Access is decided per poll (`allows`) and per event (`accepts`), with the
  caller's identity, before anything leaves the server.
- **Defensive bloat.** Every check names its failure. Payloads are the app's data: clew does not scan, size-check or
  sanitize them (the spec puts "payloads are untrusted data" on the client).

## 3. Constraints and spec facts

**Spec (pinned commit).**
- `events/list` → `ListEventsResult extends PaginatedResult`: `events[]` of descriptors `{name, title?, description,
  delivery, inputSchema, payloadSchema, _meta?}`. `delivery` is a non-empty subset of `poll`/`push`/`webhook`; clew
  sends `["poll"]`.
- `events/poll` params: `name`, `arguments?`, `cursor?` (absent or `null` = start from now), `maxAgeMs?`,
  `maxEvents?` (minimum 1). Result: `events[]`, `cursor` (nullable), `truncated`, `hasMore`, `nextPollMs` (all
  required). Occurrence: `{eventId, name, timestamp, data, _meta?}` (`cursor` on occurrences is push/webhook only).
- A null cursor returns no events and a fresh cursor. `maxAgeMs` makes replay start at the later of the cursor and
  `now − maxAgeMs`; it is ignored for a null cursor; servers that can read by time SHOULD seek. `truncated: true`
  is the one gap signal, never an error.
- `hasMore: true` → client polls again at once; otherwise it waits `nextPollMs` (clients floor it at 1000 ms).
- Errors: `NotFound` -32023 (`data.kind` MAY be `"event"`), `Forbidden` -32024, `ResourceExhausted` -32025,
  `Unsupported` -32026, `InvalidParams` -32602 for arguments that fail `inputSchema`.
- Over HTTP, `events/poll` carries `Mcp-Name` = `params.name` (Base64 sentinel allowed); a mismatch is -32020
  `HeaderMismatch`, HTTP 400. `events/list` carries none.
- Discover: `extensions["io.modelcontextprotocol/events"] = {}` (no `listChanged`).
- Guarantees: at-least-once only with durable history; event ids let clients drop duplicates.

**clew facts.**
- MCP 2026-07-28 stateless only; Spring Boot 4.2, Java 25, Jackson 3. Two mappers: clew's mapper for the wire, the
  app's `JsonMapper` for everything the app supplies (payloads, inputs, source cursors).
- Per-handler contexts (0.3.0): `ClewRequestContext` (identity) is the shared base. The 0.3.0 design names
  `ClewEventContext` as 0.4.0's addition on this pattern.
- `RequestStateCodec` seals `requestState` with AES-256-GCM under `clew.encryption.*` keys (active, previous); with no
  key configured, a key is generated at startup.
- Method security: `MethodSecurityHandlerAccess` builds a gate per handler from argument-free checks (lists hide what
  the caller may not use; a hidden name looks unknown), and Spring's proxy enforces every annotation on the call.
  `AccessDeniedTranslator` answers -32001 `Forbidden`.
- `HeaderValidator.NAMED_METHODS` maps methods to the param `Mcp-Name` must equal.
- Task stores are separate modules (`clew-task-redis`, `clew-task-jdbc`), chosen by class on the classpath plus
  `clew.tasks.store`, with `clew-task-tck` and `clew-task-multinode`. Event stores mirror this.
- Skills registers its methods only when non-empty and adds its discover entry then; Events does the same.

## 4. Approaches considered

1. **Records plus beans found by type (chosen).** An event is a payload record with `@ClewEvent(input = …)`.
   Hosted events are published with Spring's `publishEvent` into a store, filtered automatically or by a
   `ClewEventPredicate` bean. App-managed events swap the store for a `ClewEventSource` bean. Annotation-driven like
   the rest of clew, Spring-native, one declaration.
2. **A registration handle, as the TypeScript SDK does.** A builder per event with `check` or `emit` + `match`.
   Explicit, but a builder in an annotation-driven library, and arguments lose the tool-style schema rules.
3. **Annotated methods plus annotated records.** A `@ClewEvent` method returning a batch for app-managed events, a
   record for hosted ones. Two unrelated styles; hosted events have nowhere to filter or check access; serving is
   invisible in the app's code.

Within approach 1, James also weighed and rejected: a declared `@ClewEvents` interface that clew implements (a
proxy to publish through); `@ClewEventParam` field markers on the payload (one record cannot carry different
schema text, or different required-ness, for the payload and the input); and `@PreAuthorize`/`@PostFilter` on the
record type (Spring would not enforce them there, and they put access rules on a data class).

## 5. Design

### 5.1 Package reorganization (first task)

`clew-api` is one package of 35 types; Events adds eight, and the beta marker one more. Before Events, move every type to a feature package. This
is a breaking change with no deprecation (clew has no users; James 2026-12-21): `CHANGELOG.md` `[Unreleased]` gets
a `### Breaking changes` entry listing the moves.

| Package | Types |
|---|---|
| `org.jwcarman.clew.api` | `ClewBeta` (new, §5.12), `ClewParam`, `ClewIcon`, `ClewIcons`, `Theme`, `ClewIdentity`, `ClewRequestContext`, `ClewInteractiveContext`, `Progress`, `StepKey` |
| `api.elicit` | `ElicitForm`, `ElicitResult`, `ClewElicitationDeclinedException` |
| `api.error` | `ClewExceptionTranslator`, `TranslatedError`, `ProtocolError`, `ToolError`, `ClewProtocolException`, `ClewToolException` |
| `api.tool` | `ClewTool`, `ClewToolContext`, `Hint`, `ToolResult`, `ClewTask`, `TakeoverPolicy` |
| `api.prompt` | `ClewPrompt`, `ClewPromptContext`, `ClewPromptTemplate`, `ClewPromptTemplates` |
| `api.resource` | `ClewResource`, `ClewResourceTemplate`, `ClewResourceContext` |
| `api.completion` | `ClewCompletion`, `ClewCompletionContext` |
| `api.app` | `ClewApp`, `AppVisibility` |
| `api.event` (new) | `ClewEvent`, `ClewEventContext`, `ClewEventReadContext`, `ClewEventAccess`, `ClewEventPredicate`, `ClewEventSource`, `ClewEventPage`, `ClewEventOccurrence` |

`TranslatedError` and `ElicitResult` are sealed and `clew-api` is not a named module, so their permitted subtypes
must share their package (hence `ToolError` in `api.error`). Each package gets a `package-info` carrying the
"public API, semver contract" statement. Engine, autoconfigure, AOT hints, examples and guides follow. Move-only:
no behaviour changes.

### 5.2 Declaring an event

```java
@ClewEvent(name = "incident_opened", title = "Incident opened",
           description = "An incident was opened",
           input = IncidentSubscription.class,
           retention = "${incidents.events.retention:24h}")
public record IncidentOpened(String incidentId, String team, Severity severity, String summary) {}

public record IncidentSubscription(
    @Schema(description = "Only this team's incidents") String team,
    Optional<Severity> severity) {}
```

- `@ClewEvent` (`api.event`, target `TYPE`) goes on a **record**: the payload. Attributes: `name` (required),
  `title` (optional), `description` (required: the spec requires one), `input` (default `Void.class` = no
  arguments), `retention` and `pollInterval` (strings, §5.6). Text attributes resolve placeholders as clew's other
  annotations do.
- **Payload schema** = the payload record, generated as clew generates a tool's output schema: `@Schema` on
  components describes, the Java type decides required (`Optional`/`@Nullable` optional, anything else required).
- **Input schema** = the input record, generated with the rules for tool arguments. No `input` → `{"type":"object"}`
  with no properties; a poll's `arguments` must then be absent or empty.
- One input record may serve several events.
- **Finding events.** Payload records are not beans. clew scans the auto-configuration packages (the
  `@SpringBootApplication` package, as Spring Boot does for JPA entities) for records carrying `@ClewEvent`. A native
  image cannot scan at run time, so the AOT processor records the found types at build time (§6). *(My call: no
  `@ClewEventScan` in 0.4.0; add one if someone keeps events outside the app's packages.)*
- **Startup failures** (each names the type and the fix): `@ClewEvent` on a non-record; a duplicate event name; a
  name that breaks the character rule clew applies to tool names; an `input` that is not a record; a payload or input
  record clew cannot generate a schema for; an unresolvable or non-positive `retention`/`pollInterval`.

### 5.3 Contexts and SPI types (`api.event`)

```java
public interface ClewEventContext extends ClewRequestContext {}            // identity(); room to grow

public interface ClewEventReadContext extends ClewEventContext {
  int maxEvents();                     // what the source may return at most, after clew's cap
  Optional<Instant> notBefore();       // now − maxAgeMs, when the client sent maxAgeMs; lets a source seek
}

public interface ClewEventAccess<E, S> {
  boolean allows(S subscription, ClewEventContext ctx);                // once per poll; false → Forbidden
}

public interface ClewEventPredicate<E, S> {
  boolean accepts(E event, S subscription, ClewEventContext ctx);      // per event; replaces the automatic filter
}

public interface ClewEventSource<E, S, C> {
  C head(S subscription, ClewEventContext ctx);                         // "start from now"
  ClewEventPage<E, C> read(C after, S subscription, ClewEventReadContext ctx);
}

public record ClewEventOccurrence<E>(String eventId, Instant timestamp, E data) { /* of(...) factories */ }
public record ClewEventPage<E, C>(List<ClewEventOccurrence<E>> events, C next, boolean hasMore, boolean truncated) {}
```

- `S` is the event's `input` record (or `Void`, with `null` passed). The three SPIs are found **by their generic
  types** (Spring's `ResolvableType`), never by name. clew implements the contexts; users implement the SPIs.
- Each bean does one job, and each is optional:

  | Bean | Job | Without it |
  |---|---|---|
  | `ClewEventAccess` | who may subscribe | everyone who reaches the endpoint |
  | `ClewEventPredicate` | which events a subscriber gets | clew's automatic equality filter |
  | `ClewEventSource` | where the events come from | clew's store |
- `ClewEventPage` gets small factories (for example a plain page, one with more waiting, one after a gap); exact
  names are the builder's.

### 5.4 Hosted events: publishing

```java
publisher.publishEvent(new IncidentOpened("INC-42", "payments", Severity.HIGH, "DB down"));
// mirroring an upstream event, with its id and time:
publisher.publishEvent(ClewEventOccurrence.of("PD-7781", openedAt, new IncidentOpened(...)));
```

- clew registers a transactional listener on Spring's `PayloadApplicationEvent` for hosted payload types (and the
  `ClewEventOccurrence` wrapper around one). `fallbackExecution = true`: outside a transaction the event is stored at
  once.
- **Phase per store.** JDBC appends inside the caller's transaction, so the event commits or rolls back with the
  business change (an outbox for free). It does not append per event: the bridge buffers the transaction's events and
  flushes them in one batch from a single `beforeCommit` synchronization, sorted by event name. Appends lock a
  per-name counter row (§5.10); taking those locks in a fixed order, last in the transaction, means two transactions
  publishing A-then-B and B-then-A cannot deadlock. *(My call, from the builder check.)* In-memory, Redis and Kafka append `AFTER_COMMIT`: a
  rolled-back transaction never publishes. An after-commit append that fails (Redis down) is logged at ERROR with the
  event name and id: Spring cannot throw it back to the publisher. The guide says so, and says JDBC is the store that
  cannot lose an event this way.
- `eventId` defaults to a UUIDv7; `timestamp` to the publish time from clew's `Clock` (an injectable bean, for
  tests). The wrapper supplies either when the event mirrors an upstream one, so client-side dedupe works across
  re-publishes.
- The payload is written to JSON once, at publish, with the app's `JsonMapper`; stores hold JSON text. clew also reads
  it back and writes the result, as a poll will: a payload for which that fails is refused, and `publishEvent` throws.
- Publishing a payload type that has a `ClewEventSource` (§5.8), or publishing while `clew.events.enabled` is
  false: clew logs one WARN per type and drops it. *(Not an exception: an after-commit listener cannot fail the
  publisher, and a type may legitimately be published for other listeners too.)*
- **No clew-specific publish API in 0.4.0.** Spring's publisher covers the transaction phases and tests
  (`@RecordApplicationEvents`). The one thing a direct API would add is seeing an after-commit store failure; it can
  be added later without breaking anything.

### 5.5 Hosted events: serving a poll

Every `events/poll`, in order:

1. **Header.** Over HTTP, `Mcp-Name` must equal `params.name` (add `events/poll → name` to
   `HeaderValidator.NAMED_METHODS`): mismatch -32020.
2. **Lookup.** Unknown name, or a name hidden from this caller by argument-free method security (§5.7): `NotFound`
   -32023 with `data.kind = "event"`.
3. **Arguments.** Validated against `inputSchema` and read into the input record with the app's `JsonMapper`; failure
   -32602 with the validation message, as for tools. Unlike a tool's, an event's `inputSchema` is closed
   (`additionalProperties: false`): an unknown or misspelled argument is refused, since ignoring it would widen the
   subscription without telling the client.
4. **Access.** The event's `ClewEventAccess.allows`, if there is an access bean, through its Spring proxy (§5.7).
   `false` or `AccessDeniedException`: `Forbidden` -32024, no data.
5. **Cursor.** Null: the store's head; the result has no events, the sealed head cursor, `truncated: false`,
   `hasMore: false`. Otherwise open it (§5.9). A cursor that does not open: start at the head with
   `truncated: true`, no events.
6. **Read.** From the store, after the cursor's position and not before `now − maxAgeMs` (when sent). The store
   seeks to the time floor itself, so older events are never read and never reach a filter. If the floor or the
   store's retention moved past the cursor, `truncated: true`.
7. **Filter** each stored event: read it back into the payload record (one that no longer reads, because the record
   changed since it was stored, is skipped, and the cursor moves past it; a poll logs one WARN for the first and one with
   the count). clew uses the mapper's own settings and does not detect older versions of a record: the guide says to
   make compatible changes only, or to give the event a new name. Then the
   predicate's `accepts`, or the automatic filter when there is no predicate.
8. **Stop** at `maxEvents` matches, at the end of the log, or at the scan limit (`clew.events.scan-limit`, default
   10 000 stored events per poll). The next cursor is the position of the last event **read** (matched or not), so a
   narrow filter never re-reads or stalls. `hasMore` is true when the read stopped before the end of the log.
9. **Result.** `events` (each `{eventId, name, timestamp, data}`, `data` written with the app's `JsonMapper`),
   the sealed `cursor`, `truncated`, `hasMore`, `nextPollMs` (§5.6).

`maxEvents`: default `clew.events.default-max-events` (100), capped at `clew.events.max-events` (1 000); a larger
request is capped silently (the spec's `maxEvents` is a cap). *(My call, from the TypeScript SDK's numbers.)*

**Automatic filter.** With no predicate bean, each input component filters on the payload component of the **same
name and type** (`Optional<T>` input matches a `T` payload; primitive and boxed match). A required component always
filters; an optional one filters only when sent. Matching is `Objects.equals`. Startup fails, naming both records,
when an input component has no payload component of that name and type, or its type is not one equality is safe for:
`String`, `boolean`, integral types, enums, `UUID` *(my call: `BigDecimal`'s scale-sensitive `equals` and records
with arrays are the traps this list keeps out)*. With a predicate bean, clew does no automatic filtering and these
checks do not apply: the predicate defines what the input means.

**Predicate rules.** At most one `ClewEventPredicate<E, S>` per payload type; its `S` must be the event's `input`
(`Void` for none); a predicate for a type with no `@ClewEvent`, or for an app-managed event, fails startup. One
predicate bean may serve several events when they share both types. `accepts` runs per event per poll: the guide
says keep it in memory and fast (look the caller's access up once, not per event).

### 5.6 Retention and poll interval

- `clew.events.retention` (default `1h`) is the global fallback; `@ClewEvent(retention = "…")` overrides it per
  event with a duration or a placeholder resolved through Spring's `Environment` and parsed as a Boot duration.
  Empty = global. `clew-api` stays Spring-free: it is a string.
- `clew.events.poll-interval` (default `30s`) and `@ClewEvent(pollInterval = "…")` the same way; it is the
  `nextPollMs` of every poll result for that event.
- **Startup fails** when a hosted event's retention is less than twice its poll interval: a client polling on time
  would see gaps.
- `retention` on an app-managed event fails startup (clew does not store it, so the value would do nothing);
  `pollInterval` applies to both kinds.
- Trimming: each store removes events older than their retention on `clew.events.trim-interval` (default `1m`);
  Kafka leaves it to the topic (§5.10). Trims are idempotent, so every node may run them.

### 5.7 Access

```java
@Component
class IncidentOpenedAccess implements ClewEventAccess<IncidentOpened, IncidentSubscription> {
  @Override
  @PreAuthorize("hasRole('ONCALL') and @teams.isMember(authentication, #subscription.team())")
  public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) { return true; }
}

@Component
class OrderShippedAccess implements ClewEventAccess<OrderShipped, OrderSubscription> {
  @Override   // plain code, no Spring Security
  public boolean allows(OrderSubscription sub, ClewEventContext ctx) {
    return customers.ownedBy(ctx.identity()).contains(sub.customerId());
  }
}
```

- **`ClewEventAccess<E, S>`** is optional and works with every kind of event: automatic filter, predicate or source.
  At most one per payload type; `S` must be the event's `input` (`Void` for none); one for a type with no
  `@ClewEvent`, or two for one type, fail startup. *(James chose a separate access bean over `allows` on the
  predicate and source, after the builder check showed an auto-filtered event otherwise had no access control.)*
- **`allows`** runs once per poll, after the arguments are read, before the cursor is opened. `false` → -32024. It
  is a normal bean method, so Spring Security's proxy enforces annotations on it, with the arguments. The
  `return true` body is honest when the annotation does all the work.
- **Lists and hiding** reuse `MethodSecurityHandlerAccess`: the `allows` method of an event's access bean is the
  handler method for its gate. An argument-free check (`@Secured`, JSR-250, a `@PreAuthorize` that reads no
  argument) that refuses hides the event from `events/list` and makes a poll of it `NotFound`, exactly as a hidden
  tool looks unknown. A check that reads the arguments is left to the proxy at poll time. `AdvisorCoverage` applies:
  an annotated `allows` on a bean with no method-security proxy fails startup. An access bean with only code (no
  annotation) cannot hide the event from lists, since its code needs the arguments: the event is listed and a poll
  gets -32024.
- **Per-event visibility** ("only incidents for teams you can see") needs a predicate: `accepts` returns `false` to
  skip one event, never throwing, because only there are the caller and the event both known.
- An event with no access bean is visible to every caller who reaches the endpoint. The guide does **not** suggest
  guarding events with a `SecurityFilterChain` rule on the `Mcp-Name` header: clew decodes `=?base64?...?=` before
  comparing, so a rule on the raw header fails open (the builder check found this), and it does nothing on stdio.
- **Error codes.** `events/*` answers -32024 for a denial, whether the access bean, a predicate or a source throws it;
  tools, prompts and resources keep -32001. clew's own translator for Spring Security's `AccessDeniedException` carries
  an internal marker, and event polls answer -32024 for what it would translate; an app's own
  `ClewExceptionTranslator<AccessDeniedException>` still wins.
- **As the caller.** The access bean, the predicate and the source run with the caller in `SecurityContextHolder`, on
  stdio too, as a tool does.

### 5.8 App-managed events: `ClewEventSource`

```java
@Component
class OrderShippedSource implements ClewEventSource<OrderShipped, OrderSubscription, Long> {
  @Override
  public Long head(OrderSubscription sub, ClewEventContext ctx) { return outbox.latestSequence(); }

  @Override
  public ClewEventPage<OrderShipped, Long> read(
      Long after, OrderSubscription sub, ClewEventReadContext ctx) {
    // The customer's last row before the first one at or after notBefore; 0 if there is none.
    long floor =
        ctx.notBefore().map(time -> outbox.lastBefore(time, sub.customerId())).orElse(0L);
    long start = Math.max(after, floor);
    List<OutboxRow> rows = outbox.after(start, sub.customerId(), ctx.maxEvents() + 1);
    boolean more = rows.size() > ctx.maxEvents();
    List<OutboxRow> page = more ? rows.subList(0, ctx.maxEvents()) : rows;
    var events = page.stream().map(OutboxRow::toOccurrence).toList();
    long next = page.isEmpty() ? start : page.getLast().sequence();
    if (start > after) { // rows the client had not read were skipped
      return new ClewEventPage<>(events, next, more, true);
    }
    return more ? ClewEventPage.more(events, next) : ClewEventPage.of(events, next);
  }
}
```

- A source bean for a payload type makes the event app-managed: clew stores nothing for it. Same records, same
  `@ClewEvent`. At most one source per payload type; a type with both a source and a predicate fails startup (the
  source filters in its own query); `S` must match `input`.
- `C` is the cursor type. clew writes it to JSON with the app's `JsonMapper` and seals it (§5.9), and reads it back
  into `C`. `C` must be a concrete type the mapper can round-trip; a raw, wildcard or type-variable `C` fails
  startup.
- Poll order is §5.5 with the source in place of steps 5–8: null cursor → `head`; otherwise `read`. clew still
  runs the access bean, caps `maxEvents`, drops any returned occurrence older than `notBefore` (setting `truncated`), and
  takes `hasMore` and `truncated` from the page. More than `maxEvents` events, a null `next`, or an occurrence with no
  id is a source bug: -32603, logged with the source's class. An exception from the source goes through clew's
  exception translators, as a handler's does.
- The guide warns about the **commit-order trap**: a position assigned before commit (an auto-increment id, an
  `updated_at`) can commit out of order, and a poller already past it never sees it. Read from an outbox written in
  commit order, a Kafka topic, CDC or an upstream change feed.

### 5.9 Cursors

- Sealed like `requestState` (AES-256-GCM, `clew.encryption.*` keys, previous keys honoured), with a distinct purpose in
  the authenticated data so a cursor and a `requestState` token can never stand in for each other.
- The sealed content: the position (a store position, or the source's `C` as JSON), plus a binding: a SHA-256
  digest of the event name, the canonical JSON of the arguments, and the caller's issuer and subject. A cursor opens
  only for the same event, arguments and caller, and large arguments never make it too long to open.
- Cursors carry no expiry: the store's retention decides how old a position may be.
- Any cursor that does not open (tampered, another subscription's, a key no longer configured, from a store since
  replaced) is treated the same way, with no oracle: start at the head with `truncated: true`, logged at DEBUG.
- With no `clew.encryption.active-key`, the key is per process: a restart turns every cursor into a gap. A durable event
  store without a configured key logs a startup WARN, and the banner and the guide say so.

### 5.10 The `EventStore` SPI and the four stores

A clew-internal SPI in `clew-engine` (`event` package), like `TaskStore`. Positions are strings each store encodes
itself, starting with its own name (`jdbc:41`), so a position of a store since replaced is always a gap.

**Two times.** Each stored event has its **occurrence timestamp** (what the client sees; the app may supply an older
one when mirroring an upstream event) and its **append time** (when the store took it, never decreasing within an
event name: the in-memory and JDBC stores take `max(previous, now)`). The `maxAgeMs` floor, retention and trimming
all use the **append time**, so every store can seek and trim by it (Redis entry ids and Kafka record timestamps
already are one; Kafka topics use `LogAppendTime`, so the broker stamps it). A mirrored event appended now is new to every client,
so a floor never hides it. *(My call, from the builder check: occurrence timestamps need not increase with
position, so they cannot drive a seek.)*

Contract (signatures are the builder's):

- `append(events)`: one batch, of one or several names. Positions of one event name increase in **commit order**.
- `head(name)` → the position after the newest event (a valid "start from now").
- `read(name, afterPosition, notBefore, limit)` → up to `limit` events, each with its position, in position order,
  starting at the later of `afterPosition` and the first event at or after `notBefore`; plus `truncated` when the
  start moved past `afterPosition` (retention or floor) and whether the log ended.
- `trim(name, olderThan)`.

| Store (module) | Position | Commit order | Time floor | Retention |
|---|---|---|---|---|
| In-memory (engine; default) | counter | appends are serialized | binary search on append times | trim, plus a per-event cap `clew.events.memory.capacity` (10 000) evicting the oldest |
| JDBC (`clew-event-jdbc`) | `bigint` from a per-name counter row | the append updates the name's counter row in the caller's transaction; the row lock serializes appends of one event name until commit, so position order is commit order | `WHERE name = ? AND position > ? AND appended_at >= ?` on an index | scheduled `DELETE`; positions have no gaps, so a hole after a reader's position means `truncated` |
| Redis (`clew-event-redis`) | stream entry id | `XADD` is atomic, after commit | `XRANGE` from `<floorMillis>-0` | the scheduled trim only; `truncated` comes from the stream's `max-deleted-entry-id` |
| Kafka (`clew-event-kafka`) | offset | one partition per event topic | `offsetsForTimes` | the topic's `retention.ms` |

- **Selection** mirrors tasks: a store module on the classpath is used, `clew.events.store`
  (`memory`/`jdbc`/`redis`/`kafka`) chooses between several, and an app's own `EventStore` bean wins.
- **JDBC.** Reference SQL scripts for the supported databases, shipped like the task store's; users own the schema.
  It uses the app's `DataSource` so the append joins the caller's transaction.
- **Redis.** One stream per event name under a key prefix (`clew.events.redis.key-prefix`). Redis 7.0 or later, which has
  `max-deleted-entry-id`.
- **Kafka.** One topic per event name, `clew.events.kafka.topic-prefix` + name; users create the topics (as they
  own the JDBC schema). Startup fails if a topic is missing or has more than one partition *(my call: one partition
  keeps position order total; multi-partition reads, with a partition → offset map as the position, are later)*, and
  warns if its `retention.ms` is shorter than the event's retention. It also fails without
  `message.timestamp.type=LogAppendTime` or with a compacted topic. Reads use a small pool of consumers with
  `assign` + `seek`, never consumer groups. The store makes its own clients from `spring.kafka.*`; the app's
  `KafkaTemplate` and factories are not used.
- **In-memory on several nodes** is per node and lost on restart; the banner says "in-memory (per node)".

### 5.11 `events/list`, discovery, configuration, banner

- `events/list`: every event visible to the caller (§5.7), one page, no `nextCursor`. Descriptor: `name`, `title`
  (when set), `description`, `delivery: ["poll"]`, `inputSchema`, `payloadSchema`.
- Methods `events/list` and `events/poll` are registered, and the discover entry `{}` added, only when
  `clew.events.enabled=true` **and** at least one event exists. While disabled, clew does not look for events. The scan
  itself is cheap, 1.3 to 1.6 ms in the example; the rest of events (beans, catalog, schemas) costs more. Publishing one logs a WARN (§5.4).
- Properties (`clew.events.*`, nested records in `ClewProperties` with `@DefaultValue`, plus metadata):
  `enabled` (false), `store`, `retention` (1h), `poll-interval` (30s), `default-max-events` (100), `max-events`
  (1000), `scan-limit` (10000), `trim-interval` (1m), `memory.capacity` (10000), and each store module's own
  (`jdbc.table-prefix`, `redis.key-prefix`, `kafka.topic-prefix`).
- Banner: an Events row with the event count, store, and "beta"; the per-node and ephemeral-key warnings when they
  apply.
- OpenTelemetry: `events/list` and `events/poll` observations as for other methods, with the event name, and the
  served and skipped-unreadable counts as attributes of the poll's observation. No meters: clew has none today, and
  0.4.0 does not add a `MeterRegistry` dependency. *(My call, from the builder check.)*

### 5.12 Marking it beta

- **`@ClewBeta`** (new, in `org.jwcarman.clew.api`; `@Documented`, runtime retention, targets types, packages,
  methods and annotation types) marks every `api.event` type and the package itself, so the Javadoc shows it. Its
  own Javadoc says what beta means: it may change between minor releases, and it implements a pinned spec commit.
  *(James chose a clew annotation over apiguardian's `@API(status = EXPERIMENTAL)`: no new dependency.)* Java has no
  compile-time opt-in, so the property below is the real gate.
- **Runtime:** `clew.events.enabled` defaults to `false`; its metadata description starts "Beta:".
- **Startup:** the banner's Events row says "beta" and names the pinned spec commit.
- **Docs:** the guide's beta admonition and the CHANGELOG entry (§7).
- The wire carries nothing: the spec defines no beta flag, and the discover entry is the spec's own `{}`.

## 6. Native images

- The AOT processor finds `@ClewEvent` records at build time and records them; reflection hints for payload and
  input records (both mappers' needs), for source cursor types, and for the predicate and source beans' generic
  signatures.
- Store modules carry their own hints, like the task stores (JDBC scripts as resources).
- Kafka's client has a history of native-image trouble. Verify on hodor; if it breaks, the third-party rule applies:
  a working example, docs and an upstream report, no workaround in clew.

## 7. Showcase, examples, docs

- `examples/events`: hosted `incident_opened` with an input record and the automatic filter, a predicate with
  an access bean with `@PreAuthorize` on `allows`, and an app-managed `order_shipped` from an outbox table through a source. In-memory
  store by default; a profile per durable store.
- Guide `docs/guides/events.md`: a **beta** admonition naming the pinned commit and "may change between minor
  releases"; publishing, filtering, access, sources (with the commit-order warning), stores, cursors and keys,
  retention, limits. Reference properties. `llms.txt` and `mkdocs.yml` updated.
- `CHANGELOG.md` `[Unreleased]`: Events under Added (beta, pinned commit); the package moves under Breaking changes.

## 8. Testing

- House rules: no mocks, Awaitility never sleeps, snake_case names with `@Nested`.
- `clew-event-tck`: every store passes it: commit order under concurrent appends (the JDBC lock case
  explicitly), seek by time, retention gaps, `head`, trimming, restart survival for durable stores.
- `clew-event-multinode` (or the task multinode module extended): publish on one node, poll on another with the
  cursor, shared encryption key, for JDBC, Redis and Kafka (Testcontainers).
- Engine tests for every step of §5.5 and §5.8, every startup failure in §5, and cursor binding.
- **Conformance:** the released conformance suite has no Events scenarios (conformance#521 is open). Until it
  ships, integration tests validate every `events/*` response against the pinned spec's `schema/beta/schema.json`.
  Adding the scenarios when they ship is a follow-up.
- Native acceptance on hodor with the example, every store.

## 9. Later

### 9.1 Push and webhook: does this design extend?

0.4.0 is poll-only, but its API must not need reshaping when push and webhook arrive. Checked against the spec:

**Push (`events/stream`).** One long-lived request per subscription: `notifications/events/active` first, then an
`event` notification per occurrence (each with its cursor), a `heartbeat` carrying the checked-up-to cursor when
quiet, `terminated` when access is revoked.
- *Declarations, access, predicate, source:* unchanged. `allows` runs when the stream opens (and again on each heartbeat,
  so revoked access ends the stream with `terminated`/`Forbidden`); `accepts` runs per event; a source is driven by
  a clew loop calling `read` every poll interval (the SEP's "poll-driven push").
- *Cursor rule:* "the next cursor is the last event **read**" is exactly what a heartbeat cursor needs.
- *Store SPI:* hosted push needs to learn of appends on any node. That is an **added** SPI capability, a default
  method (wait for events after a position, with a timeout) whose default re-reads on an interval: Redis `XREAD
  BLOCK` and a Kafka consumer poll do it natively, in-memory signals in-process, JDBC re-reads (Postgres
  `LISTEN/NOTIFY` later). Nothing in 0.4.0's contract changes.
- *Transport:* clew already streams SSE. Two things clew does today would collide and must change then: the HTTP
  `clew.http.request-timeout` (5 min) must exempt `events/stream` (the spec says SDKs MUST exempt it from request
  caps), and on stdio the spec cancels a stream with `notifications/cancelled`, which clew deliberately ignores
  (cancel is tasks-only). Push on stdio therefore needs that rule revisited for `events/stream` alone. Both are push
  design decisions, not 0.4.0 ones.

**Webhook (`events/subscribe`, `events/unsubscribe`).** The server holds subscriptions (principal, URL, name,
arguments, secret, TTL) and POSTs signed deliveries (Standard Webhooks HMAC), with retries, suspension and refresh.
- *Declarations, access, predicate, source:* unchanged, with one constraint 0.4.0 must already honour: **`allows` and
  `accepts` must work with no live request**, because deliveries run on a worker as the subscriber. clew already does
  this for tasks (a task runs as its creator, with the caller rebuilt for Spring Security, see `Callers`), so the
  contexts are built the same way. 0.4.0's contexts carry only `identity()`, so nothing request-bound leaks into the
  SPI.
- *New state:* a subscription store (shared across nodes, like `TaskStore`, with leases deciding which node delivers
  each subscription) and the delivery machinery. That is most of the work, and why it waits for Stable.
- *Cursor binding* already includes the principal, matching the spec's subscription key.
- *Security:* callback URLs need SSRF protection and verification; webhooks require an authenticated principal.

**Conclusion:** the 0.4.0 declarations, contexts and SPIs carry over unchanged; push adds a default method to the
internal store SPI; webhook adds new internal machinery. The `delivery` array in `events/list` becomes computed from
configuration.

### 9.2 Other later work

- Push (`events/stream`) and webhook delivery, as above.
- `list_changed` once clew has `subscriptions/listen`.
- `Mcp-Param-*` headers for event arguments.
- Multi-partition Kafka topics; `@ClewEventScan`; a clew-specific publish API if someone needs to see after-commit
  failures; a `transform` hook.
- Event types without replay, and subscription lifecycle hooks.

## 10. Left to the builder

- Exact method signatures of `EventStore`, `ClewEventPage` factories, `ClewEventOccurrence` factories.
- Table and column names in the JDBC scripts; which databases get scripts (at least those the task store ships).
- How skipped-unreadable WARNs are rate-limited.
- The span and counter names, following clew's existing observability conventions.
- Where the AOT processor and scanning code live in autoconfigure.
