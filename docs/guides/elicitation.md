# Elicitation

A handler can ask the user a question in the middle of a call. `ctx.elicit(...)` turns a record
into a form the client shows, and returns what the user answered. It is available in tools, prompts
and resources, whose contexts have `elicit`; the other handlers' contexts do not (see
[handler contexts](getting-started.md#handler-contexts)).

```java
import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;

public record Confirm(
    @Schema(title = "Confirm", description = "Whether to book it") boolean book) {}

@ClewTool(description = "Books a hotel in a city")
public String bookHotel(
    @Schema(description = "The city to book in") String city, ClewToolContext ctx) {
  Quote quote = ctx.step("quote", Quote.class, () -> pricing.quote(city));
  Confirm answer =
      ctx.elicit("confirm", "Book at " + quote.price() + "?", Confirm.class).orElseThrow();
  if (!answer.book()) { // the user sent the form, with "no" in it
    return "Not booked";
  }
  return ctx.stepWithKey("book", String.class, key -> bookings.book(quote, key.value()));
}
```

`elicit(name, message, type)` returns an `ElicitResult<T>`, a sealed interface of `Accepted`,
`Declined` and `Cancelled`. Handle it with a switch, `accepted()` (an `Optional`), or
`orElseThrow()`, which returns the accepted value or throws `ClewElicitationDeclinedException`. In
a tool that exception is a tool error the model sees, with the code `ELICITATION_DECLINED` or
`ELICITATION_CANCELLED`, so a user's refusal ends the call with an error that says so. In a prompt
or a resource it becomes an internal error for the client, logged at DEBUG, since a user's decline
is not a server fault.

`orElseThrow()` covers a user who declines or cancels the form, not one who sends it with "no" in it:
check the answer's own fields, as `answer.book()` does here, before you act on it.

A client that has not declared the elicitation capability gets JSON-RPC error -32021 when an
elicit must reach it (HTTP 400, unless the response has already switched to SSE). An elicit whose
answer is already recorded needs no capability.

## How a call replays

A handler that asks runs from the top on every round of its request: once when it first asks, and
again each time the client answers. Each `step` and `elicit` it reaches, in order, is a journaled
call. A call already recorded returns its recorded value and runs nothing. A step not yet recorded
runs its work and is recorded. An elicit with no answer yet stops the round, and the client is
asked: it gets an `InputRequiredResult` carrying an opaque, sealed `requestState` token, and
retries with the token and its `inputResponses`.

The rules:

1. **Be deterministic between journaled calls.** Wrap anything nondeterministic (clock reads,
   random IDs, external lookups) in a step.
2. **A step can run more than once** if a crash lands mid-step, before its result is recorded. Use
   `ctx.stepWithKey(name, type, key -> ...)` for side effects, and pass `key.value()`
   (`executionId/position/name`) downstream as an idempotency key.
3. **A step's result must be JSON-serializable.** The application's `JsonMapper` writes it into the
   journal and reads it back, and every round, the first included, gets the copy read back, with
   its numbers exact. For a generic result pass Specular's `TypeRef`: `ctx.step("orders",
   new TypeRef<List<Order>>() {}, () -> ...)`, or `TypeRef.listOf(TypeRef.of(Order.class))`.
4. **If a step's work throws**, nothing is recorded and the exception propagates; the next round
   runs it again. Catching a step's failure and then making another journaled call diverges on
   the next round (retrying the same step is fine). Fall back inside the step's work.
5. **Each elicit in an execution needs a distinct name.** In a loop, build one from the index
   (`"item-" + i`). A step or elicit name must match `[A-Za-z0-9_.-]{1,64}`, or the call throws
   `IllegalArgumentException`.

A round that reaches a different call from the one recorded at its position, or that returns before
every recorded call, has diverged: the request fails with invalid params (-32602). An elicit is
identified by its name, its message and its record's form, enum titles from `@Schema(title)`
included, so retitling a constant makes a request or task that recorded that elicit diverge.

The `requestState` token is bound to the request's method, target, arguments and caller, and is
valid for `clew.replay.token-ttl` (10 minutes). It is reusable within that time and not
single-use: a client that sends it again replays the execution again, and a step not yet recorded
in it runs again, so the stable `StepKey` is the protection. Exactly-once side effects without
downstream idempotency keys need a [task](tasks.md). The journal is capped by
`clew.replay.max-journal-size`.

### On the wire: `requestState`

An MCP client does this for you, and a tool never handles the token; it helps when you test a tool
or write a client. Outside a [task](tasks.md), clew keeps nothing on the server between the two
requests, and has no session: the answers and step results so far travel in `requestState`. This is
the `book_hotel` tool from the top of this page, called over HTTP.

**Step 1.** The client calls the tool, and declares that it can show a form:

```http
POST /mcp HTTP/1.1
Content-Type: application/json
Accept: application/json, text/event-stream
MCP-Protocol-Version: 2026-07-28
Mcp-Method: tools/call
Mcp-Name: book_hotel

