# Example: tasks

Trailhead surveys: a tool that takes a while, run as an MCP task. The client gets a task id at
once and polls for the report, and the task lives in a store you choose: memory, Redis or
PostgreSQL. The same code runs on all three. Only a profile changes.

## Run it

From the root of a fresh clone, build the clew modules this example needs once:

```shell
./mvnw install -DskipTests -pl examples/tasks -am
cd examples/tasks
```

Then pick a store. The server listens on <http://localhost:8094/mcp> in every case.

| Store | Command | Needs |
|-------|---------|-------|
| memory | `../../mvnw spring-boot:run` | nothing |
| Redis | `../../mvnw spring-boot:run -Dspring-boot.run.profiles=redis` | Docker |
| PostgreSQL | `../../mvnw spring-boot:run -Dspring-boot.run.profiles=jdbc` | Docker |

The Redis and PostgreSQL runs start their service for you. `spring-boot-docker-compose` reads
`compose.yaml`, starts the service of the active profile (Redis on port 6390, PostgreSQL on
5442), points the app's connection at it, and stops it when the app exits.

Each run logs one warning: the app has no `clew.replay.active-key`, so it seals request state
with a key it generates at startup. Tasks need no key, but a tool that takes a `ClewContext` can
also elicit, and the key is what lets a waiting request survive a restart. Set one with
`openssl rand -base64 32` for real use.

## What survives a restart

On memory, every task is lost when the app stops. On Redis and PostgreSQL a finished task is
kept until its ttl, and any app on the same store can read it: `RedisTasksIT` and `JdbcTasksIT`
start a second app on the same container and fetch a finished task with `tasks/get`. Compose stops
a service when the app exits but keeps its data, so the same holds across your own restarts. What
happens to a task that is still running when a node is lost is in the
[Durable tasks](../../README.md#durable-tasks) section of the clew README.

Try it: start a survey (`requests.http`), stop the app, start it again on the same store and run
`tasks/get` with the saved `taskId`. On memory it is gone; on Redis and PostgreSQL it is still
there.

## The pom, outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
use `spring-boot-starter-parent` 4.2.1 and import `clew-bom`. These are the dependencies:

```xml
<dependencies>
  <dependency>
    <groupId>org.jwcarman.clew</groupId>
    <artifactId>clew-streamable-http-spring-boot-starter</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-webmvc</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-validation</artifactId>
  </dependency>

  <!-- The stores. You need only the one you use. -->
  <dependency>
    <groupId>org.jwcarman.clew</groupId>
    <artifactId>clew-task-redis</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
  </dependency>
  <dependency>
    <groupId>org.jwcarman.clew</groupId>
    <artifactId>clew-task-jdbc</artifactId>
  </dependency>
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-jdbc</artifactId>
  </dependency>
  <dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <scope>runtime</scope>
  </dependency>

  <!-- Starts the services in compose.yaml on spring-boot:run. -->
  <dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-docker-compose</artifactId>
    <scope>runtime</scope>
    <optional>true</optional>
  </dependency>
</dependencies>
```

With both store modules on the classpath, `clew.tasks.store` has to name the store. With only one
of them, it is chosen for you.

## How the store is chosen

`application.properties` sets `clew.tasks.store=memory`, turns Compose off, and excludes
`DataSourceAutoConfiguration` (no database is configured on the memory run, and the JDBC starter
would otherwise fail looking for one). `application-redis.properties` and
`application-jdbc.properties` each set `clew.tasks.store`, turn Compose on and name the Compose
profile. The `jdbc` profile also clears the exclusion and sets `spring.liquibase.enabled=false`:
clew's task table is created by migratory, and Boot's own Liquibase would look for a changelog of
yours. Compose supplies the connection, so there is no `spring.data.redis.*` or
`spring.datasource.*` setting anywhere.

## What the handlers show

| File | What it shows |
|------|---------------|
| `SurveyTools.surveyTrail` | `@ClewTask` on a tool. It runs until its first `ctx.step`, then the client receives a task. Each checkpoint is one journaled step, so a replay skips the finished ones. `ctx.progress` reports how far along it is, to a client that sent a progress token. `@Positive @Max(10)` bounds the checkpoints. |
| `SurveyTools.trailStatus` | An ordinary tool next to the task tool: it answers in the same request. |

A client has to declare the tasks extension (`io.modelcontextprotocol/tasks` under
`clientCapabilities.extensions` in `_meta`) to get a task. Without it `survey_trail` runs inside
the call, like any other tool.

## Try it

`requests.http` has the requests in the order of the tests: start a survey, poll it with
`tasks/get`, a validation error (`checkpoints` over 10) and `trail_status`. In IntelliJ IDEA choose the `dev`
environment (`http-client.env.json` sets the port to 8094). The first request saves the
`taskId` for the second.

A task reply looks like this (`pollIntervalMs` says how often to poll):

```json
{"resultType":"task","taskId":"q27niEONI0O9iq0E-RlbLQ","status":"working","ttlMs":3600000,"pollIntervalMs":1000}
```

A completed `tasks/get` has `result` holding the tool's result: its `structuredContent` is the
`SurveyReport` (`trailId`, `checkpoints`, `notes`).

## Tests

- `MemoryTasksTest` runs with the default profile and needs nothing: `../../mvnw test`.
- `RedisTasksIT` and `JdbcTasksIT` run the same scenarios against a Testcontainers Redis and
  PostgreSQL (`@ServiceConnection`), with Compose off. They need Docker, and are skipped unless
  you pass `-Dexamples.skipITs=false` to `verify`:

  ```shell
  ../../mvnw verify -Dexamples.skipITs=false
  ```

On macOS every run, memory and PostgreSQL included, logs a Netty warning about
`MacOSDnsServerAddressStreamProvider`. It comes from the platform-specific Netty resolver that
Lettuce can use (the Redis client is on the classpath whichever store runs), and it is harmless;
Linux does not log it.
