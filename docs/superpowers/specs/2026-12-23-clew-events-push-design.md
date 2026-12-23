# clew Events: push delivery design

Status: draft, its four decisions made 2026-12-23 · Date: 2026-12-23 · Author: James Carman · Target: 0.7.0 (beta, opt-in) ·
Builds on: [the Events design](2026-12-22-clew-events-design.md), section 9.1 ·
Spec: `modelcontextprotocol/ext-events@537c03d` (`specification/beta/events/events.mdx`)

## 1. Intent and why

Since 0.4.0 a client polls for events, by default every 30 seconds. With push, a client opens one long request per
subscription (`events/stream`) and gets each event about a second after it is published, or sooner.

Clew does the polling for the client: it reads the store, keeps the stream's position, filters, and writes to the open
response. The spec calls this "poll-driven push". Every store works as it is, and an application changes nothing: the
same `@ClewEvent` records, access beans and predicates serve both modes.

**Success:** with events on, a client opens a stream, sees an event within about a second, loses its connection, opens
a new stream on another node with its last cursor, and has missed nothing. A thousand quiet streams cost the store no
more than one.

## 2. Goals, non-goals, anti-goals

**Goals**

- `events/stream` over Streamable HTTP and stdio, for the events clew stores, on all five stores.
- Resume by cursor, with the cursors `events/poll` already issues: a client may switch between the modes.
- Store load that depends on the number of event types and nodes, not on the number of streams.
- Clean ends: client gone, access revoked, server stopping, lifetime reached, token expired.

**Non-goals**

- Webhooks. They need stored subscriptions, retries and signing, and wait for the extension to be Stable.
- Push for events served by a `ClewEventSource` (section 8, decision 1).
- A signal from JDBC or Kafka, such as PostgreSQL `LISTEN` (section 7).
- `subscriptions/listen`, and pushing anything but events.

**Anti-goals**

- A change to any type an application writes against, or a new method that an `EventStore` must implement. Optional
  methods, with a default, are fine (5.2).
- State shared between nodes. A stream lives and dies with its request.
- An in-memory queue per client. A slow client reads from the store at its own speed.

## 3. Approaches considered

| Approach | For | Against |
|---|---|---|
| **A. Every stream reads the store on a timer** | Simplest | Store reads grow with streams: 5,000 streams are 5,000 reads a second |
| **B. A timer per node asks for the head and wakes the streams, which read for themselves** | Idle streams cost nothing | One event still makes every stream read the store at once |
| **C. One check per node for all event types, then one shared read of each type that changed** (recommended) | Store load does not depend on streams, busy or idle, and hardly on event types | A stream has to join the shared batches at the right place (5.3) |
| **D. Native signals from each store** | Lowest delay | An implementation for each store, and signals that can be lost |

C is B plus sharing. D is added to C for Redis and NATS (5.2): a signal only makes a read come sooner, so C still
delivers when one is lost.

## 4. What the client sees

```
→ events/stream {name, arguments, cursor, maxAgeMs, heartbeatMs}
← notifications/events/active     {cursor, truncated, heartbeatMs}
← notifications/events/event      {eventId, name, timestamp, data, cursor}   one per match
← notifications/events/heartbeat  {cursor}                                   after heartbeatMs of silence
← notifications/events/error      {error}                                    a failure clew will retry
← notifications/events/terminated {error}                                    access revoked
← result {resultType: "complete"}                                            when clew ends the stream
```

- Every notification and the result carry the request's id in `_meta["io.modelcontextprotocol/subscriptionId"]`.
- Everything `events/poll` checks is checked the same way before `active`: a hidden or unknown event, the arguments, the
  access bean. A failure is a plain JSON-RPC error and no stream opens.
- `cursor: null` starts from now. A cursor that does not open starts from now with `truncated: true`, as for a poll.
- `active` carries the position the stream starts from. If the first read finds that events were lost, `active` says
  `truncated: true`; if that happens later, a second `active` says so on the same stream.
  - A store does not report the position just before the first event it still has. So a truncated `active` that is
    followed by events carries the old position, sealed again. A client that reconnects with it before the first event is
    told of the gap again, and still misses nothing.
