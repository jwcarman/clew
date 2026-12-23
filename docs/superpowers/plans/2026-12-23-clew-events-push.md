# clew Events: push delivery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A client of a clew app with events on opens `events/stream` over Streamable HTTP or stdio and gets each stored event about a second after it is published, resumes on any node by cursor, and costs the store nothing while it waits.

**Architecture:** One `EventWatch` per node asks the store for the heads of the event types that have a stream, once per interval. One `EventTail` per type reads what is new and shares it as an immutable batch. Each request runs its own `EventStream` on its own virtual thread: catch up from the store, wait on a semaphore, take the latest batch. The transports learn from `ResponseSink.keepOpen()` that a request has no time limit.

**Tech Stack:** Java 25, Spring Boot 4.2, Jackson 3, Micrometer, JUnit 5 + AssertJ (Awaitility where a module has it), Testcontainers, GraalVM native.

**Design:** [2026-12-23-clew-events-push-design.md](../specs/2026-12-23-clew-events-push-design.md) (its section numbers are used below). **Spec:** `modelcontextprotocol/ext-events@537c03d`, `specification/beta/events/events.mdx`, "Push-Based Delivery".

## Global Constraints

- Target 0.7.0. Beta and opt-in: every public type is `@ClewBeta` where its neighbours are.
- Nothing an application writes against changes, and no new method that an `EventStore` must implement.
- Push stays unsupported to clients (`-32026`, and `"delivery": ["poll"]`) until Task 7 turns it on.
- `clew-api`, `clew-model` and `clew-engine` stay Spring-free.
- No star imports, no warning suppression, no fully qualified names in code, no mocks, never catch `Error` or `Throwable`.
- Tests: `@Nested`, snake_case with `ReplaceUnderscores`, one throwing call per exception lambda, controllable time or a blocking wait with a limit, never a sleep.
- Commands: `MVN` below stands for `./mvnw -B -Dmaven.repo.local=<private repo> -Dmaven.repo.local.tail=$HOME/.m2/repository`; never install into `~/.m2`. Targeted tests while iterating; `-Pci verify` once per changed module per task; the whole reactor only at the gate.
- Commits name their paths; no push to main.

## Rulings

Where the design is silent, or an exact reading of it would lose something. R1 to R6 are built in Tasks 1 to 3, R7, R8, R10, R11 and R13 to R18 in Tasks 4 to 7, R9, R12 and R19 to R23 in Tasks 8 to 10, R24 to R45 after them. The design's sections 5.2, 5.3, 5.4, 5.5, 5.6, 5.8 and 5.9 say what R1 to R3, R10, R12, R19, R20, R22, R24, R25, R27, R30 to R33, R35, R37 to R41, R43, R45, R8 and R18 decided.

