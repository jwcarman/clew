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
safely. Long-running tasks (the `io.modelcontextprotocol/tasks` extension) work on a single
node, with an in-memory store that keeps every task until its ttl; nothing caps the number of
tasks or the concurrent tasks per principal, so put task tools behind authentication or rate
limiting. Redis-backed and multi-node tasks, and the other pieces of the
roadmap, are still to come.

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
| `clew-conformance` | Conformance suite (not published) |

## Building

```bash
./mvnw -Pci verify
```

## License

[Apache License 2.0](LICENSE)