{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "tools/call",
  "params": {
    "name": "book_hotel",
    "arguments": {"city": "Cleveland"},
    "_meta": {
      "io.modelcontextprotocol/protocolVersion": "2026-07-28",
      "io.modelcontextprotocol/clientCapabilities": {"elicitation": {"form": {}}}
    }
  }
}
```

**Step 2.** The tool reaches `ctx.elicit("confirm", ...)`, so clew answers with the question and the token
(shortened here):

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "resultType": "input_required",
    "inputRequests": {
      "confirm": {
        "method": "elicitation/create",
        "params": {
          "message": "Book at 120?",
          "requestedSchema": {
            "type": "object",
            "properties": {
              "book": {
                "type": "boolean",
                "title": "Confirm",
                "description": "Whether to book it"
              }
            },
            "required": ["book"]
          }
        }
      }
    },
    "requestState": "Adhk8541TiPjP1ohUwGG..."
  }
}
```

**Step 3.** The client sends the same call again, with the same headers, the token unchanged and the user's
answer under the elicit's name:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/call",
  "params": {
    "name": "book_hotel",
    "arguments": {"city": "Cleveland"},
    "requestState": "Adhk8541TiPjP1ohUwGG...",
    "inputResponses": {
      "confirm": {"action": "accept", "content": {"book": true}}
    },
    "_meta": {
      "io.modelcontextprotocol/protocolVersion": "2026-07-28",
      "io.modelcontextprotocol/clientCapabilities": {"elicitation": {"form": {}}}
    }
  }
}
```

**Step 4.** The tool runs again from the top: the recorded quote and the answer are replayed, and it books:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "result": {
    "resultType": "complete",
    "content": [{"type": "text", "text": "Booked q-Cleveland"}]
  }
}
```

A user who declines or cancels is `{"action": "decline"}` or `{"action": "cancel"}`, without
`content`. Clew's results also carry a `_meta` with the server's name and version, left out here.

## The encryption key

`clew.encryption.active-key` is the key that seals what clew hands to clients: `requestState`
tokens and, with events on, the cursors of `events/poll` and `events/stream`. It is a secret: whoever has it can read
those tokens and forge them. Keep it in a secret manager or an environment variable
(`CLEW_ENCRYPTION_ACTIVEKEY`), never in version control. It is standard base64 of exactly 32 bytes;
make one with `openssl rand -base64 32`.