- **R1. A tail's first batch is empty.** The design does not say where a tail starts. A tail starts at the first head it learns, and publishes an empty batch there (`from` = `next` = that head). A stream that has caught up to the same place has nothing to do; one that is elsewhere reads the store, as for any batch that does not fit. Without it, an event published between a stream's catch-up and the tail's first check would reach the stream only with the next event.
- **R2. A truncated read is published even when it is empty.** Section 5.2 says "each non-empty batch". But when a log was trimmed to its end, or lost and made again, the read has no events and is truncated. A stream not told then keeps a position that the store no longer knows, and its next read reports a gap *and skips the events published since*.
- **R3. A failed check does not hold up the healthy types.** `heads` is one question, so one event type that fails, such as one whose Kafka topic was deleted, fails it for all. The design's backoff of the check would then stop push for every type on the node. Instead, when the check fails, each tail asks and reads for itself on its own thread. Those that succeed are back in the next shared check; those that fail tell their streams and back off, and are left out of the shared check meanwhile. So the backoff is the tail's alone. In a full outage that costs one call per type at each retry, and one warning per type beside that of the check.
- **R4. `heads` is asked only for tails that are not already reading.** A tail that is reading keeps the head it was sent for, so the next check finds a newer one.
- **R5. Streams are woken once per run of failures**, as it is logged once. A stream that opens during an outage finds out by its own read.
- **R6. A read that finds nothing and does not end the log** (its backend timed out) ends the round and is not a failure. The next check sees the head still unread and reads again.
- **R7. The request id.** A `MethodHandler` does not see the JSON-RPC id, which every notification must carry. `RequestContext` gets a nullable `requestId`, which the engine sets before dispatch.
- **R8. The request's observation ends when the stream opens.** An observation that has started cannot be dropped: a tracing span would never end. So `keepOpen()` stops it, and `mcp.server.operation.duration` records how long the opening took. Section 5.9 says "left out"; its reason, that no request is counted as an hour long, holds.
- **R9. A stdio cancel may come before the stream is open.** The transport notes a `notifications/cancelled` on any running request with that id. It takes effect at once if the request has called `keepOpen()`, or as soon as it does. For any other request the note does nothing, as today.
- **R10. A failing access bean is not a refusal.** At the periodic check, `false`, a gate that does not admit, or a failure that translates to `Forbidden` terminates the stream. Any other failure sends `error` and is tried again after the delays of 5.2, and no event goes out until the check passes.
- **R11. `maxAgeMs` is worked out once, when the stream opens**, and applies only to the stream's own reads. What the tails share is always newer.
- **R12. The shutdown phase is `DEFAULT_PHASE - 512`.** Phases stop from the highest down, and the web server's graceful phase is `DEFAULT_PHASE - 1024`. It waits at most 5 s for streams to write their result: a client that does not read must not hold it.
- **R13. Streams have their own params reader**, as `PollParams` names `events/poll` in its messages. The two share the member checks.
- **R14. A predicate that always throws on one event blocks its streams at that event**, as it blocks polls. The delay reaches 30 s, and the client gets one `error` for each run of failures, not one for each try.
- **R15. A stream's own read that finds nothing and does not end the log** is tried again after 1 s, and the client is not told: nothing has failed. This is R6 for the stream.
- **R16. An outage is one run of failures**, whether the stream's own read or the tail notices it first, so the client gets one `error` for it. Failures of a predicate and of the access check are runs of their own.
- **R17. An interrupt that is not the client's** ends the stream with an internal error, which is what the engine does with a stray interrupt for every request. The listener hears `ERROR`. A client that has gone is `CLIENT`, also when the application's code throws because of the transport's interrupt.
- **R18. Once a stream is open, its thread is in no observation.** Closing the request's own scope (R8) is not enough: the web server's observation of the HTTP request, which the transport puts on the thread, would be current again. So an empty scope is opened over it, and closed when the request ends, before the transport takes its own back. What an access bean or a store observes later starts a trace of its own, and log lines have the request's MDC keys but no trace id. The other way, a trace would collect an hour of spans.
- **R19. A client that does not read can still hold up a graceful stop.** Its stream is blocked in a write that Tomcat does not let go of: it ignores an interrupt, and Spring's emitter cannot be completed while a write runs. The other streams end at once with their results. But the stop then waits 5 s (R12) and after that Spring's own limit for the web server's phase, `spring.lifecycle.timeout-per-shutdown-phase`, 30 s by default. Any response to a client that does not read does the same today. While the server runs, Tomcat's connection timeout, 60 s by default, ends the write and frees the stream's place.
- **R20. With `server.shutdown=immediate`** the streams are ended first too, and their results are on their way when the web server stops, which does not wait for them. In two runs with 1000 streams each, every client got its result; it is not promised.
- **R21. A context that starts again keeps streams open again.** Spring can stop and restart a context, so `EventStreams` has a `start()`.
- **R22. A time may be at most 100,000 days**, as a longer one no longer fits in a count of nanoseconds and would fail every stream.
- **R23. The check's timer waits on its own virtual thread.** The JVM's shared timer thread kept the class loader of the request that started it, and Tomcat warned of that at every stop.
- **R24. A stream does not outlive the caller's token**, as a security review asked. `ClewIdentityResolver` has a default method `credentialExpiry(request)`, empty unless a resolver overrides it, and `RequestContext` carries the time to the stream. It is not in `ClewIdentity`, which tasks store. A resolver written as a lambda, also one that reads a JWT, gives no expiry, and `max-duration` is then the bound.
- **R25. An expiry is an end of its own, `EXPIRED`** (tag `expired`), though the client sees the same result as for `LIFETIME`. With tokens of five minutes nearly every stream ends that way, and under `lifetime` an operator would look for the cause in `max-duration`, where it is not.
- **R26. The expiry is held against the clock each time the stream wakes**, not turned into a delay once. So a clock that is set forward, or a machine that slept, ends the stream at its next heartbeat at the latest. A client that keeps reopening with a token inside Spring's minute of tolerance gets `active` and the result each time, and no events; its cursor does not move, so nothing is lost.
- **R27. A head that is missing from the answer of `heads` is a failed check of that tail only.** The tail asks and reads for itself, as in R3, and nothing is logged. An answer that is no map at all fails the check for all.
- **R28. A tail is never left marked as reading by a check that throws.** What can still be thrown there is an `Error`, such as no memory for a thread. It is not caught, so it ends that round, and the next round has every tail again.
- **R29. `StreamListener` is internal.** The streams ask for clew's own meters by bean name, so an application's bean of the type is not called and does no harm. Streams are counted by the meters; an application that wants more can read those.
- **R30. A check that hangs is logged, not ended.** Clew cannot take back a call into a store, and a second check beside it could hang as well. A thread looks after the checks every ten intervals, and at least every 10 s, and warns if the same check still runs. So the warning comes after one to two of these times. A read of a single event type that hangs is not noticed: it stops only the streams of that type.
- **R31. Anonymous callers are not counted by peer address.** Behind a proxy the peer is the proxy, and all callers would share one small limit. So on a server without authentication one client can take every place for streams on a node. The node itself is protected, and the others can poll.
- **R32. A store may give hints: `EventStore.subscribe`.** Redis and NATS do. The interval check stays for every store, because a hint can be lost, and it is what makes hints safe to lose.
- **R33. A subscription that fails is tried again after 1 s, doubling to 5 minutes**, not to 30 s as a read is. Streams do not wait for it. A user without the right to listen fails for ever, and Spring's Redis container logs an error with a stack trace each time.
- **R34. The first moments of a stream have no hints.** The subscription is made while the stream opens, not before, so an event stored in between waits for the next check. Waiting for the backend before `active` would make a slow one hold up every stream.
- **R35. A hang of the shared check does not stop hinted reads.** They are calls of their own. So the warning of R30 says that only a store that gives hints still delivers.
- **R36. `RedisEventStore` starts its listener container in its constructor.** Without a listener that opens no connection and starts no thread, and the store needs no state of its own for the first subscription. The connection comes with the first subscription and ends with the last. The store is a `DisposableBean`; an application that makes one outside Spring calls `destroy()`.
- **R37. A stream whose cursor is the tail's newest position asks no store.** An event stored since the tail last read comes with the next hint or check, as for every open stream, and not with the opening. That is the price of opening without a read.
- **R38. The memory applies `notBefore` and the retention at each look, to the batch it would read.** R11 said that what the tails share is always newer than `maxAgeMs` allows; with older batches kept that no longer holds. Other ways in which a store drops events, such as the capacity of the in-memory store or a limit of a NATS stream, are not looked at: a stream then gets an event that the store has lost, which is no harm.
- **R39. A stream that must wait while it opens sends `active` first.** The spec allows nothing before it but an error. It says `truncated: false`, since nothing is known to be missed, and a second `active` corrects that. If it waited in silence instead, the request could time out and the client would come back for more.
- **R40. A stream that starts from now takes the end from the tail only if the tail knows it.** When no turn is free, it starts at the tail's position if the tail does not fail and has found the log to end there within two intervals, by a check that found nothing new or a read that reached the end, counted from when the store was asked. So it may get events of the last two intervals at most. Otherwise it waits for its turn or for the tail, whichever comes first; the tail wakes it. A tail that fails does not make it fail: if the store still fails when its turn comes, the request does too. If the server stops meanwhile, it fails.
- **R41. A turn is only given to a stream that sleeps, and used at once.** One that was given to a stream in the queue whatever it was doing could go to a stream whose client does not read, and four such clients would stop every catch-up on the node. One rule, at the one place where a stream sleeps, replaces a call before each write. A heartbeat or an access check that is due when the turn comes waits for that one read. A stream whose access check fails leaves the queue, and asks again when a check succeeds.
- **R42. Stuck reads are noticed by the streams that wait**, at the latest at their next heartbeat. If nobody waits, a read that hangs holds up only its own stream, as before, and is not logged.
- **R43. The size of the memory is a setting, for each event name and not for the node.** A limit for the node would need the tails to agree on who drops what. The guide states the worst case. A batch without events counts for 400 bytes, or a topic that only gets records that are none would fill the memory.
- **R44. A read without events that moved the position is not followed by a wait.** The wait of a second is for a backend that timed out, and then the position is where it was.
- **R45. Hinted reads of a tail begin at least 50 ms apart: a throttle, not a debounce.** At steady traffic each hint would bring the next read, back to back, on every node. The time counts from the start of the last read of the log, whoever caused it; neither a check that finds nothing nor the search for the first head is one, and going on within a read is not spaced out. The tail is not busy while a hint waits, so the checks go on. A wait that has begun is not cancelled when the last stream leaves: it ends within the 50 ms and does nothing. The 50 ms are a constant until someone needs another.