- A heartbeat's cursor is the last position **read**, so it moves past events that did not match.
- `events/list` says `"delivery": ["poll", "push"]` for events clew stores, and `["poll"]` for a source's.

## 5. Design

### 5.1 Parts

| Part | Module | Does |
|---|---|---|
| `EventWatch` | engine | one per node: asks the store for all heads and finds the event types that changed |
| `EventTail` | engine | one per event type with an open stream: reads what is new and shares it as a batch |
| `EventStream` | engine | one per request: position, filter, heartbeat, access, writing |
| `EventStreams` | engine | opens and counts streams, applies the limits, ends them all at shutdown |
| `ResponseSink.keepOpen()` | engine | tells the transport that this request has no time limit |

The filter and the conversion to an occurrence come out of `HostedPoll` into a class both use, so a poll and a stream
cannot disagree about who gets what.

### 5.2 The check and the reader

Every `clew.events.push.interval` (1 s), while the node has an open stream, `EventWatch` asks the store one question: what
is the newest position of each event type that has a stream here? This is a new method of `EventStore`, with a default, so
that a store written against 0.6.0 still works:

```java
/** The {@link #head} of each of these logs, by name. */
default Map<String, String> heads(Collection<String> names) {
  return names.stream().collect(Collectors.toMap(Function.identity(), this::head));
}
```

| Store | One round trip for all types? |
|---|---|
| JDBC | yes: one query of `clew_event_counter`, a table with one row per event type |
| Kafka | yes: `listOffsets` takes many topics at once (one request per broker) |
| memory | nothing to save |
| Redis, NATS | the default at first, one cheap call per type. In a Redis cluster the types' keys live on different nodes, and NATS lists streams in pages, so gather them only if the benchmark says so |

For each type whose head differs from the one seen last time, its `EventTail` reads up to 500 events after its position,
and again at once while the log has not ended. It publishes each batch as an immutable value `(from, events, next,
truncated)`, keeps the newest ones (below), and wakes its streams. Heads are compared only for equality, since they are opaque.
Tails read on virtual threads of their own, so that one slow log does not hold up the others.

A read that found nothing is not published, unless it is truncated or moved the position: a stream left at the old one
would miss what is published next too. A tail starts at the first head it learns, with an empty batch there. A stream that
has read as far has nothing to do, and any other reads the store, so an event published between a stream's catch-up and
the tail's first check is not late.

**The batches kept** are an unbroken run up to the newest: each batch's `from` is the `next` of the one before. A truncated
batch, or one that does not fit, empties the run and starts it again. A map finds the place of a position in one lookup.
The run takes about `clew.events.push.buffer-size` (4 MB) for each event type, counted as a byte for each character of the
payload and 400 bytes for each event and each batch (text outside Latin-1 takes twice as much). The oldest batches go
first, and the newest stays whatever its size, so with 0 it is the only one. The run goes with the type's last stream. A
read that finds no event but moves the position, as at the end of a Kafka topic whose last record is none, is a batch too:
without it the next would not fit.

This costs one more round trip when there is something new, and saves one for every type when there is not, which is
nearly always.

`heads` is one question, so it fails for all event types if it fails for one, such as one whose Kafka topic was deleted.
Each tail then asks and reads for itself. One that succeeds is part of the next check again. One that fails logs it once,
wakes its streams to tell their clients, and tries again after 1 s, doubling to 30 s; until it succeeds, the check leaves
it out. So a type that fails does not hold up the others. A type that the answer has no head for asks for itself too.

Only one check runs at a time, so a store call that never returns stops the checks on the node; only hints from the store
then deliver. Clew logs a warning when a check has run for more than ten intervals, and at least 10 s, and a line when it
is over.

**Hints.** A second method with a default lets a store say at once that something was appended, on any node:

```java
default EventSubscription subscribe(String name, Runnable onAppend) {
  return () -> {};
}
```

