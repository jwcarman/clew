# Example: events

Trailhead operations: two MCP events that a client follows. The application publishes
`incident_opened` with Spring's `ApplicationEventPublisher`, and clew keeps it, so a client can poll
it or have it pushed. `order_shipped` is already kept by the application, in an outbox table, so a
`ClewEventSource` reads it from there, and a client polls it. Events are **beta** and off until
`clew.events.enabled=true`.

## Run it

The default profile needs only Java: events are kept in memory and the outbox is an in-memory H2.
From the root of a fresh clone, build the clew modules this example needs once, then run it:

```shell
./mvnw install -DskipTests -DskipITs -pl examples/events -am
cd examples/events
../../mvnw spring-boot:run
```

The server listens on <http://localhost:8101/mcp>. It takes HTTP Basic, with three users whose
password is `local-only` (committed on purpose, for this demo only):

| User | Role `ONCALL` | Team |
|---------|-----|------------|
| `alice` | yes | `payments` |
| `bob` | yes | `search` |
| `carol` | no | `payments` |

## Try it

You need `curl` and `jq`. This function sends one MCP request and prints its result or its error,
without the server's `_meta`. It is used as `mcp <user> <method> <name, or ""> <params>`, where
each of the params is followed by a comma:

```shell
mcp() {
  curl -s http://localhost:8101/mcp -u "${1}:local-only" \
    -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
    -H 'MCP-Protocol-Version: 2026-07-28' -H "Mcp-Method: $2" -H "Mcp-Name: $3" \
    -d '{"jsonrpc":"2.0","id":1,"method":"'"$2"'","params":{'"$4"'
         "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                  "io.modelcontextprotocol/clientCapabilities":{}}}}' |
    jq -c '(.result // .error) | del(._meta, .resultType, .data)'
}
```

List the events:

```shell
mcp alice events/list "" "" | jq -c '.events[] | {name, delivery}'
```

```text
{"name":"incident_opened","delivery":["poll","push"]}
{"name":"order_shipped","delivery":["poll"]}
```

A first poll, with a null cursor, starts from now: it returns no events, only the cursor.

```shell
incidents='"name":"incident_opened","arguments":{"team":"payments"},'
first=$(mcp alice events/poll incident_opened "$incidents"'"cursor":null,')
echo "$first"
cursor=$(echo "$first" | jq -r .cursor)
```

```text
{"events":[],"cursor":"AkZBpL5Cif9J…","truncated":false,"hasMore":false,"nextPollMs":30000}
```

Open an incident (the tool publishes the event), then poll from that cursor:

```shell
mcp alice tools/call open_incident '"name":"open_incident","arguments":{
  "incidentId":"INC-42","team":"payments","severity":"HIGH","summary":"DB down"},'
mcp alice events/poll incident_opened "$incidents"'"cursor":"'"$cursor"'",'
```

```text
{"content":[{"type":"text","text":"Opened INC-42"}]}
{"events":[{"eventId":"01a29fae-d2ec-77d3-9ff4-fc5b4df45078","name":"incident_opened","timestamp":"2026-12-22T21:36:04.333Z","data":{"incidentId":"INC-42","team":"payments","severity":"HIGH","summary":"DB down"}}],"cursor":"AkZBpL5Cif9J…","truncated":false,"hasMore":false,"nextPollMs":30000}
```

Bob is on call, but not for that team, and Carol is not on call:

```shell
mcp bob events/poll incident_opened "$incidents"'"cursor":null,'
mcp carol events/poll incident_opened "$incidents"'"cursor":null,'
```

```text
{"code":-32024,"message":"Forbidden"}
{"code":-32024,"message":"Forbidden"}
```

A cursor belongs to one event, one set of arguments and one caller. Anyone else, or other
arguments, starts again from now and is told that events may have been missed (`truncated`):

```shell
mcp bob events/poll incident_opened \
  '"name":"incident_opened","arguments":{"team":"search"},"cursor":"'"$cursor"'",'
```