With no key configured, an ephemeral one is generated at startup, so requests waiting for input and
event cursors do not survive a restart or work across nodes, and a tool, prompt or resource that
takes its context (see [the handler contexts](getting-started.md#handler-contexts)) logs a warning.
Configure a key for more than one node; every node needs the same one.

**Rotating it.** `clew.encryption.previous-keys` holds keys that open tokens but seal none. Over
several servers a rotation takes two rollouts, so that no server meets a token it cannot open:

1. add the new key to `previous-keys` on every server;
2. make the new key active on every server, and move the old one to `previous-keys`.

Then keep the old key for a while, counted from when every server has the new active key: for one
`clew.replay.token-ttl`, or for the longest event retention if that is longer. With events from an
application's own source, keep it for as long as a client may go between polls. If it is removed too
early, a paused tool call cannot be resumed, and an event cursor starts again from now, truncated.

When you remove a key from an indexed list, renumber the rest: a gap in the indexes fails startup.
As environment variables, write `CLEW_ENCRYPTION_PREVIOUSKEYS_0`, `_1` and so on. With
`PREVIOUS_KEYS` instead, Spring Boot does not notice a gap and ignores every key after it.

A very busy deployment rotates before a key has sealed about 4 billion tokens, the safe limit of
AES-GCM with random nonces. The limit is per key, so count every server that shares it; every
`events/poll` seals a cursor, and so does every event and heartbeat of a stream.

**After a leak,** put a new key in place and remove the old one at once, and do not roll it out
slowly: a server accepts the old key until it restarts without it. Do not move the old key to
`previous-keys`: whoever has it could go on forging tokens. Requests waiting for input fail, and at
its next poll or stream a client's event cursor starts again from now, truncated, so it misses the events in
between.

**Supplying it as a bean.** An `EncryptionKeys` bean replaces clew's, and then neither property is
read. Use one when the key comes from somewhere properties do not reach, such as a key service that
unlocks it at startup (`KeyService` stands for your own client):

```java
@Bean
EncryptionKeys encryptionKeys(KeyService keyService, @Value("${app.wrapped-key}") String wrapped) {
  byte[] key = keyService.decrypt(Base64.getDecoder().decode(wrapped));
  return EncryptionKeys.of(Base64.getEncoder().encodeToString(key), List.of());
}
```

The list holds the previous keys. The class is in an internal package,
`org.jwcarman.clew.engine.encryption`; its Javadoc says what you may rely on.

## The form

The type is a record. Its components are strings, URIs, dates (`LocalDate`, `OffsetDateTime`,
`ZonedDateTime`, `Instant`), booleans, numbers, enums, lists or sets of an enum or of strings, or
an `Optional` of those. Every non-`Optional` component is required. `Optional`, `OptionalInt`,
`OptionalLong`, `OptionalDouble` and `@Nullable` components are not. A component the application's
`JsonMapper` ignores when it reads (`@JsonIgnore`, say) is never asked for, so it must be optional.
The mapper must build the record through its canonical constructor.

The same annotations as a tool's schemas shape the form. `@Schema` on a component gives its
`title`, `description` and `defaultValue`, and `@Size`, `@Min`, `@Max` and `@Email` give
`minLength`, `maxLength`, `minimum`, `maximum`, `format` and the rest. `@Schema` text resolves
`${...}` placeholders as tool descriptions do. A record that is only elicited is not read by a
model, so its components need no description; one that is also a tool argument does.

```java
public enum Meal {
  @Schema(title = "Vegetarian") VEGETARIAN,
  @Schema(title = "Gluten free") GLUTEN_FREE,
  @Schema(title = "Anything") ANY
}

public record Trip(
    @Schema(title = "City") String city,
    @Schema(title = "Travellers", description = "Up to nine") @Min(1) @Max(9) int count,
    @Schema(title = "Meal") Meal meal,
    @Schema(title = "Extras") List<String> extras) {}
```

An enum component offers its constants as choices, each titled by the Swagger `@Schema(title)` on
the constant, or by its name when it has none.

### Choices and defaults known at run time

Pass a customizer to the four-argument `elicit`. It receives an `ElicitForm`, called on each
round that asks or takes the answer, so its choices and defaults may differ between rounds of one
request. Like the three-argument one, it returns an `ElicitResult<Trip>`, and `orElseThrow()` gives
the `Trip`:

```java
Trip trip =
    ctx.elicit("trip", "Plan your trip", Trip.class, form -> form
            .choose("city", cities, City::code, City::name)
            .choose("extras", List.of("bag", "meal"), extra -> extra)
            .defaultValue("count", 3))
        .orElseThrow();
```

- `choose(component, items, value, title)` offers `items` as the choices of a `String` or enum
  component (the user picks one), or of a `List` or `Set` of strings or of an enum (any number).
  `value` is what the answer carries and the record receives; `title` is the text the form shows.
  `choose(component, items, value)` titles each choice by its value. On an enum it offers a subset
  of the constants. A `List` or `Set` of strings can be asked for only with choices.
- `defaultValue(component, value)` sets the default, overriding a static `@Schema(defaultValue)`.
  It must fit the component's type and bounds, and be one of the choices if there are any.

An answer is checked against the choices of the round that receives it, not the round that asked.
An answer outside them is rejected like any other invalid answer. Once recorded, an answer stands:
a later round replays it without calling the customizer, so the choices may change, or run out,
after the user has answered. A component the record
does not have, choices on another kind of component, no choices or repeated values, or a default
that does not fit fail with an `IllegalArgumentException` naming the record and the component.
Values and defaults are written with the application's `JsonMapper`. Each form costs one schema
compile in the round that asks or takes the answer, so choices built from per-call data are
compiled on each of those rounds.

### What the form can show

The form carries only the vocabulary the MCP elicitation form allows. A `pattern`, an exclusive
bound (`@Positive`) or an example is not shown, but the answer is also validated against the full
schema a tool parameter of the type would get, so they are still enforced. A constraint that schema
can't enforce, such as `@Past`, makes `elicit` fail. A `URI` component is
`format: uri` (the answer must be absolute), where a tool argument is `uri-reference`.
