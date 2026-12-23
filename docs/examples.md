# Examples

Nine runnable apps under `examples/` in the repository. Each has its own README and tests, and all
but events and everything have a requests file to send by hand. They are built with the repo but not
published. Build the clew modules an example needs once with
`./mvnw install -DskipTests -DskipITs -pl examples/<name> -am`, then run it from its directory. The
[guides](guides/getting-started.md) explain what each one shows.

| Example | Shows | Port | Needs |
|---------|-------|------|-------|
| [http](https://github.com/jwcarman/clew/tree/main/examples/http) | Tools, steps, elicitation, resources, a prompt | 8093 | nothing |
| [tasks](https://github.com/jwcarman/clew/tree/main/examples/tasks) | A `@ClewTask` on a memory, Redis or PostgreSQL store | 8094 | Docker for Redis and PostgreSQL |
| [secured](https://github.com/jwcarman/clew/tree/main/examples/secured) | OAuth2 resource server, Keycloak, `@PreAuthorize` | 8095 | Docker |
| [stdio](https://github.com/jwcarman/clew/tree/main/examples/stdio) | A server a client launches as a subprocess | none | nothing |
| [observability](https://github.com/jwcarman/clew/tree/main/examples/observability) | Spans, metrics and logs in Grafana (OTel semconv) | 8097 | Docker |
| [apps](https://github.com/jwcarman/clew/tree/main/examples/apps) | An MCP Apps view: a trail card with an app-only tool | 8099 | nothing (Node.js to rebuild the view) |
| [skills](https://github.com/jwcarman/clew/tree/main/examples/skills) | A skill from `skills/`, pointed at by the server's instructions | 8100 | nothing |
| [events](https://github.com/jwcarman/clew/tree/main/examples/events) | Events: one published, one read from an outbox, on a memory, PostgreSQL, Redis, Kafka or NATS store | 8101 | nothing; Docker for PostgreSQL, Redis, Kafka and NATS |
| [everything](https://github.com/jwcarman/clew/tree/main/examples/everything) | Every feature, as a container | 8080 in the container | Docker |

## http

Trailhead, a small trail guide, over Streamable HTTP: a validated tool, a tool that journals its
steps, a tool that asks the user a question, two resources and a prompt.

```shell
cd examples/http
../../mvnw spring-boot:run
```

Requests: `requests.http`.

## tasks

A long-running survey tool as an MCP task. The same code runs on all three stores; a Spring profile
picks one, and Boot's Compose support starts Redis or PostgreSQL for you.

| Store | Command |
|-------|---------|
| memory | `../../mvnw spring-boot:run` |
| Redis | `../../mvnw spring-boot:run -Dspring-boot.run.profiles=redis` |
| PostgreSQL | `../../mvnw spring-boot:run -Dspring-boot.run.profiles=jdbc` |

Requests: `requests.http`.

## secured

An OAuth2 resource server with Keycloak and Spring's `@PreAuthorize`: a hiker sees fewer tools than
a ranger, and a task runs as the ranger who started it. `spring-boot:run` starts Keycloak through
Compose and stops it on exit.

```shell
cd examples/secured
../../mvnw spring-boot:run
```

Requests: `requests.http` (it fetches the tokens itself).

## stdio

The same handlers over standard input and output, with the logs on standard error.

```shell
./mvnw package -DskipTests -pl examples/stdio -am
cd examples/stdio
cat requests.jsonl | java -Xlog:disable -Xlog:all=warning:stderr -jar target/example-stdio.jar
```

Requests: `requests.jsonl`, one JSON-RPC request per line.

## observability

A server whose spans, metrics and logs go over OTLP to Grafana's otel-lgtm stack, which Boot's
Compose support starts. A provisioned dashboard, "clew MCP", shows them by the OpenTelemetry MCP
semantic conventions' names; with `trailhead.traffic.enabled` the app sends itself traffic.

```shell
cd examples/observability
../../mvnw spring-boot:run -Dspring-boot.run.arguments=--trailhead.traffic.enabled=true
```

Then open <http://localhost:3000> and the "clew MCP" dashboard. Requests: `requests.http`.

## apps

Trailhead trail cards: `show_trail` links to an [MCP Apps](guides/apps.md) view, `ui://trail`,
that draws a trail's distance, climb and elevation profile; the view calls the app-only
`compare_trails` to overlay a second trail. Every other client reads a one-line summary. The README
shows how to open the card in basic-host.

```shell
cd examples/apps
../../mvnw spring-boot:run
```

Requests: `requests.http`.

## skills

Trailhead trip planning: one [skill](guides/skills.md), `trip-planning`, served from the app's
own `src/main/resources/skills/` with no configuration, and a `find_trails` tool it tells the agent
how to use. The server's instructions point at `skill://trip-planning/SKILL.md`. DevTools is an
optional dependency, so a skill edit restarts the app; run it with `clew.skills.ttl=0` while you
write one:

```shell
cd examples/skills
../../mvnw spring-boot:run -Dspring-boot.run.arguments=--clew.skills.ttl=0
```

Requests: `requests.http`.

## events

Trailhead operations: two [events](guides/events.md). `incident_opened` is published by the app and
kept by clew, so a client can poll it or have it pushed; `order_shipped` is read from the app's own
outbox table. HTTP Basic users show who may subscribe to what. The same code runs on all five stores:

```shell
cd examples/events
../../mvnw spring-boot:run
```

That keeps events in memory. The profiles `jdbc`, `redis`, `kafka` and `nats` keep them in a container; the
README has the commands to start each, and `curl` requests to try.

## everything

Every feature in one server, a labyrinth, as two native container images: one over Streamable HTTP
and one over stdio. [Try clew in a minute](try-clew.md) shows how to run them from an MCP client
and what to try.

```shell
docker run -p 127.0.0.1:8080:8080 ghcr.io/jwcarman/clew-everything
```

Its README says how to build and test the images yourself, and how to run the apps on the JVM.
Its skill, the labyrinth guide, lives in the shared `everything-core` library under
`labyrinth-skills/`, and each app opts in with
`clew.skills.locations=classpath*:labyrinth-skills/`: the [jar rule](guides/skills.md#the-jar-rule)
in practice.

## Ports

| Port | Used by |
|------|---------|
| 8093 | http |
| 8094 | tasks |
| 8095 | secured |
| 8096 | Keycloak (secured) |
| 8097 | observability |
| 8098 | everything, on the JVM and in its tests |
| 8099 | apps |
| 8100 | skills |
| 8101 | events |
| 3000 | Grafana (observability) |
| 6390 | Redis (tasks, `redis` profile) |
| 5442 | PostgreSQL (tasks, `jdbc` profile) |
| 5432, 6379, 9092, 4222 | PostgreSQL, Redis, Kafka, NATS (events, `jdbc`, `redis`, `kafka` and `nats` profiles) |

## Tests

`./mvnw -Pci verify` runs every example's fast tests. The Docker-backed integration tests (Redis,
PostgreSQL, Kafka, NATS, Keycloak) are skipped there; run them with `-Dexamples.skipITs=false`, as the
Examples workflow does.