## File Structure

**clew-engine** (`.../engine/event/`): `EventStore` (Task 1); `StreamChannel`, `StreamTime`, `RetryDelay` (Task 6); `EventSubscribers`, `HostedPoll` (Task 2); `EventBatch`, `EventTail`, `EventWatch`, `EventTimer` (Task 3); `SubscriptionParams`, `StreamParams`, `EventStream` (Tasks 5, 6); `EventStreams`, `StreamLimits`, `StreamEnd`, `StreamListener`, `EventHandlers` (Task 7). `engine/ResponseSink`, `GuardedSink`, `RequestContext`, `ClewEngine` (Task 4).

**Stores:** `clew-event-tck` `EventStoreContract`, `clew-event-jdbc` `JdbcEventStore` + `JdbcEventStatements`, `clew-event-kafka` `KafkaEventStore` (Task 1).

**clew-model** (`.../model/event/`): Task 5. **clew-http**: Task 8. **clew-stdio**, **clew-stdio-it**: Task 9. **clew-spring-boot-autoconfigure**: Task 10. **clew-event-multinode**: Task 11. **Docs, examples**: Task 12. **clew-native-smoke**, `benchmark.sh`: Task 13.

---

### Task 1: `EventStore.heads`

**Files:**
- Modify: `clew-engine/.../event/EventStore.java`; `clew-event-jdbc/.../JdbcEventStore.java`, `JdbcEventStatements.java`; `clew-event-kafka/.../KafkaEventStore.java`
- Test: `clew-event-tck/.../EventStoreContract.java` (new nested `Heads`), `JdbcEventStoreContract`, `KafkaEventStoreIT`

