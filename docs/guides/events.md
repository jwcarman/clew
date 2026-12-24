# Events

An MCP event tells a client that something happened in your application: an incident was opened, an
order was shipped. You publish it with Spring's `ApplicationEventPublisher`. clew stores it, and a
client either asks from time to time what is new, or keeps a stream open and gets each event as it
comes.

!!! warning "Beta"

    Events may change between minor releases, incompatibly. clew implements the Events extension
    (`io.modelcontextprotocol/events`, SEP-3415), which is in beta itself, as it is at commit
    [`537c03d`](https://github.com/modelcontextprotocol/ext-events/tree/537c03d0815f422ce2b347651185164d53abbd32)
    of `modelcontextprotocol/ext-events`. The types you write against, a store of your own
    included, are marked `@ClewBeta`, and events are off until you set `clew.events.enabled=true`.

## Your first event

Start from a [working server](getting-started.md) and turn events on:

```properties
clew.events.enabled=true
```

Write the event as a record, in the package of your `@SpringBootApplication` class or below it:

```java
@ClewEvent(name = "incident_opened", description = "An incident was opened")
public record IncidentOpened(
    String incidentId, String team, Severity severity, String summary) {}
```

```java
public enum Severity { LOW, MEDIUM, HIGH }
```

Publish it where it happens:

```java
@Service
public class IncidentService {

  private final ApplicationEventPublisher publisher;

  IncidentService(ApplicationEventPublisher publisher) {
    this.publisher = publisher;
  }

  public void open(String id, String team, Severity severity, String summary) {
    publisher.publishEvent(new IncidentOpened(id, team, severity, summary));
  }
}
```

Every caller who reaches the endpoint can now read this event, as with a tool that has no
`@PreAuthorize`. [Access](#access) says how to guard it.

A client finds the event with `events/list` and polls it with `events/poll`. Its first poll,
`{"name": "incident_opened"}`, has no cursor. It returns no events, only the cursor to start from:

```json
{
  "events": [],
  "cursor": "AkZBpL5Cif9J…",
  "truncated": false,
  "hasMore": false,
  "nextPollMs": 30000
}
```

After `nextPollMs` milliseconds the client polls again, with that cursor, and gets what was
published in between:

```json
{
  "events": [
    {
      "eventId": "01a29fae-d2ec-77d3-9ff4-fc5b4df45078",
      "name": "incident_opened",
      "timestamp": "2026-12-22T21:36:04.333Z",
      "data": {"incidentId": "INC-42", "team": "payments", "severity": "HIGH", "summary": "DB down"}
    }
  ],
  "cursor": "AkZBpL5Cif9K…",
  "truncated": false,
  "hasMore": false,
  "nextPollMs": 30000
}
```

`truncated` is true when the client may have missed events, for example because they were too old
to be kept. With `hasMore` true, more are waiting and the client polls again at once.

A client that does not want to wait for its next poll opens a stream with `events/stream`, and needs
nothing more from you: see [Push](#push).

This much keeps events in memory, on one node, until a restart. For anything else, [choose a
store](#choosing-a-store) and [set an encryption key](#cursors-and-keys). To send polls by hand,
copy the `curl` function from the README of the [events
example](https://github.com/jwcarman/clew/tree/main/examples/events#try-it), an application to run.

### Publish, or write a source?

**Publish by default.** Write a [source](#events-you-already-keep) only when the events already
live somewhere else, such as a Kafka topic of your own or another service's change feed.

If the thing that happens is a change in your application's database, publish it from the
`@Transactional` method that makes the change, and use the [JDBC store](#jdbc). The event commits
with the change, and clew does the ordering, paging, cursors and retention.

## Declaring an event

| Attribute of `@ClewEvent` | Meaning |
|---|---|
| `name` | Required and unique: printable ASCII, with no space at either end. Names that start with `mcp.` are kept for the protocol, and fail startup |
| `description` | Required: what the event reports. The model and the user read it to decide whether to subscribe |
| `title` | A title for people; none by default |
| `input` | The record of the arguments a client may send; none by default. See [Filtering](#filtering) |
| `retention` | How long clew keeps the event, such as `"24h"`; `clew.events.retention` by default |
| `pollInterval` | How long a client is asked to wait between polls, such as `"10s"`; `clew.events.poll-interval` by default |

All but `name` and `input` may hold `${...}` placeholders.

The annotated type must be a record. It is the event's payload, and its JSON is the `data` a client
gets. clew writes it with the application's `JsonMapper` and generates its schema as it does a
[tool's output schema](tools.md): `@Schema` describes a component, and an `Optional` or `@Nullable`
component is optional.

The record is not a bean. clew looks for it in the application's auto-configuration packages: the
package of the `@SpringBootApplication` class and those below it. For a record somewhere else, put
`@AutoConfigurationPackage(basePackages = "...")` on a configuration class.

A mistake in a declaration fails startup, with a message that names the event and what to change.

## Publishing

`publishEvent` checks the event before it returns. It throws `IllegalArgumentException` when the
application's `JsonMapper` cannot write the record and read it back, since no poll could return
such an event, when the record is not written as a JSON object, or when it holds a `NaN` or an
infinity.

### In a transaction

An event published in a transaction that rolls back is not stored. When it is stored depends on the
store:

- **The JDBC store** writes it in your transaction, just before the commit. The event and the
  change it reports are both kept or both lost. If the write fails, the transaction fails.
- **The other stores** write it just after the commit. If that fails, the change is kept and **the
  event is lost**. `publishEvent` returned long ago, so clew can only log it, once per event:
  `Event 'incident_opened' (id ...) may not be stored: ...`, at ERROR. After a timeout the store may
  have it all the same, so look before you publish it again. The metric
  [`clew.event.append.duration`](observability.md#published-events) counts these failures. If the
  process ends between the commit and the write, nothing is logged or counted.

Outside a transaction every store writes the event at once, and `publishEvent` throws what the
store throws.

Some places to publish from need care:

- **A listener that runs after the commit** (`@TransactionalEventListener`). Call a method with
  `@Transactional(propagation = Propagation.REQUIRES_NEW)` and publish there. Otherwise the event
  may be stored late, on another thread, or not at all. Publishing inside the original transaction
  is better still.
- **A reactive transaction, a nested one, or a JPA entity callback** such as `@PostPersist`. An
  event may be stored although a reactive transaction, or only the nested part, rolls back; one
  from a callback may be stored after the commit, and so be lost.
- **Startup and shutdown.** An event published before all singleton beans exist is dropped with a
  warning, and one from a `@PreDestroy` method without one.

### With an id and time of your own

clew gives each event an id and the time it was published. To pass on an event of another system,
wrap it and keep that system's id and time:

```java
publisher.publishEvent(ClewEventOccurrence.of("PD-7781", openedAt, incidentOpened));
```

Clients drop duplicates by the id, so an event published twice must carry the same one. clew does
not check: it stores and serves both. The time is kept to the millisecond. With the JDBC store an
id may have 255 characters; a longer one fails the transaction.

### When nothing arrives

clew logs a warning, once per event type, when it drops an event: because `clew.events.enabled` is
not true, because the record is outside the packages it searches, or because a
[source](#events-you-already-keep) supplies that event.

## Filtering

Give the event an `input` record to let a client say which events it wants:

```java
@ClewEvent(
    name = "incident_opened",
    description = "An incident was opened",
    input = IncidentSubscription.class)
public record IncidentOpened(
    String incidentId, String team, Severity severity, String summary) {}
```

```java
public record IncidentSubscription(
    @Schema(description = "Only this team's incidents") String team,
    @Schema(description = "Only incidents of this severity") Optional<Severity> severity) {}
```

With nothing more, clew compares each argument with the payload component of the same name and
type, by equality. Here a client must send `team`, and gets only that team's incidents. `severity`
is `Optional`, so it filters only when the client sends it. An event whose own value is null or
empty matches no value a client sends.

clew can compare `String`, `boolean`, `byte`, `short`, `int`, `long`, `BigInteger`, `UUID` and enum
components. Any other type, or an argument with no such payload component, fails startup: write a
predicate.

A client's arguments must match the input's schema, or the poll gets -32602. An argument the record
does not have is refused too, so that a misspelled filter does not send the client more than it
asked for. Misspelled names inside a nested record are ignored, so keep the input flat.

### Your own filter

A `ClewEventPredicate` bean replaces **all** of the comparison. Compare every argument in it,
`team` too, or a subscriber gets other teams' events. This one reads the severity as a minimum:

```java
@Component
public class AtLeastAsSevere implements ClewEventPredicate<IncidentOpened, IncidentSubscription> {

  @Override
  public boolean accepts(
      IncidentOpened event, IncidentSubscription subscription, ClewEventContext ctx) {
    return event.team().equals(subscription.team())
        && subscription.severity()
            .map(minimum -> event.severity().compareTo(minimum) >= 0)
            .orElse(true);
  }
}
```

clew finds the event by the bean's generic types; for an event with no `input`, the second one is
`Void` and the argument null. `accepts` runs for every stored event a poll reads, and for every new
event once for each open stream, so keep it fast and make no remote call in it.

Return false to leave an event out; do not throw. A poll whose predicate throws fails, and the
client polls again from the same cursor. A stream tries the same event again too. So a predicate that always throws on one event blocks its
subscribers until that event is too old to be kept.

## Access

**An event without an access bean is open to every caller who reaches the endpoint.** To decide who
may subscribe, declare a `ClewEventAccess` bean. It must be a singleton:

```java
@Component
public class IncidentOpenedAccess implements ClewEventAccess<IncidentOpened, IncidentSubscription> {

  @Override
  public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
    return ctx.identity().claims().getStrings("teams").contains(subscription.team());
  }
}
```

It runs on every poll, once the arguments are read and before any event is, and for a
[stream](#push) when it opens and then at every heartbeat interval. When it returns false
the client gets -32024, `Forbidden`. If the check reads a claim, an absent claim must refuse the
caller: `contains` does that, `containsAll` over the caller's own list does not (see [The
caller](security.md#the-caller)).

**Make an argument that access depends on required**, as `team` is here. If it is optional, a
client may leave it out and then gets every team's events: refuse the caller who does.

The check can also be a Spring Security annotation on `allows`. One that reads no argument, such as
`@PreAuthorize("hasRole('ONCALL')")`, also hides the event: a caller it refuses does not see it in
`events/list`, and a request for it gets -32023, `Event not found`. See [Security](security.md#events).

To hide single events, such as incidents of other teams, use a predicate: only there are the caller
(`ctx.identity()`) and the event both known. An access bean and a predicate work together.

If you declare the bean with `@Bean`, use its class or its full generic type as the return type; in a
[native image](native-image.md), use its class unless it is a lambda. A
lazy bean declared as `Object` is not found, and then protects nothing. To check, set the logger
`org.jwcarman.clew.autoconfigure.ClewHandlerScanner` to DEBUG: at startup it names each event's
access bean.

## Events you already keep

A `ClewEventSource` bean serves an event from a feed the application already has. clew stores
nothing for that event, and you do not publish it. Clients can only poll it: clew
[pushes](#push) stored events only. The declaration is the same:

```java
@ClewEvent(
    name = "order_shipped",
    description = "A customer's order was shipped",
    input = OrderSubscription.class)
public record OrderShipped(String orderId, String customerId) {}
```

```java
public record OrderSubscription(
    @Schema(description = "Only this customer's orders") String customerId) {}
```

The source has two methods. `head` gives the position of the feed's end, where a new client starts.
`read` gives what comes after a position:

```java
@Component
public class OrderShippedSource implements ClewEventSource<OrderShipped, OrderSubscription, Long> {

  private final OrderOutbox outbox;

  OrderShippedSource(OrderOutbox outbox) {
    this.outbox = outbox;
  }

  @Override
  public Long head(OrderSubscription subscription, ClewEventContext ctx) {
    return outbox.latest();
  }

  @Override
  public ClewEventPage<OrderShipped, Long> read(
      Long after, OrderSubscription subscription, ClewEventReadContext ctx) {
    long head = outbox.latest(); // before the query, so that no order is skipped
    if (after > head) { // a position from before the outbox was reset or restored
      return ClewEventPage.afterGap(List.of(), head);
    }
    // One more than asked for shows whether more are waiting.
    List<OrderOutbox.Row> rows =
        outbox.after(after, subscription.customerId(), ctx.maxEvents() + 1);
    boolean more = rows.size() > ctx.maxEvents();
    List<OrderOutbox.Row> page = more ? rows.subList(0, ctx.maxEvents()) : rows;
    var shipments = page.stream().map(OrderOutbox.Row::shipment).toList();
    long next = page.isEmpty() ? head : page.getLast().position();
    return more ? ClewEventPage.more(shipments, next) : ClewEventPage.of(shipments, next);
  }
}
```

The source does these itself:

- **Filter** by the arguments, in its own query. An event with a source cannot have a predicate. It
  can have an access bean, and needs one as much as any other event.
- **Return at most `ctx.maxEvents()` events**, each a `ClewEventOccurrence` with an id and a time.
  The same event must have the same id each time it is read.
- **Go on from the end when nothing matches**, as above, not from `after`. A client whose position
  never moves is told of a gap on every poll once the feed is trimmed past it.
- **Report gaps.** When events after the position are no longer in the feed, return what is left
  with `ClewEventPage.afterGap(...)`, or the client never learns that it missed some. If more is
  waiting after that page, use the constructor: `new ClewEventPage<>(events, next, true, true)`.
- **Handle a position past the end**, as above. A client can hold one from before a table was reset
  or restored, and would otherwise get nothing, and no `truncated`, until the feed had grown past
  it.

`ctx.notBefore()` is the time before which the client wants no events. You may ignore it, as above:
clew drops older events and tells the client. A source that skips them itself must report the gap.

The third type is the position. Use a `Long` or a `String`. A record works too if the application's
`JsonMapper` reads back what it wrote.

### Positions must follow commit order

!!! warning "An identity column or an `updated_at` time loses events"

    Both get their value before the transaction commits. Suppose one transaction takes 41 and
    another takes 42, and 42 commits first. A client that polls now goes on from 42 and never sees
    41. Nothing reports the loss.

A Kafka topic, change data capture and most change feeds are in commit order already. In a table,
let each writer update one counter row and take its position from it, last in its transaction: the
row stays locked until the commit, so every writer waits for the one before. `OrderOutbox` in the
[events example](https://github.com/jwcarman/clew/tree/main/examples/events) does this. The JDBC
store works in the same way, so a table of your own gains nothing over publishing unless you need
the table anyway.

## Choosing a store

**Use JDBC when an event must not be lost.** It is the only store that keeps the event and the
change it reports together.

| | Memory | JDBC | Redis | Kafka | NATS |
|---|---|---|---|---|---|
| Module | none, the default | `clew-event-jdbc` | `clew-event-redis` | `clew-event-kafka` | `clew-event-nats` |
| Needs | nothing | PostgreSQL, MySQL 8.0 or later, MariaDB 10.6 or later, or H2; two tables | Redis 7.0 or later | One topic for each event | NATS 2.11 or later with JetStream; one stream for each event |
| Commits with your data | no | **yes** | no | no | no |
| Shared by several nodes | no | yes | yes | yes | yes |
| An event is lost | at a restart, and when newer ones fill the store | only with the database, when it is published [in the transaction](#in-a-transaction) | if Redis or the process fails just after your commit; at a failover or an eviction | if Kafka or the process fails just after your commit; with the only replica | if NATS or the process fails just after your commit; with the only replica |
| Old events are removed | by clew, and past `clew.events.memory.capacity` | by clew | by clew | by the topic's `retention.ms` | by clew |

Add the module and the Spring Boot starter for its backend: `spring-boot-starter-jdbc` (or
`-data-jpa`), `spring-boot-starter-data-redis` or `spring-boot-starter-kafka`. NATS has
no starter: `clew-event-nats` brings the client. For JDBC:

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-event-jdbc</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-jdbc</artifactId>
</dependency>
```

clew uses the store whose module is present. With several, Redis comes before JDBC, JDBC before
Kafka and Kafka before NATS, so set `clew.events.store` (`memory`, `jdbc`, `redis`, `kafka` or
`nats`) to choose on purpose.
Naming a store whose module is missing fails startup. An `EventStore` bean of your own replaces
them all; `EventStoreContract` in `clew-event-tck` tests it. If its backend can tell its clients of
an append, override `subscribe`, and [push](#push) delivers at once.

**Give each application a prefix of its own when several share a database, Redis, Kafka or
NATS**,
staging and production included: `clew.events.jdbc.table-prefix`, `clew.events.redis.key-prefix`,
`clew.events.kafka.topic-prefix` or `clew.events.nats.subject-prefix`. The stores tell events apart by name only. Two applications with
the same prefix and event name serve each other's events, each under its own access rules, and,
except on Kafka, remove them by the shorter retention.

### JDBC

clew never creates the tables. The module has a script for each database,
`org/jwcarman/clew/event/jdbc/schema-postgresql.sql`, `schema-mysql.sql`, `schema-mariadb.sql` and
`schema-h2.sql`. Apply it with Flyway, Liquibase or by hand, or let Spring Boot run it at every
startup, which the script allows:

```properties
spring.sql.init.mode=always
spring.sql.init.schema-locations=optional:classpath:schema.sql,classpath:org/jwcarman/clew/event/jdbc/schema-postgresql.sql
```

`schema-locations` replaces Spring Boot's default, `schema.sql`: list your own scripts too, as
here, and `clew-task-jdbc`'s if you use it. With `mode=always` your scripts, and a `data.sql`, also
run at every startup.

Without the tables, startup fails and names the script. To name them differently, replace the
prefix `clew_` in the script and set `clew.events.jdbc.table-prefix`, which may include a schema.

!!! warning "MariaDB 11.6.2 or later"

    At its default settings, MariaDB refuses most transactions that publish the same event at the
    same time. Use the `READ COMMITTED` isolation level, or add
    `?sessionVariables=innodb_snapshot_isolation=OFF` to the JDBC URL. clew logs a warning at
    startup until you do.

- **Publishers of one event wait for each other**, from the write just before the commit until the
  commit. This keeps events in commit order. When one hangs before its commit, the others wait,
  each with a connection of the pool. MySQL and MariaDB give up after 50 seconds by default and H2
  after one or two; **PostgreSQL waits without limit**, so set one:
  `spring.datasource.hikari.connection-init-sql=SET lock_timeout = '10s'`. A publisher that gives
  up has its transaction fail. How long the transaction ran before the write does not matter.
  Publishers of different events do not wait for each other.
- **The transaction must belong to the store's `DataSource`.** `JdbcTransactionManager` and
  `JpaTransactionManager` both work. With two data sources, mark the one to use and its transaction
  manager `@Primary`. An event published in a transaction of another manager is committed on its
  own, before that transaction. If the store itself has the wrong manager, startup fails, except on a
  pool with auto-commit off: there every event is lost, and nothing says so.
- **On PostgreSQL, repeatable read and serializable** refuse a transaction that publishes an event
  another one has published since it began. Try it again, as with any serialization failure.
- **A read ends after 30 seconds** (`clew.events.jdbc.read-timeout`): clew asks the database to end
  it. That needs a database that answers. For one that does not, set the driver's network timeout, as
  for any application with a pool: every query would else wait, and keep its connection. For
  PostgreSQL that is `socketTimeout` in the JDBC URL, in seconds. It must be longer than your longest
  query.
- **Do not use read uncommitted**, on any database: clients could miss events.
- **Never delete a row of `clew_event_counter`** or lower its position: clients would miss events.
- **After restoring a backup, raise every counter before the application starts**, or clients miss
  new events and are not told:
  `UPDATE clew_event_counter SET position = position + 1000000`. If you restore the same backup
  again, add more than the last time.

### Redis

The store needs Redis 7.0 or later; Valkey 8 works too. On an older Redis publishing works and
polls fail. Each event is one stream, at `clew:events:<name>` (`clew.events.redis.key-prefix`), and
a Redis Cluster is fine.

Redis can lose events that clew has stored, and a client is not always told:

- Use the eviction policy `noeviction` or a `volatile-*` one. An `allkeys-*` policy can drop a
  whole stream.
- Turn persistence on, or a restart of Redis loses the events.
- A failover to a replica that is behind loses the newest events.

**Set a timeout.** While Redis does not answer, a publisher waits after its commit and keeps its
database connection, for 60 seconds by default. A few of them use up the connection pool, and then
nothing else reaches the database. With this one they wait two seconds; it holds for every Redis
command of the application:

```properties
spring.data.redis.timeout=2s
```

Do not trim the streams yourself (`XTRIM`, or `XADD` with `MAXLEN`): clients would not be told of
the gap.

**For push without delay, the Redis user needs the channels.** Each publish sends an empty message
on the channel `clew:events:<name>`, named like the stream, and a node with an open stream listens
there on one more connection. A user made with `ACL SETUSER` has no channels unless you add them,
here with `&clew:events:*`. Without them events are stored, polled and pushed all the same, up to
`clew.events.push.read-interval` later. A node that may not listen logs a warning, and Spring's
`RedisMessageListenerContainer` an error at each new try, after 1 second at first and every 5
minutes at most.

### Kafka

Create one topic for each event you publish, named `clew.events.<name>`
(`clew.events.kafka.topic-prefix`), with **one partition** and
`message.timestamp.type=LogAppendTime`. clew never creates one, and startup fails when one is
missing or does not fit, or when Kafka does not answer. A `NewTopic` bean is enough:

```java
@Bean
NewTopic incidentOpenedTopic() {
  return TopicBuilder.name("clew.events.incident_opened")
      .partitions(1)
      .replicas(3)
      .config(TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "LogAppendTime")
      .config(TopicConfig.RETENTION_MS_CONFIG, "86400000")
      .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, "2")
      .build();
}
```

- **The topic's `retention.ms` decides how long events are kept**, not clew's retention. clew warns
  at startup when the topic keeps them for a shorter time.
- **Only clew may write to the topic.** Records in another format are skipped with a warning. To
  serve a topic of your own, write a [source](#events-you-already-keep).
- **`cleanup.policy` must be `delete`.**
- **When Kafka is down, publishing is slow.** The publisher waits after its commit, about 40
  seconds at most, before the event is given up and logged, and keeps its database connection
  meanwhile. A few of them use up the connection pool, and then nothing else reaches the database.
  An application that publishes often should wait less, here about five seconds. Set the last two
  together:

    ```properties
    spring.kafka.producer.properties.max.block.ms=2000
    spring.kafka.producer.properties.request.timeout.ms=2000
    spring.kafka.producer.properties.delivery.timeout.ms=5000
    ```

- **clew makes its own Kafka clients** from `spring.kafka.*`. Your `KafkaTemplate` and consumer
  factory customizers do not apply to them.
- **Kafka's client logs two INFO lines each time clew reads the topic**, `Assigned to
  partition(s)` and `Seeking to offset`, which soon fill a log. Turn them off:

    ```properties
    logging.level.org.apache.kafka.clients.consumer.internals.ClassicKafkaConsumer=warn
    ```

- **Redpanda works too.** clew's build runs the event store contract on it as well as on Kafka. Set
  `spring.kafka.bootstrap-servers` to its brokers, and create the topics in the same way.

### NATS

Create one JetStream stream for each event you publish. Its only subject is `clew.events.<name>`
(`clew.events.nats.subject-prefix`), and it needs `allow_direct`; name it as you like. clew never
creates one, and startup fails when one is missing or does not fit, or when NATS does not answer.

Spring Boot does not configure NATS, so declare the connection yourself. Its bean is a good place to
create the streams:

```java
@Bean
Connection nats() throws IOException, InterruptedException, JetStreamApiException {
  Connection connection =
      Nats.connect(new Options.Builder().server("nats://localhost:4222").maxReconnects(-1).build());
  connection.jetStreamManagement().addStream(
      StreamConfiguration.builder()
          .name("incident-opened")
          .subjects("clew.events.incident_opened")
          .allowDirect(true)
          .replicas(3)
          .build());
  return connection;
}
```

- **Keep `maxReconnects(-1)`.** By default the client gives up for good when NATS is away for about
  two minutes, and then nothing is published or polled until the application restarts.
- **Use three replicas in production.** By default a NATS server confirms an event before it has
  forced it to disk, so one that loses power can lose the newest events, and a client is not always
  told. With a single server, set its `sync_interval` to `always`; publishing is then slower.
- **clew removes old events**, by its own retention. If the stream has a `max_age`, a shorter one
  wins, and clew warns at startup. `max_msgs` and `max_bytes` drop events too; clients are told of
  the gap.
- **Only clew may write to the stream.** Messages in another format are skipped with a warning. To
  serve a stream of your own, write a [source](#events-you-already-keep).
- **An event must fit in a message**, 1 MB unless the server's `max_payload` says otherwise. A
  larger one is not stored, and the failure is logged.
- **When NATS does not answer, a publisher waits about two seconds** after its commit, the client's
  connection timeout, and keeps its database connection meanwhile. A `JetStreamOptions` bean with a
  `requestTimeout` changes that; it can also name a JetStream domain or prefix.
- **For push without delay, the NATS user needs one more subject**, to publish and to subscribe:
  `_clew.appended.>`. Each publish sends an empty message to `_clew.appended.clew.events.<name>`,
  and a node with an open stream listens there. Give the subject to no stream. Without the right,
  events are stored, polled and pushed all the same, up to `clew.events.push.read-interval` later,
  but the NATS client logs an error for every event you publish.

## Cursors and keys

A cursor is sealed: a client can neither read nor change it. It belongs to one event, one set of
arguments and one caller (issuer and subject).

A cursor that does not open, whatever the reason, is not an error. The poll or stream starts from
now, with `truncated` true, and the client has missed what was published since its last cursor.

**Set `clew.encryption.active-key` with any store but memory.** Without it the key is new at every
start and different on every node, so each restart is a gap for every client. clew logs a warning
until you set it. [The encryption key](elicitation.md#the-encryption-key) says how to make one, how
to rotate it without a gap, and what to do after a leak.

## Retention and poll interval

clew keeps an event for `clew.events.retention`, one hour by default, and asks clients to poll
every `clew.events.poll-interval`, 30 seconds by default. `retention` and `pollInterval` on
`@ClewEvent` set them for one event.

Choose the retention by how long a client may be away and still catch up. A client that stays away
longer gets `truncated` and the events that are left. A retention shorter than two poll intervals
fails startup, and so does one on an event with a source.

A client may also send `maxAgeMs` to skip events older than that. For a published event, retention
and `maxAgeMs` both count from when clew stored it, not from its own timestamp.

## Push

A client that keeps an `events/stream` request open gets each event as it comes. Push is on whenever
events are; `clew.events.push.enabled=false` turns it off. The declaration, the filter, the access
bean and the store are the ones a poll uses.

`events/list` gives an event that clew stores as `"delivery": ["poll", "push"]`. An event from a
[source](#events-you-already-keep) is `["poll"]`, and a stream of it gets -32026.

Over HTTP the answer is a Server-Sent Events response that stays open; over stdio each message is a
line. To see one, copy the `curl -N` command from the [events
example](https://github.com/jwcarman/clew/tree/main/examples/events#keep-a-stream-open). The client
gets:

| Message | When |
|---|---|
| `notifications/events/active` | First, when the stream is open. Again, with `truncated` true, if the client may have missed events |
| `notifications/events/event` | For each event, with the id, time and data a poll would give |
| `notifications/events/heartbeat` | When nothing else was sent for `heartbeatMs`: 30 seconds (`clew.events.push.heartbeat`), or less if the client asked for less, down to 5 seconds |
| `notifications/events/error` | When a bean of yours fails, or the store while the client catches up. The stream stays open and clew tries again, after 1 second at first and every 30 at most |
| `notifications/events/terminated` | When the caller may no longer subscribe. The result follows |
| The result | When the stream ends |

`active`, `event` and `heartbeat` carry a cursor. The client goes on from the last one with another
stream or with a poll, on any node that shares the store and the
[encryption key](#cursors-and-keys), and misses nothing that the store still has. An `active` with
`truncated` true may carry the cursor from before the gap; the next event has a newer one.

**With Redis and NATS an event arrives at once**, on every node: the store tells the nodes that have a
stream of it. When many come one after the other, a node reads them together, every 50 milliseconds at
most, so each may arrive that much later. It needs [a right on Redis](#redis) and [on NATS](#nats)
that a restricted user may not have.

**With every other store it arrives within a second.** While a node has a stream of an event, it
reads that event's log every `clew.events.push.read-interval`, one second by default. That is one
small query for each event name, or two with Kafka, whatever the number of streams. A node with
Redis or NATS does the same, because a message to it can get lost: the event then comes with the
next read.

**When the store is down, an open stream goes quiet.** It still gets its heartbeats. clew logs a
warning and tries again, after 1 second at first and every 30 at most, and what was published
meanwhile then arrives.

**A client that comes back soon costs the store nothing.** While a node has a stream of an event, it
keeps the newest events in memory, about `clew.events.push.buffer-size` (4 MB) for each event name. A
stream that opens with a recent cursor, or is a little slow, goes on from there. Events past their
retention, or older than the client's `maxAgeMs`, are never served from memory.

At worst a node needs that size times the number of event names with an open stream, and about twice
that if the payloads have text outside Latin-1: 50 event names take 200 MB, or 400 MB. If you have
many event names and a small heap, lower it. With 0 a node keeps only what it read last, which are up
to 500 events of each name; it keeps those whatever the size is.

### When a stream ends

- **After an hour**, `clew.events.push.max-duration`, less up to a tenth at random, so that not all
  clients come back at once.
- **When the caller's access token expires**, if that comes first. The client comes back with a new
  token.
- **When the access bean refuses the caller**, after `terminated`. The bean runs again at each
  heartbeat interval. It sees the caller as they were when the stream opened, so a role removed at
  the identity provider goes unseen until the stream ends. If an hour is too long for that, lower
  `max-duration`.
- **When the server stops.**
- **When the client has gone**, once a write to it fails. That takes at most about two heartbeats if
  the client closed its connection, since the first write after that still succeeds. One that
  vanished without closing it, as when its machine lost power, can keep its place until
  `max-duration`.

When a client drops its connection, Spring may now and then log a warning from
`DefaultHandlerExceptionResolver`: `HttpMessageNotWritableException`, with `text/event-stream` as the
content type. It is harmless. The web server tries to write an error page into a stream that has
already ended, and clew has released everything the stream held.

clew knows when a token expires if it is a JWT and you use [`clew-oauth2`](security.md). For any
other credential, only `max-duration` ends the stream, unless a `ClewIdentityResolver` bean of yours
overrides `credentialExpiry`. This one does it for opaque tokens:

```java
@Component
public class IntrospectedCaller implements ClewIdentityResolver {

  private final ClewIdentityResolver byName = ClewIdentityResolver.fromUserPrincipal();

  @Override
  public ClewIdentity resolve(HttpServletRequest request) {
    return byName.resolve(request);
  }

  @Override
  public Optional<Instant> credentialExpiry(HttpServletRequest request) {
    return request.getUserPrincipal() instanceof BearerTokenAuthentication caller
        ? Optional.ofNullable(caller.getToken().getExpiresAt())
        : Optional.empty();
  }
}
```

### Running it

- **After a restart, clients catch up a few at a time.** They all come back at once, the node's memory
  is empty, and those that have missed events must read the store. At most four streams on a node do
  so at the same time (`clew.events.push.max-catch-ups`), so that they do not take every connection of
  a JDBC pool from your tools. The others are open meanwhile: each gets its `active` and its
  heartbeats, and its events when its turn comes. If it has missed events that the store no longer
  has, a second `active` with `truncated` true says so then.
- **Leave connections for everything else.** Over HTTP/1.1 every stream holds a connection. Tomcat
  accepts 8192 (`server.tomcat.max-connections`), and a node keeps at most 4000 streams
  (`clew.events.push.max-streams`). To allow more streams, raise both. Over HTTP/2
  (`server.http2.enabled=true`) the streams of one client share a connection, up to 100 at a time.
- **A proxy must wait longer than the heartbeat.** One that closes a quiet connection after 30
  seconds or less cuts off quiet streams. Give it more time, or set `clew.events.push.heartbeat` well
  below what it allows; no client gets a longer heartbeat than that. In nginx the time is
  `proxy_read_timeout`, 60 seconds unless you set it, which the default heartbeat fits. The proxy
  must not buffer the response either; clew sends `X-Accel-Buffering: no`, which nginx obeys.
- **A client that has stopped reading can hold up a graceful stop.** The other streams end at once
  with their results. For one that does not read, clew waits 5 seconds, and the web server then up to
  `spring.lifecycle.timeout-per-shutdown-phase`, 30 seconds by default. You can lower that, but it is
  also the time running tool calls have to finish. While the server runs, such a stream ends once a
  write has waited for `server.tomcat.connection-timeout`, 60 seconds unless you set it.
- **With `server.shutdown=immediate`** the last result may not reach the client. It loses no event: it
  goes on from its last cursor.
- **Boot's `http.server.requests` counts a stream as one long request**, once it ends. For how long
  requests take, use clew's own metric: see [Event streams](observability.md#event-streams).

## Limits

| Limit | Default | Property |
|---|---|---|
| Events in one poll, when the client does not say | 100 | `clew.events.default-max-events` |
| Events in one poll, whatever the client asks for | 1000 | `clew.events.max-events` |
| Stored events one poll reads, matching or not | 10,000 | `clew.events.scan-limit` |
| Events of one name kept in memory | 10,000 | `clew.events.memory.capacity` |
| Streams open on one node | 4000 | `clew.events.push.max-streams` |
| Streams of one caller open on one node | 100 | `clew.events.push.max-streams-per-caller` |
| Streams that read the store at the same time on one node | 4 | `clew.events.push.max-catch-ups` |
| Newest events of one event name in the memory of one node | about 4 MB | `clew.events.push.buffer-size` |

A client that sends a larger `maxEvents` gets the most it may have, not an error. A poll that stops
at a limit says `hasMore`, and the next one goes on from there; one that reached the scan limit may
have no events at all. So a narrow filter over a busy event costs many reads. If most clients want
one team's events, split the event by its name rather than raise the limit.

A stream over either limit is refused with -32025, and the client can poll instead.

**Without authentication, one client can take every stream place on a node.** Anonymous callers
cannot be told apart, so only `max-streams` applies to them. The node itself is protected, but the
others have to poll until places are free.

[Configuration](../configuration.md#events) lists every property. Which errors a client gets:

| Code | Message | When |
|---|---|---|
| -32602 | what is wrong | The arguments do not match the schema, or another param has the wrong type |
| -32020 | what is wrong | Over HTTP, the `Mcp-Method` or `Mcp-Name` header is missing or does not match the body |
| -32023 | `Event not found` | There is no such event, or it is hidden from the caller |
| -32024 | `Forbidden` | An access bean, a predicate or a source refused the caller |
| -32025 | `Resource exhausted` | Too many streams are open; `data` has the limit |
| -32026 | `Unsupported` | The client asked for a stream of an event with a source, for a stream while push is off, or for webhook delivery; `data` names it |
| -32603 | `Internal error` | A bean threw something else, or the store failed; the log has the cause |

## Changing an event's record

Stored events are read with the record as it is now. **Add only optional components, or give the
event a new name.** An optional component is an `Optional` or a `@Nullable` one; it is empty in the
events stored before.

Do not rename, retype or remove a component, or remove an enum constant. With a source, the same
goes for the position's type.

clew removes old events only of the names it knows. After you rename or remove an event, delete the
old one's: its rows in `clew_event`, but not its row in `clew_event_counter`, or its Redis stream or
Kafka topic.

**A stored event that no longer reads is skipped, and the client is not told**: `truncated` stays
false. The server logs a warning,
`Event 'incident_opened': skipped stored event '...', which no longer reads as ...`.

During a rolling deployment old nodes read the events of new ones, so a new enum constant can cause
this too. Deploy the constant to every node first, and only then a version that publishes it.

## Sensitive data

Events are stored in plain text, in every store. Turn on the encryption of your database, Redis or
Kafka. Better, publish ids and let a tool, with its own access check, give the details.

## Not supported yet

- **Webhook delivery** (`events/subscribe`, `events/unsubscribe`).
- **Push of an event with a source.** Clients poll it.
- **Telling a client that the list of events changed.** The list is fixed at startup.
- **Event arguments in `Mcp-Param-*` headers**, as [tools](tools.md) have.