A hint carries no event, and may come late, repeated or never. The checks go on beside it, for every store. A node has one
subscription for each event type with a stream, made and closed on threads of its own. A hint makes the tail read at once
if its last read of the log began 50 ms ago or longer, whether a hint or a check had caused it. Otherwise the tail reads
when the 50 ms are over, once for all hints that came meanwhile. So a lone event does not wait, and hints that never stop
cost 20 reads a second and do not put a read off. The checks go on while a hint waits, and one that finds news reads at
once, also for that hint. All hints that come during a read are answered by one more read, and one that comes while a tail
waits after a failure does not shorten the wait. A subscription that cannot be made is tried again after 1 s, doubling to 5 minutes, with one warning,
and one line when it works.

| Store | Hint |
|---|---|
| Redis | the append's script ends with `PUBLISH` on the channel named like the stream's key, with `pcall`, so that it cannot fail the append. One listener container for each store holds the one connection |
| NATS | once every event is confirmed, one empty message for each event name on `_clew.appended.<subject>`. Not the event's own subject: its subscribers get a message before the replicas have stored it, and each node would get every payload twice |
| JDBC, Kafka, memory | none: an event waits for the next check |

Both need rights that a restricted user may lack; it then works as without hints. Redis refuses the subscription, so clew
warns. NATS accepts it and reports the refusal to the connection's `ErrorListener`, also for each append.

### 5.3 The stream

A stream runs on its request's own virtual thread, as the caller. It is a loop with one deadline, so no separate
heartbeat thread is needed:

1. **Read on from memory**, if the stream's position is in the run of batches that the tail keeps: send what comes after
   it, to the end of the run. A stream at the `from` of a truncated batch sends an `active` that says so first.
2. **Otherwise read the store** from its own position, 100 events, when it is its turn (5.5). Go to 1 until the log ends.
3. **Wait** on a semaphore that the tail releases, until the next heartbeat or access check is due.

Step 1 needs no order between positions, which are opaque strings, only equality. A stream that was too slow, or comes
with an older cursor, does not match and reads the store. The worst a mismatch can do is an extra read, never a lost or
repeated event.

The memory serves nothing that the store would have withheld. If an event after the position is older than the client's
`maxAgeMs` allows, or past the event's retention, the stream asks the store. A quiet event type may hold events past their
retention in memory until the next batch pushes them out or its last stream leaves, but does not send them.

A heartbeat goes out whenever `heartbeatMs` passes with nothing sent, also in the middle of a long catch-up. The client
may suggest `heartbeatMs`; clew grants it within 5 s to 60 s, and 30 s if it says nothing.

A predicate or payload that throws sends `error` and the stream tries the same event again after the delays of 5.2. This
is what a poll does: the client is told, and the event is not skipped. Exception messages stay in the log.

### 5.4 Access while a stream is open

The spec says a server should check again periodically. Clew does so every granted heartbeat interval **by the clock**, not
with each heartbeat, because a busy stream sends none. The check runs the event's gate and access bean. If either refuses,
the client gets `terminated` with `Forbidden` (-32024), then the result.

An access bean that fails has not refused. The client gets `error`, and clew asks again after the delays of 5.2. No event
goes out until the check passes; heartbeats still do.

That check cannot see everything: the caller is the one authenticated when the stream opened. Two times bound it, and at
the earlier of them clew ends the stream with the plain result. The client then opens a new one with its cursor and a
fresh token.

- **The token's expiry.** `ClewIdentityResolver.credentialExpiry(request)` gives it, and with clew-oauth2 it is the JWT's
  `exp`. It is held against the time of day, with no jitter. Spring accepts a token for a minute after it expired, as
  clocks differ; such a stream opens, says `active` and ends at once. An opaque token, or any other authentication, has no
  known expiry unless the application's resolver gives one.
- **A longest lifetime**, `clew.events.push.max-duration`, 1 h by default. Each stream gets up to 10% less at random, so
  that streams opened together do not all return together. This also spreads streams over new nodes. Where the expiry is
  not known, this is the only bound on an expired token.

A role removed at the identity provider stays unseen until then, as it does for any request with a token that still holds
it.

### 5.5 Limits