**Interfaces:**
- Produces: `default Map<String, String> heads(Collection<String> names)` as in 5.2. One entry for each name, one never published included; empty for no names; the names are distinct.
- JDBC: one `SELECT name, position … WHERE name IN (…)`, outside the caller's transaction like `head`; a name with no row is `jdbc:0`; no query for no names.
- Kafka: one `Admin.listOffsets` with every topic, within the read limit. Redis, NATS and memory keep the default.

- [x] **Step 1: Write the failing tests.** Contract, on every store: `heads_agrees_with_head_for_every_name` (one with events, one never published, one trimmed to its end; exactly those keys); `heads_of_no_names_is_empty`. JDBC: `heads` joins the assertions of `a_read_inside_a_transaction_sees_exactly_what_is_committed` and `names_that_differ_in_case_accents_or_trailing_spaces_are_separate_logs`. Kafka: `Heads.are_asked_for_at_once` (a `ForwardingAdmin` that counts: one `listOffsets` call), `Heads.of_a_missing_topic_fail_in_time`.
- [x] **Step 2: Run** `MVN -pl clew-event-tck,clew-event-jdbc -am test -Dtest='InMemoryEventStoreContractTest,H2EventStoreContractTest' -Dsurefire.failIfNoSpecifiedTests=false`; expect compilation failure.
- [x] **Step 3: Implement**; run again (PASS).
- [x] **Step 4:** `MVN -Pci verify` on `clew-engine`, `clew-event-tck` and all four store modules (containers).
- [x] **Step 5: Commit** `feat(events): a store gives the heads of many logs at once`.

---

### Task 2: One filter for polls and streams

**Files:**
- Create: `clew-engine/.../event/EventSubscribers.java`
- Modify: `clew-engine/.../event/HostedPoll.java`
- Test: `HostedPollTest` unchanged and green: it covers every branch that moves.

**Interfaces:**
- Produces: package-private `final class EventSubscribers`: `EventSubscribers(ObjectMapper binding, HandlerFailures failures)`; `Subscriber subscriber(EventType event, Object input, ClewEventContext context)`; nested `final class Subscriber`: `Optional<EventOccurrence> occurrence(StoredEvent stored)` (throws `JsonRpcException` when a predicate or payload throws), `int skipped()`.
- Moves with it: the first skipped event at WARN and each at DEBUG. The "skipped N in one poll" summary stays in `HostedPoll`.

- [x] **Step 1: Run** `MVN -pl clew-engine -am test -Dtest=HostedPollTest -Dsurefire.failIfNoSpecifiedTests=false` (PASS, the baseline).
- [x] **Step 2: Move** the code; run again (PASS, with the test file untouched).
- [x] **Step 3: Commit** `refactor(events): the filter of a poll, for streams to share`.

---

### Task 3: `EventWatch` and `EventTail`

**Files:**
- Create: `clew-engine/.../event/EventBatch.java`, `EventTail.java`, `EventWatch.java`, `EventTimer.java`
- Test: `clew-engine/.../event/EventWatchTest.java`