```text
{"events":[],"cursor":"AkZBpL5Cif9J…","truncated":true,"hasMore":false,"nextPollMs":30000}
```

Orders come from the outbox, and a customer, here a signed-in user, follows only their own. Ship
one for Alice and one for Bob: Alice gets hers, and Bob is refused when he asks for hers.

```shell
orders='"name":"order_shipped","arguments":{"customerId":"alice"},'
cursor=$(mcp alice events/poll order_shipped "$orders"'"cursor":null,' | jq -r .cursor)
mcp alice tools/call ship_order '"name":"ship_order","arguments":{"orderId":"A-1","customerId":"alice"},'
mcp alice tools/call ship_order '"name":"ship_order","arguments":{"orderId":"B-1","customerId":"bob"},'
mcp alice events/poll order_shipped "$orders"'"cursor":"'"$cursor"'",'
mcp bob events/poll order_shipped "$orders"'"cursor":null,'
```

```text
{"content":[{"type":"text","text":"Shipped A-1"}]}
{"content":[{"type":"text","text":"Shipped B-1"}]}
{"events":[{"eventId":"shipment-1","name":"order_shipped","timestamp":"2026-12-22T21:36:04.715242Z","data":{"orderId":"A-1","customerId":"alice"}}],"cursor":"AkZBpL5Cif9J…","truncated":false,"hasMore":false,"nextPollMs":30000}
{"code":-32024,"message":"Forbidden"}
```

### Keep a stream open

Instead of polling, a client can keep one request open and get each incident as it comes. `curl -N`
prints the messages as they arrive. Run it in a second terminal:

```shell
curl -sN http://localhost:8101/mcp -u alice:local-only \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: events/stream' -H 'Mcp-Name: incident_opened' \
  -d '{"jsonrpc":"2.0","id":2,"method":"events/stream","params":{
        "name":"incident_opened","arguments":{"team":"payments"},"cursor":null,
        "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                 "io.modelcontextprotocol/clientCapabilities":{}}}}'
```

Then open an incident in the first:

```shell
mcp alice tools/call open_incident '"name":"open_incident","arguments":{
  "incidentId":"INC-43","team":"payments","severity":"HIGH","summary":"Queue stuck"},'
```

The stream says that it is open, gives the incident about a second later, and sends a heartbeat
when it has been quiet for 30 seconds (cursors shortened):

```text
event: message
data: {"jsonrpc":"2.0","method":"notifications/events/active","params":{"cursor":"ApcHiEoHciIT…","truncated":false,"heartbeatMs":30000,"_meta":{"io.modelcontextprotocol/subscriptionId":2}}}

event: message
data: {"jsonrpc":"2.0","method":"notifications/events/event","params":{"eventId":"01a2a478-94a1-7297-9d6a-74da78ed0ce1","name":"incident_opened","timestamp":"2026-12-23T19:54:55.521Z","data":{"incidentId":"INC-43","team":"payments","severity":"HIGH","summary":"Queue stuck"},"cursor":"ApcHiEoHciIT…","_meta":{"io.modelcontextprotocol/subscriptionId":2}}}

event: message
data: {"jsonrpc":"2.0","method":"notifications/events/heartbeat","params":{"cursor":"ApcHiEoHciIT…","_meta":{"io.modelcontextprotocol/subscriptionId":2}}}
```

Ctrl+C closes it. To miss nothing, poll or open the next stream from the last cursor.

## What is where

| File | What it shows |
|------|---------------|
| `IncidentOpened`, `IncidentSubscription` | A published event and its arguments. `team` is required, `severity` is optional. |
| `AtLeastAsSevere` | A filter of your own: a `ClewEventPredicate` that reads `severity` as "this or worse". Without one, clew compares each argument by equality with the event's component of the same name. |
| `IncidentOpenedAccess`, `Teams` | Who may subscribe: `@PreAuthorize` on `ClewEventAccess.allows`, which reads the arguments. So the event is still listed to everyone, and a poll or a stream is refused with -32024. |
| `IncidentTools` | Publishing with `ApplicationEventPublisher`. |
| `OrderShipped`, `OrderShippedSource` | An event the application keeps: the source gives its end (`head`) and reads after a position. |
| `OrderOutbox`, `schema.sql` | The outbox. A position must follow commit order, or a poller can miss a row committed late, so each writer locks one counter row. |
| `SecurityConfig.orderShippedAccess` | Access in plain code: a customer follows their own orders only. |
| `SecurityConfig` | HTTP Basic, to need nothing else. A real server is usually an OAuth2 resource server: see [`examples/secured`](../secured/README.md). |