| Limit | Default | Why |
|---|---|---|
| `clew.events.push.max-streams` | 4000 per node | Tomcat accepts 8192 connections by default, and a stream may hold one of its own: streams must not use up those that tool calls need |
| `clew.events.push.max-streams-per-caller` | 100 per node | one account, or one client in a loop, must not take the node's share. Anonymous callers cannot be told apart, so only the node's limit applies to them. They are not counted by peer address: behind a proxy that is the proxy's |
| `clew.events.push.max-catch-ups` | 4 per node | the reads that streams do for themselves. When thousands of clients come back after a restart they must not take every connection of a JDBC pool |

Past one of the first two, `events/stream` answers `ResourceExhausted` (-32025) with `data.limit` and `data.max`.

**Turns to read.** A stream past the third limit waits in a queue, in order, for each single read. It does not block: it
sends its heartbeats, checks access and ends like any other. The check, the tails and polls do not wait for a turn.

A stream is given a turn only while it sleeps, and one that wakes with a turn reads before it does anything else, or gives
the turn back if memory has the events by now or the stream is over. So no turn is held by a stream that writes to a client
that does not read, or that waits for the application's code. Such a stream keeps its place in the queue and is passed over.
If nobody in the queue sleeps, the turn is free, and goes to the first stream that asks for one or falls asleep in the
queue.

A stream that must wait while it opens sends its `active` at once, from the client's own cursor and with `truncated`
false. So the wait does not count against the request's time limit. If the first read finds a gap, a second `active` says
so.

A stream that starts from now needs the log's end, and must not get events from before it opened. When it is not its turn
to ask the store, it takes the tail's position, if the tail does not fail and has found the log to end there within the
last two intervals: a check that finds nothing new says so, and so does a read that reaches the end. The time that counts
is when the store was asked. Otherwise the stream waits until it is its turn, or the tail is at the end again.

If a stream waits and no read has been allowed for more than 10 s, clew logs a warning, and a line when one is again.

A client that stops reading blocks only its own thread, inside its own write. Clew notices a client that has gone when a
write fails. If the client closed its connection, that is within about one heartbeat. A client that vanished without
closing, as when its machine lost power, fails no write: small heartbeats fit in the send buffer until TCP gives up. The
bound for such a stream is `max-duration`, and until then it keeps its place.

### 5.6 HTTP

- **Timeout.** `clew.http.request-timeout` (5 min) would end every stream. `HttpResponseSink` creates its emitter without a
  limit once the handler has called `keepOpen()`. The limit still applies until `active` is sent.
- **Shutdown.** Spring Boot shuts down gracefully by default, so open streams would hold it up for the whole 30 s phase
  timeout. A `SmartLifecycle` in phase `DEFAULT_PHASE - 512` stops before the web server's graceful phase
  (`DEFAULT_PHASE - 1024`). It ends every stream with its result, and any that arrives after that at once, and waits at
  most 5 s for them.
- **A client that does not read** when the server stops holds only the end of the stop: nothing can take back a write that
  Tomcat waits in, so after the 5 s the web server waits for that request until Spring's phase timeout, as for any other
  response that is not read. While the server runs, Tomcat's connection timeout (60 s by default) frees the stream.
- **`server.shutdown=immediate`** ends the streams first too, but the web server does not wait until their results are
  written.
- **Proxies.** `X-Accel-Buffering: no` is already sent. The guide says to keep a proxy's idle timeout above the heartbeat,
  and why HTTP/2 matters to a client with many subscriptions.

### 5.7 stdio

- The spec cancels a stream with `notifications/cancelled`, which clew ignores today. The transport will act on it for a
  request that called `keepOpen()`, matched by id, and still ignore it for every other request.
- When the input ends, open streams are cancelled at once. Today's shutdown grace would wait for them in vain.

### 5.8 Settings

All under `clew.events.push`: `enabled` (true when events are on), `interval` (1s), `max-duration` (1h), `max-streams`
(4000), `max-streams-per-caller` (100), `max-catch-ups` (4), `buffer-size` (4MB). The heartbeat's bounds are constants until someone needs
them. Startup refuses
values that are not positive, and times over 100,000 days, naming the property.

### 5.9 Metrics

A stream that lasts an hour must not count as a one-hour request, so the request's observation ends when the stream
opens: `mcp.server.operation.duration` records how long the opening took, and a trace's span ends there. One refused
before `active` counts as any other request. From then on the stream's thread is in no observation, not in the web
server's for the HTTP request either, or a trace would collect an hour of spans.