**Interfaces:**
- `record EventBatch(String from, List<StoredEvent> events, String next, boolean truncated)`, package-private, immutable.
- `public final class EventWatch`: `public EventWatch(EventStore store, Duration interval)`; package-private `EventWatch(EventStore store, Duration interval, EventTimer timer)` and `EventTail.Listener open(String name)`. A stream opens its listener *before* it catches up, so it hears of everything it does not read itself. The first check is at once, the next one an interval after the last has ended; with no listener left, the checks end.
- `final class EventTail`: reads 500 at a time, on a virtual thread of its own; `Listener implements AutoCloseable`: `boolean await(Duration atMost) throws InterruptedException`, `void wake()`, `EventBatch latest()` (null before the first check), `boolean failing()`, `void close()`.
- `@FunctionalInterface interface EventTimer { void after(Duration delay, Runnable task); }`: the seam for controllable time. The real one starts a virtual thread that has the creator's context class loader, since a Kafka consumer made on it loads classes by name.
- A head is news when it equals neither the head last read for nor the tail's own position. Retries: 1 s, doubled to 30 s, back to 1 s after a success. WARN once per run of failures, with the exception's class; each failure at DEBUG with its stack; INFO when it is over.

- [x] **Step 1: Write the failing tests**, over an `InMemoryEventStore` in a wrapper that records its calls, and a hand-driven timer:
  - `Checking`: `one_check_an_interval_asks_for_every_watched_type` (3 types, 5 listeners: one `heads` call with 3 names per interval, no `head`); `a_quiet_check_reads_nothing_and_wakes_nobody`; `only_a_type_whose_head_changed_is_read`; `a_closed_type_is_not_asked_for`; `the_checks_stop_with_the_last_listener_and_start_again_with_the_next`; `a_type_opened_again_within_the_interval_goes_on_with_the_same_checks`.
  - `Reading`: `the_first_batch_is_empty_and_at_the_head`; `new_events_come_as_a_batch_from_the_last_position`; `a_long_backlog_is_read_until_the_log_ends_and_only_the_latest_batch_is_kept` (1,201 events: 3 reads, `latest` holds the last 201 only); `a_long_backlog_is_left_when_the_last_listener_closes`; `a_read_that_missed_events_and_found_none_is_a_batch_too`; `a_read_that_finds_nothing_before_the_end_is_tried_at_the_next_check`; `a_log_read_past_the_head_that_was_seen_is_not_read_again`; `a_log_whose_last_event_is_not_at_its_head_is_not_read_again`.
  - `Listening`: `a_batch_wakes_every_listener_of_its_type_and_no_other`; `wakes_missed_while_busy_count_as_one`; `a_listener_can_be_woken_with_nothing_new`; `a_closed_listener_is_not_woken`.
  - `Failing`: `a_failing_type_backs_off_from_1_to_30_seconds_and_logs_and_wakes_once` (tries 1, 2, 4, 8, 16, 30, 30 s apart; one WARN for the type); `a_success_is_logged_and_starts_the_delays_again`; `a_failing_type_does_not_hold_up_the_others`; `a_type_that_fails_from_the_start_begins_at_its_head_once_it_can`; `the_tries_end_with_the_last_listener`; `the_failures_message_is_logged_only_at_debug`.
  - `On_real_threads`: `a_slow_type_does_not_hold_up_the_others` (its read blocks on a latch); `a_store_is_read_with_the_class_loader_of_the_watchs_creator`; `no_event_is_lost_or_repeated` (10 followers that join while 3,000 events are published, each with the loop of 5.3 written in the test).
- [x] **Step 2: Run** `MVN -pl clew-engine -am test -Dtest=EventWatchTest -Dsurefire.failIfNoSpecifiedTests=false`; expect compilation failure.
- [x] **Step 3: Implement**; run again (PASS), 20 times for the threaded ones.
- [x] **Step 4:** `MVN -pl clew-engine -am -Pci verify`.
- [x] **Step 5: Commit** `feat(events): one check a node for new events, and shared reads`.

---

### Task 4: A request that stays open, in the engine

**Files:** Modify `ResponseSink.java`, `GuardedSink.java`, `RequestContext.java`, `ClewEngine.java`; tests `ResponseSinkTest`, `GuardedSinkTest`, `RequestContextTest`, `ClewEngineTest`, and the engine's observation tests.