The two tools stand in for your application: any signed-in user can open an incident for any team.

## Keep events in a store

The `jdbc`, `redis`, `kafka` and `nats` profiles keep published events in PostgreSQL, Redis, Kafka or
NATS, so they survive a restart and every node sees them. Cursors are sealed with a key that is new at each
start unless you set one, and a durable store logs a warning until you do:

```shell
export CLEW_ENCRYPTION_ACTIVEKEY="$(openssl rand -base64 32)"
```

**PostgreSQL** holds the events and the outbox. The app creates both sets of tables at startup, by
running `schema.sql` and clew's `schema-postgresql.sql` (`application-jdbc.properties`); clew itself
never creates a table.

```shell
docker run -d --name events-postgres -p 127.0.0.1:5432:5432 \
  -e POSTGRES_DB=events -e POSTGRES_USER=events -e POSTGRES_PASSWORD=events postgres:17-alpine
../../mvnw spring-boot:run -Dspring-boot.run.profiles=jdbc
```

**Redis** needs no setup:

```shell
docker run -d --name events-redis -p 127.0.0.1:6379:6379 redis:8-alpine
../../mvnw spring-boot:run -Dspring-boot.run.profiles=redis
```

**Kafka** needs a topic for each published event, `clew.events.<name>`, with one partition and
`LogAppendTime`. clew never creates one, and startup fails if it is missing. The broker takes a few
seconds to start, so run the second command again if it cannot connect yet:

```shell
docker run -d --name events-kafka -p 127.0.0.1:9092:9092 apache/kafka:4.4.0
docker exec events-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 \
  --create --topic clew.events.incident_opened --partitions 1 \
  --config message.timestamp.type=LogAppendTime
../../mvnw spring-boot:run -Dspring-boot.run.profiles=kafka
```

**NATS** needs a stream for each published event, with the subject `clew.events.<name>` and
`allow_direct`. clew never creates one; the app does, in `NatsConfig`:

```shell
docker run -d --name events-nats -p 127.0.0.1:4222:4222 nats:2.15.4 -js
../../mvnw spring-boot:run -Dspring-boot.run.profiles=nats
```

With `redis`, `kafka` and `nats` the outbox stays in the in-memory H2 and is lost on restart. A real outbox
must be durable, a table in your own database: after a lost one, positions and ids start again, so a
client misses shipments or drops them as duplicates. `docker rm -f events-postgres` (or `-redis`,
`-kafka`, `-nats`) removes a container.

An application that uses one store declares only that store's module (`clew-event-jdbc`,
`clew-event-redis`, `clew-event-kafka` or `clew-event-nats`) and can leave `clew.events.store` out. With none, events
are kept in memory.

## Tests

`../../mvnw test` runs `EventsExampleTest` with the default profile. It needs no Docker.
`JdbcEventsIT`, `RedisEventsIT`, `KafkaEventsIT` and `NatsEventsIT` run the same tests over each store in a
Testcontainers container:

```shell
../../mvnw verify -Dexamples.skipITs=false
```

`native-acceptance.sh --leg events`, at the root of the repo, builds a native image for each store
(Spring AOT fixes the store at build time: `-Dnative.store`) and runs the tests against it.

## Use it outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
take the standalone `pom.xml` in [`examples/http`](../http/README.md#use-it-outside-this-repo), with
clew 0.4.0 or later, and add `spring-boot-starter-security`, `spring-boot-starter-jdbc` and `h2`, and
the store module you use with its Spring Boot starter.
