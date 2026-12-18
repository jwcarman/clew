<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo/lockup-dark.svg">
    <img alt="clew" src="docs/assets/logo/lockup.svg" width="420">
  </picture>
</h1>

[![CI](https://github.com/jwcarman/clew/actions/workflows/maven.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/maven.yml)
[![Conformance](https://github.com/jwcarman/clew/actions/workflows/conformance.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/conformance.yml)
[![Maven Central](https://img.shields.io/maven-central/v/org.jwcarman.clew/clew-streamable-http-spring-boot-starter)](https://central.sonatype.com/namespace/org.jwcarman.clew)
[![Javadoc](https://img.shields.io/badge/javadoc-API-blue)](https://jwcarman.org/clew/api/latest/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Java](https://img.shields.io/badge/dynamic/xml?url=https://raw.githubusercontent.com/jwcarman/clew/main/pom.xml&query=//*[local-name()='java.release']/text()&label=Java&color=orange)](https://github.com/jwcarman/clew/blob/main/pom.xml)
[![CodeQL](https://github.com/jwcarman/clew/actions/workflows/codeql.yml/badge.svg)](https://github.com/jwcarman/clew/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/jwcarman/clew/badge)](https://scorecard.dev/viewer/?uri=github.com/jwcarman/clew)

[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=sqale_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Reliability Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=reliability_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=security_rating)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=jwcarman_clew&metric=coverage)](https://sonarcloud.io/summary/new_code?id=jwcarman_clew)

Durable MCP servers for Spring Boot.

Clew is a from-scratch Spring Boot framework for building
[Model Context Protocol](https://modelcontextprotocol.io) servers. It targets MCP
2026-07-28, Java 25 and Spring Boot 4. It is pre-1.0 and under active development.

**Status:** nothing is released yet. Over Streamable HTTP, clew serves tools, prompts,
resources, resource templates and completions, with progress notifications and cancellation. A
handler can ask the user a question mid-call (elicitation) and run journaled steps that replay
safely. Long-running tasks (the `io.modelcontextprotocol/tasks` extension) run on one node with
the default in-memory store, or on many nodes with a Redis or JDBC store (see
[Durable tasks](#durable-tasks)). Nothing caps the number of tasks or the concurrent tasks per
principal, so put task tools behind authentication or rate limiting. The other pieces of the
roadmap are still to come.

## Modules

| Module | Purpose |
|---|---|
| `clew-bom` | Bill of materials for version alignment |
| `clew-api` | The user-facing contract: what a server author writes against |
| `clew-model` | Protocol data model; public API: tools return its content types, built with its static factories |
| `clew-engine` | Protocol engine (internal) |
| `clew-http` | Streamable HTTP transport (internal) |
| `clew-spring-boot-autoconfigure` | Spring Boot auto-configuration (internal) |
| `clew-streamable-http-spring-boot-starter` | The one dependency to add |
| `clew-task-redis` | Redis `TaskStore`; public API: `RedisTaskStore` |
| `clew-task-jdbc` | JDBC `TaskStore` for PostgreSQL, MySQL, MariaDB and H2, with a Liquibase changelog that migratory applies at startup and the plain schema scripts; public API: `JdbcTaskStore` |
| `clew-task-tck` | `TaskStoreContract`: the tests every `TaskStore` must pass, for anyone writing a custom store |
| `clew-conformance` | Conformance suite (not published) |

## Durable tasks

A `@ClewTask` tool hands off to a background task at its first `ctx.step`. By default the task
lives in memory on one node and is lost on restart. To share tasks between nodes and keep them
across restarts, add a store module (they are optional dependencies of clew's auto-configuration)
and the Spring Boot starter for its backend.

Redis:

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-task-redis</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

JDBC (PostgreSQL, MySQL 8.0 or later, MariaDB 10.6 or later, or H2):

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-task-jdbc</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-jdbc</artifactId>
</dependency>
```

**Choosing the store.** `clew.tasks.store` takes `memory`, `redis` or `jdbc`. With it unset, a
store module that is the only durable one on the classpath is used. If both modules are present,
set the property. If a module is present but its `RedisConnectionFactory` or `DataSource` bean is
missing, startup fails and names the cause, rather than quietly falling back to memory; set
`clew.tasks.store=memory` to choose memory on purpose.

**Redis.** Each task is one hash at `<prefix><taskId>`. `clew.tasks.redis.key-prefix` sets the
prefix (default `clew:task:`).

**JDBC.** The table appears by itself. `clew-task-jdbc` brings
[migratory](https://jwcarman.org/migratory/), which runs clew's Liquibase changelog at startup,
before your own, on the application's `DataSource` and `spring.liquibase.*` settings. The store
itself never runs DDL. `clew-task-jdbc` therefore brings Liquibase too, and Liquibase 5.x is
licensed under the FSL, not Apache. Spring Boot's Liquibase, which migratory turns on, then needs a
changelog of your own: add one (`databaseChangeLog: []` is enough) or set
`spring.liquibase.enabled=false`; migratory runs either way. Migratory creates the table whenever
`clew-task-jdbc` is on the classpath with a `DataSource`, even with `clew.tasks.store=memory` or
`redis`; set `migratory.enabled=false` to stop it.

**Table name.** Migratory 0.2.0 always creates `clew_task`: it does not pass
`spring.liquibase.parameters` to its run. For another name, set `migratory.enabled=false`,
include the changelog from your own (below), and set the changelog parameter `clew_task_table`:

```properties
migratory.enabled=false
spring.liquibase.parameters.clew_task_table=mcp_tasks
clew.tasks.jdbc.table-name=mcp_tasks
```

The parameter must equal `clew.tasks.jdbc.table-name`, and it must be letters, digits and
underscore only: the index is named after it, and the table goes into Liquibase's default schema.

**The changelog.** `org/jwcarman/clew/task/jdbc/clew-task.changelog.yaml` has one change set
each for PostgreSQL, MySQL, MariaDB and H2 (ids `clew-task-1-<dbms>`, author `clew`). Each
applies the plain script beside it, so the two cannot drift. On any other database the update halts with a
message saying so. A table of the same name that already exists, created by
hand, is adopted: its change set is marked as ran. Only the name is checked: the table's shape is
not, and a missing index is not created. With `migratory.enabled=false`, include the changelog
from your own:

```yaml
databaseChangeLog:
  - include:
      file: org/jwcarman/clew/task/jdbc/clew-task.changelog.yaml
```

The change sets keep the same identity either way, so switching applies nothing twice. Their
checksums cover the scripts and the table name, so a database migrated with one table name keeps
it.

**The schema.** Times are epoch milliseconds, and `expires_at` is `created_at + ttl_ms`; the JSON
columns hold `TaskJson` text. On MySQL the table uses `utf8mb4_0900_bin`, so that IDs, principals
and keys compare exactly, as on the other databases, rather than ignoring case and accents. One
MariaDB schema serves every version from 10.6: it uses `utf8mb4_bin`, which exists on all of them
and compares byte for byte, but ignores trailing spaces, so `'bob'` equals `'bob '`.

**Without Liquibase.** Apply the plain script for your database from the `clew-task-jdbc` jar,
`org/jwcarman/clew/task/jdbc/schema-postgresql.sql`, `schema-mysql.sql`, `schema-mariadb.sql` or `schema-h2.sql`,
before the application starts. Then either exclude `migratory-spring-boot-starter` from
`clew-task-jdbc`, which takes Liquibase off the classpath, or set `migratory.enabled=false` and
`spring.liquibase.enabled=false`. To use another table name, replace `clew_task` in the script
(the table and the start of the index name) and set `clew.tasks.jdbc.table-name` (default
`clew_task`; an identifier, optionally `schema.name`).

Each store call runs in its own transaction, so the `DataSource` must be able to hand out a
second connection to a thread that already holds one.

**Limits.** `clew.tasks.max-running` (default `256`) is the most task executions one node runs at
once. A task created or resumed on a full node is stored without a lease; the next `tasks/get` or
`tasks/update` on a node with room claims and runs it. `clew.tasks.status-interval` (default `1s`)
is the least time between an execution's progress status messages. A failed task's status message
is its error's message.

**Running several nodes.** All nodes share one store and the same `clew.replay` keys. Every node
needs its own `clew.tasks.node-id`, unique across the cluster and at most 255 characters (a random
one is generated when it is unset, so only a fixed ID needs care). If a node is lost, another
resumes its tasks from the journal when a client next reads them; a task whose tool sets
`@ClewTask(onTakeover = FAIL)` is failed instead of resumed. Keep the store client's command
timeout shorter than `clew.tasks.lease-duration`, so that a hung store call ends before the lease
it renews runs out.

**Your own store.** `TaskStore` is a set of typed operations, each with a guard that the store
checks and applies as one atomic step. Declare a `TaskStore` bean to use one, and run
`TaskStoreContract` from `clew-task-tck` against it.

## Building

```bash
./mvnw -Pci verify
```

## What's in a name?

A *clew* is a ball of thread, and the word is the source of *clue*. In the Greek myth, Ariadne
gave Theseus a ball of thread before he went into the Labyrinth to face the Minotaur. He unwound
it as he went, and followed it back out. That is the library's design:

| The myth | clew |
|---|---|
| The thread Theseus unwinds | The replay journal |
| Each knot along it | A finished step, recorded as it completes |
| Following the thread back | After a node is lost, another replays the journal and resumes the task at its first unfinished step |
| Ariadne's ball, held outside the labyrinth | The shared task store (Redis or JDBC), which outlives any one node |

## License

[Apache License 2.0](LICENSE)