**Interfaces:**
- `ResponseSink`: `default void keepOpen() {}`: "This request has no time limit from now on. Call it before the first notification." `GuardedSink` forwards it, checks its thread, and refuses it after the response.
- `RequestContext`: new last component `JsonNode requestId` (nullable) and `withRequestId(JsonNode)`; the shorter constructors stay (R7).
- `RequestObservation` (package-private, new) wraps the request's observation, so that `keepOpen()` can stop it early and only once, its scope first (R8). Everything else about an observed request stays as it is.

- [x] **Step 1: Failing tests:** `keep_open_reaches_the_transport`; `keep_open_from_another_thread_is_refused`; `a_handler_sees_the_request_id`; `a_kept_open_request_is_observed_until_then_and_once` (`TestObservationRegistry`: stopped at `keepOpen`, no second stop, no error from a later cancel); `a_request_that_fails_before_keep_open_is_observed_as_before`.
- [x] **Step 2:** `MVN -pl clew-engine -am test -Dtest='GuardedSinkTest,RequestContextTest,ClewEngineTest' -Dsurefire.failIfNoSpecifiedTests=false`; then implement; then `-Pci verify` on `clew-engine`, and the tests of `clew-http` and `clew-stdio`.
- [x] **Step 3: Commit** `feat(engine): a request can ask to stay open`.

---

### Task 5: Wire types and params of a stream

**Files:** Create in `clew-model/.../model/event/`: `StreamEventsParams`, `StreamEventsResult`, `EventStreamActive`, `EventStreamHeartbeat`, `EventStreamError`; modify `EventOccurrence`. Create `clew-engine/.../event/SubscriptionParams.java` (from `PollParams`), `StreamParams.java`; modify `ErrorCodes`. Tests `EventWireTest`, `StreamParamsTest`, `EventsSpecSchemaIT`.

**Interfaces:**
- `StreamEventsParams(String name, ObjectNode arguments, String cursor, Long maxAgeMs, Long heartbeatMs, Map<String, Object> meta)`; `StreamEventsResult(Map<String, Object> meta, String resultType)`.
- `EventStreamActive(String cursor, boolean truncated, long heartbeatMs, meta)`; `EventStreamHeartbeat(String cursor, meta)`; `EventStreamError(ErrorObject error, meta)` for both `error` and `terminated`, with `ErrorObject(int code, String message, JsonNode data)`.
- `EventOccurrence` gets `String cursor` before `meta`: null, and so left out, in a poll's result.
- `SubscriptionParams`: the member checks, given the method's name (R13). `heartbeatMs` is an integer of at least 1.
- `ErrorCodes.EVENT_RESOURCE_EXHAUSTED = -32025`, message `"Resource exhausted"`.

- [x] **Step 1: Failing tests:** the exact JSON of each message in the spec's section, `_meta` with the id as the number or string it was; `a_poll_occurrence_has_no_cursor`; `heartbeat_ms_must_be_a_positive_integer`; every type against the pinned `schema.json`.
- [x] **Step 2: Implement**; `-Pci verify` on `clew-model` and `clew-engine`.
- [x] **Step 3: Commit** `feat(events): wire types for push delivery`.

---

### Task 6: `EventStream`

**Files:** Create `clew-engine/.../event/EventStream.java`, `StreamEnd.java`; test `EventStreamTest`.

**Interfaces:**
- `enum StreamEnd { CLIENT, REVOKED, SHUTDOWN, LIFETIME, EXPIRED, ERROR }`.
- `final class EventStream`: made for one request with the store, `EventCursors`, `Subscriber`, `CursorBinding`, the access check (`Runnable` that throws the refusal), a `StreamChannel` (writes the messages, each with the request id), the granted heartbeat, the lifetime and a `StreamTime` (the time and the wait, for controllable time); `void open(EventTail.Listener listener)`, which sends `active`, then `StreamEnd follow()`; `void end()`, callable from any thread: sets a flag and wakes the listener.
- Opening order: listener, then start position (cursor or `head`), then the first read, then `keepOpen()`, then `active` with that read's `truncated` (design 4). A store that fails before `active` is a plain error.
- `RetryDelay`: the delays of 5.2, for the tail and the stream.
- The loop of 5.3, reads of 100, one deadline: the earliest of heartbeat, access check, retry and lifetime. Heartbeat: 5 s to 60 s, 30 s by default. Lifetime: the setting less up to 10% at random.
- `cancelRequested()` is looked at after every write and wait, so a dead client ends the stream as `CLIENT`.

