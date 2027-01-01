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
[Model Context Protocol](https://modelcontextprotocol.io) servers. Annotate a method, add a
starter, and get a stateless MCP server over Streamable HTTP or stdio, with journaled steps that
replay safely, elicitation, and durable long-running tasks that survive a lost node. It targets
MCP 2026-07-28, Java 25 and Spring Boot 4.

**Beta:** [MCP events](https://jwcarman.org/clew/guides/events/), which your application publishes
with Spring's `publishEvent` and clients poll or have pushed.

**Status:** 0.x and under active development, on Maven Central; the API may still change before
1.0.

**Documentation: [jwcarman.org/clew](https://jwcarman.org/clew/)**

**Try it:** [clew in a minute](https://jwcarman.org/clew/try-clew/), every feature in one container.

## Quick start

Import the BOM and add the starter:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-bom</artifactId>
      <version>${clew.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.jwcarman.clew</groupId>
    <artifactId>clew-streamable-http-spring-boot-starter</artifactId>
  </dependency>
</dependencies>
```

Then write a tool, a public method on a Spring bean:

```java
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Optional;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.stereotype.Component;

@Component
public class WeatherTools {

  @ClewTool(description = "Reports the weather in a city", readOnly = Hint.TRUE)
  public String getWeather(
      @Schema(description = "The city, such as Cleveland") String city,
      @Schema(description = "celsius or fahrenheit; celsius when left out")
          Optional<String> unit) {
    return "Sunny in " + city;
  }
}
```

The server answers `tools/list` with `get_weather` and runs it on `tools/call`. For stdio, use
`clew-stdio-spring-boot-starter` instead. The
[Getting Started guide](https://jwcarman.org/clew/guides/getting-started/) goes on from here, and
`examples/` holds nine runnable apps.

## Clew or Spring AI?

Spring AI is a framework for AI applications, with MCP clients and servers among its features. Clew
builds only MCP servers, and adds durable tasks, steps that replay, MCP Apps and Skills. Choose
Spring AI if you need a client, support for older MCP clients, or WebFlux.
[Clew and Spring AI](https://jwcarman.org/clew/clew-and-spring-ai/) compares them, and shows how to
use both.

## Modules

| Module | Purpose |
|---|---|
| `clew-bom` | Bill of materials for version alignment |
| `clew-api` | The user-facing contract: what a server author writes against |
| `clew-model` | Protocol data model; public API: tools return its content types, built with its static factories |
| `clew-engine` | Protocol engine (internal); public API: the `TaskStore` and `EventStore` SPIs, `EncryptionKeys` |
| `clew-http` | Streamable HTTP transport (internal); public API: `ClewIdentityResolver` |
| `clew-stdio` | stdio transport (internal) |
| `clew-spring-boot-autoconfigure` | Spring Boot auto-configuration (internal); public API: `IdentityAuthentications`, `ClewAuditEvents` |
| `clew-streamable-http-spring-boot-starter` | The one dependency to add for a server over HTTP; it brings Spring MVC on Tomcat |
| `clew-stdio-spring-boot-starter` | The one dependency to add for a server a client launches over stdio |
| `clew-task-redis` | Redis `TaskStore`; public API: `RedisTaskStore` |
| `clew-task-jdbc` | JDBC `TaskStore` for PostgreSQL, MySQL, MariaDB and H2, with a reference schema script for each; public API: `JdbcTaskStore` |
| `clew-event-jdbc` | JDBC `EventStore` (beta) for PostgreSQL, MySQL, MariaDB and H2, with a reference schema script for each; public API: `JdbcEventStore` |
| `clew-event-redis` | Redis `EventStore` (beta) for Redis 7.0 or later; public API: `RedisEventStore` |
| `clew-event-kafka` | Kafka `EventStore` (beta), one topic for each event; public API: `KafkaEventStore` |
| `clew-event-nats` | NATS JetStream `EventStore` (beta) for NATS 2.11 or later, one stream for each event; public API: `NatsEventStore` |
| `clew-oauth2` | OAuth2 resource server for the HTTP transport: JWT bearer tokens bound by audience, RFC 9728 metadata, `ClewIdentity` from the token; public API: `ClewOAuth2Configurer`, `JwtIdentityResolver` |
| `clew-task-tck` | `TaskStoreContract`: the tests every `TaskStore` must pass, for anyone writing a custom store |
| `clew-event-tck` | `EventStoreContract` (beta): the same for `EventStore` |
| `clew-conformance` | Conformance suite (not published) |
| `clew-native-smoke` | Native-image smoke app (not published) |
| `clew-task-multinode` | Multi-node task tests (not published) |
| `clew-event-multinode` | Multi-node event tests (not published) |
| `clew-benchmarks` | JMH benchmarks of the request path (not published) |
| `clew-stdio-it` | Subprocess tests of a server on the stdio starter, over real pipes (not published) |
| `examples/` | Runnable example apps (not published) |

## Building

```bash
./mvnw -Pci verify
```

`clew-benchmarks` holds JMH benchmarks of the request path, never published. Build the jar with
`./mvnw -pl clew-benchmarks -am -DskipTests -DskipITs package`, then run
`java -jar clew-benchmarks/target/clew-benchmarks.jar`; it reports the average time per call.
`./benchmark.sh` compares the current commit with the latest release on one machine, or on another
with `--host`.

## What's in a name?

A *clew* (pronounced "clue") is a ball of thread. In the Greek myth, King Minos kept the Minotaur
in the Labyrinth on Crete, a maze built so that no one who went in could find the way out. When
Theseus went in to face it, Minos's daughter Ariadne gave him a ball of thread. He tied one end at
the entrance and unwound it as he went, and once the Minotaur was dead, he followed it back out.

That is this library's design:

| The myth | clew |
|---|---|
| The thread Theseus unwinds | The replay journal |
| Each knot along it | A finished step, recorded as it completes |
| Following the thread back | After a node is lost, another replays the journal and resumes the task at its first unfinished step |
| Ariadne's ball, held outside the labyrinth | The shared task store (Redis or JDBC), which outlives any one node |

Hence the tagline: always find your way back.

The thread is also where the word *clue* comes from. A clew was what led you through a maze, so
the word came to mean anything that leads you to the answer, and in time it took the spelling
*clue*.

## Acknowledgements

Mutation testing runs every week on [PIT](https://pitest.org) with
[Arcmutate](https://www.arcmutate.com). Arcmutate provides clew's licence free of charge. Thank
you.

## License

[Apache License 2.0](LICENSE)