| Metric | Type | Tags |
|---|---|---|
| `clew.event.streams` | gauge: open streams | `clew.event.name` |
| `clew.event.pushed` | counter: events sent | `clew.event.name` |
| `clew.event.stream.duration` | timer: how long a stream lasted | `clew.event.name`, `clew.event.stream.end` (`client`, `revoked`, `shutdown`, `lifetime`, `expired`, `error`) |

## 6. Is it efficient?

**The store, when quiet:** one check a second per node. Ten event types on four nodes are 4 small queries a second on
PostgreSQL, for ten streams or ten thousand, or 40 calls a second on Redis, which has the default. For comparison, on hodor
clew served about 8,470 empty polls a second from PostgreSQL and 23,600 from Redis, each with at least one read.

**The store, when busy:** one read more per node for each type that changed, whatever the number of its streams.

**Delay:** with Redis and NATS, that of a hint and a read. For the other stores the check does not make events arrive
sooner, since the delay is the interval, half of it on average. But it is cheap enough that an application may set the
interval to 250 ms. Hints cost at most 20 reads a second for each type and node,
however many they are; of steady events, each then arrives up to 50 ms later.

**Idle streams:** a parked virtual thread, a connection, and a heartbeat every 30 s. 4,000 streams write about 133
heartbeats a second.

**Events:** this is where the work is. Each event is decoded, filtered, sealed into a cursor and written once per stream of
its type: 50 events a second to 1,000 streams are 50,000 filter runs a second. The first version decodes the payload again
for each stream, for simplicity. If the benchmark shows that to matter, decode once per batch.

**Compared with polling:** 1,000 clients that poll every 30 s make 33 requests a second and learn of an event 15 s late on
average. As streams they make as many heartbeats, one store check a second, and learn of it after about half a second.

None of this is measured yet. The benchmark in section 9 decides whether the defaults stand.

## 7. Later

- **A nudge from this node.** After an append, the node can read at once, which removes the delay on a single node for the
  stores without hints.
- **Hints from more stores**, such as PostgreSQL `LISTEN`.
- **Webhooks** can take their events from the same tails.

## 8. Decisions

James, 2026-12-23:

1. **Source events are left out** until someone asks. A source reads the application's own data for one caller, so its
   reads cannot be shared: every stream would call the application on a timer, and at the default of 30 s the client would
   gain nothing over polling.
2. **A stream ends after an hour**, by default, or when the caller's token expires if that is sooner. The hour bounds
   how long a role removed at the identity provider, or an expired token whose expiry clew cannot know, keeps working, at
   the price of one reconnect an hour.
3. **Push is on by default once events are on.** Events are already opt-in, and a client chooses its mode.
4. **`notifications/cancelled` cancels a stream on stdio.** It is an exception to clew's rule that only `tasks/cancel`
   cancels, for streams only: the spec requires it.

## 9. How it is proven

- **Unit, on the in-memory store:** the join in 5.3 for every case (batch start, middle, end, missed batch, trimmed log);
  no event lost or repeated while publishing races with opening a stream; a filtered-out event moves the heartbeat's
  cursor; revoked access on a busy stream; each limit; each reason to end.
- **Each store, in containers:** `heads` agrees with `head` for every name, one never published included; publish on one node, receive on another; resume on the other node.
- **Hints:** with a long interval, an event over Redis and NATS still comes at once; without rights, and after a cut
  connection, events still come with the checks.
- **HTTP:** a stream outlives `request-timeout`; a graceful stop with open streams whose clients read takes seconds, not 30; a client that
  vanishes is released; a client that stops reading does not delay another.
- **stdio:** cancel by id stops only that stream; end of input ends the process at once.
- **Native image:** a stream over HTTP and one over stdio, on hodor.
- **Load, on hodor:** 1,000 and 4,000 idle streams (memory, processor, store reads); 50 events a second to 1,000 streams
  (delay at the 99th percentile). Then an overnight soak with clients that connect, vanish and resume, watching threads,
  connections and memory, and comparing every event received with every event published.

Conformance has no Events scenarios yet, so these tests are the only check against the spec.