- [x] **Step 1: Failing tests**, each on the in-memory store with controllable time. `Joining` a batch: at its `from`, at a middle event, at its last event, after a missed batch, at the `from` of a truncated one, before the tail's first check. `Delivery`: `no_event_is_lost_or_repeated_while_publishing_races_with_opening`; `a_filtered_out_event_moves_the_heartbeats_cursor`; `a_cursor_that_does_not_open_starts_from_now_truncated`; `a_later_gap_sends_a_second_active`. `Heartbeats`: in silence, during a long catch-up, not while events flow. `Access`: `revoked_access_ends_a_busy_stream` (`terminated` with -32024, then the result); `a_failing_access_bean_pauses_the_stream`. `Failing`: `a_throwing_predicate_is_told_once_and_the_event_is_tried_again`; no exception message on the wire. One test for each `StreamEnd` but `ERROR`, which `EventStreams` reports for whatever leaves the stream (Task 7).
- [x] **Step 2: Implement**; `MVN -pl clew-engine -am test -Dtest=EventStreamTest …`; `-Pci verify`.
- [x] **Step 3: Commit** `feat(events): a stream follows its event and resumes by cursor`.

---

### Task 7: `EventStreams` and the `events/stream` method

**Files:** Create `EventStreams.java`, `StreamLimits.java`, `StreamListener.java`; modify `EventHandlers.java`. Tests `EventStreamsTest`, `EventsListTest`, `HostedPollTest` (only its assertion on push).

**Interfaces:**
- `record StreamLimits(Duration maxDuration, int maxStreams, int maxStreamsPerCaller)`.
- `interface StreamListener { void opened(String event); void pushed(String event); void ended(String event, StreamEnd end, Duration lasted); StreamListener NONE; }`: the engine has no meters.
- `public final class EventStreams`: `EventStreams(EventWatch, EventCursors, StreamLimits, ObjectMapper binding, Clock, HandlerFailures, StreamListener)`, which reads the store the watch has; package-private `StreamEventsResult serve(…)`; `public void shutdown(Duration grace) throws InterruptedException` ends every stream, waits for them, and makes later ones end right after `active`.
- Limits: the node's first, then the caller's by `ClewIdentity.key()`; anonymous callers have only the node's. `-32025` with `{"limit": "streams" | "streamsPerCaller", "max": n}`. A place is given back in a `finally`.
- `EventHandlers.withStreams(EventStreams)` returns handlers that push; the constructor is as before. **Nothing calls it yet but tests: the last wiring step, in `ClewEventsAutoConfiguration`, is Task 10's.** Until then a running application answers `events/stream` with `-32026` and lists only `poll`. With an `EventStreams`, `events/stream` runs the checks that a poll runs, inside the gate; `delivery` is `["poll", "push"]` for a stored event and `["poll"]` for a source's, whose stream gets `-32026`. Without one (push off) everything is as today.

- [x] **Step 1: Failing tests:** each limit and its place given back, also after a failure to open; `anonymous_callers_share_only_the_nodes_limit`; `shutdown_ends_every_stream_with_its_result`; `a_stream_after_shutdown_ends_at_once`; `shutdown_does_not_wait_for_a_blocked_writer_past_its_grace`; `everything_a_poll_refuses_a_stream_refuses_the_same_way` (parameterized); delivery modes with push on and off, and for a source; the three heartbeat grants; `a_poll_goes_on_from_a_streams_cursor` and the reverse; what the listener hears; access lost through the gate and the bean.
- [x] **Step 2: Implement**; `-Pci verify` on `clew-engine`.
- [x] **Step 3: Commit** `feat(events): events/stream, its limits and its shutdown`.

---

### Task 8: Streams over HTTP

**Files:** Modify `HttpResponseSink.java`, `ClewHttpController.java` (javadoc). Tests `HttpResponseSinkTest`, new `ClewHttpStreamIT`.

**Interfaces:** `HttpResponseSink.keepOpen()`: the emitter it then creates has no timeout. `ErrorStatus` stays: `-32025` is 200 with the error in the body, as every other event error.

- [x] **Step 1: Failing tests:** `an_emitter_made_after_keep_open_has_no_timeout`; `the_limit_applies_until_the_first_notification`. IT with real Tomcat and a short request timeout: `a_stream_outlives_the_request_timeout`; `a_client_that_vanishes_is_released_at_the_next_write`; `a_client_that_stops_reading_does_not_delay_another`.
- [x] **Step 2: Implement**; `MVN -pl clew-http -am -Pci verify`.
- [x] **Step 3: Commit** `feat(http): a kept-open request has no time limit`.

---

### Task 9: Streams over stdio

**Files:** Modify `StdioTransport.java`, `StdioResponseSink.java`. Tests `StdioTransportTest`, `StdioProcessIT`.

**Interfaces:** `inFlight` maps each thread to a `RunningRequest` (request id, thread, cancelled, end asked, kept open) instead of the bare flag. `notifications/cancelled` finds its request by `params.requestId`, compared as JSON (R9). At the end of input, kept-open requests are cancelled before the grace starts.

- [x] **Step 1: Failing tests:** `a_cancel_ends_only_the_stream_it_names`; `a_cancel_that_comes_before_the_stream_is_open_ends_it`; `a_cancel_of_any_other_request_is_ignored`; `the_number_1_is_not_the_text_1`; `the_end_of_input_does_not_wait_for_streams`; `…still_waits_for_other_requests`. Process IT: end of input ends the process well inside the grace.
- [x] **Step 2: Implement**; `-Pci verify` on `clew-stdio` and `clew-stdio-it`.
- [x] **Step 3: Commit** `feat(stdio): notifications/cancelled ends a stream`.

---

### Task 10: Settings, beans, shutdown and metrics

**Files:** Modify `ClewProperties.java` (`Events.Push`), `ClewEventsAutoConfiguration.java`, `ClewStartupBanner.java`, the configuration metadata, `ClewMetricsAutoConfiguration.java`. Create `events/EventStreamsLifecycle.java`, `observation/EventStreamMeters.java`. Tests beside each, and `EventStreamHttpIT`, a whole application over real sockets; `ClewRuntimeHints` finds the new model types by itself.

**Interfaces:**
- `record Push(@DefaultValue("true") boolean enabled, @DefaultValue("1s") Duration interval, @DefaultValue("1h") Duration maxDuration, @DefaultValue("4000") int maxStreams, @DefaultValue("100") int maxStreamsPerCaller)`; each must be positive, and the message names `clew.events.push.<property>`.
- `ClewEventsAutoConfiguration` makes the `EventWatch` and the `EventStreams` and calls `EventHandlers.withStreams`: this is what turns push on. `EventsSpecSchemaIT` then expects `push` in `delivery` and an open stream.
- `clew.event.name` on the observation of an `events/stream` that opens or is refused, as on that of a poll (`DefaultClewRequestObservationConvention`).
- `EventStreamsLifecycle implements SmartLifecycle`, phase `DEFAULT_PHASE - 512`, `stop` with 5 s (R12).
- `EventStreamMeters implements StreamListener`: `clew.event.streams`, `clew.event.pushed`, `clew.event.stream.duration`, tagged as in 5.9; only with a `MeterRegistry`.

- [x] **Step 1: Failing tests:** defaults; each refusal; push off leaves `events/stream` unsupported and makes no watch; the bean graph has one `EventWatch`; `a_graceful_stop_with_open_streams_takes_seconds`; each meter and tag, and `an_open_stream_is_no_long_request`.
- [x] **Step 2: Implement**; `MVN -pl clew-spring-boot-autoconfigure -am -Pci verify`.
- [x] **Step 3: Commit** `feat(events): push delivery is on with events`.

---

### Task 11: Two nodes, every store

**Files:** `clew-event-multinode/.../EventMultiNodeIT.java`.

- [x] **Step 1: Tests** on PostgreSQL, Redis, Kafka and NATS: `an_event_published_on_one_node_reaches_a_stream_on_the_other`; `a_stream_resumes_on_the_other_node_and_misses_nothing`; `a_client_switches_between_poll_and_push`; and, with both nodes publishing at once, `streams_on_both_nodes_get_every_event_once_and_in_the_order_of_a_poll`.
- [x] **Step 2:** `MVN -pl clew-event-multinode -am -Pci verify`. **Commit** `test(events): push across nodes`.

---

### Task 12: Docs and example

**Files:** `docs/guides/events.md` (a "Push" section: what a client sees, delay, limits, the proxy's idle timeout, HTTP/2, a rejected stream, the end at the token's expiry and `ClewIdentityResolver.credentialExpiry` for other credentials; and the lines that say clew only polls), `docs/configuration.md`, `docs/guides/observability.md`, `docs/guides/transports.md` (stdio cancel), `README.md`, `llms.txt`, `CHANGELOG.md` (`EventStore.heads` too), `examples/events` (a stream by hand with `curl -N`, and one scenario for every store).

- [x] Write; `mkdocs build --strict`; the example's ITs. **Commit** `docs: push delivery of events`.

---

### Task 13: Native image, load and the gate

- [ ] On hodor, when it is free: a stream over HTTP and one over stdio in the native smoke app; section 9's load runs and overnight soak. Compare with the claims of section 6 and correct the design or the defaults.
- [ ] The full reactor with `-Pci verify`; zero SonarCloud issues; review; then the pull request.
