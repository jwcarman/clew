---
hide:
  - navigation
  - toc
---

<div class="jw-hero" markdown>

<p class="jw-hero__logo">
  <img src="assets/logo/maze.svg#only-light" alt="" width="112" height="112">
  <img src="assets/logo/maze-dark.svg#only-dark" alt="" width="112" height="112">
</p>

# Clew

<p class="jw-hero__tagline">Always find your way back.</p>

Java 25 · Spring Boot 4 · MCP 2026-07-28

<p class="jw-hero__actions">
  <a class="md-button md-button--primary" href="https://github.com/jwcarman/clew">View on GitHub</a>
</p>

</div>

Clew is a from-scratch Spring Boot framework for building Model Context Protocol
servers. It is at 0.x: the API may still change before 1.0.

**Status:** tools, prompts, resources, resource templates and completions work over Streamable
HTTP or stdio, with progress notifications. Elicitation and journaled steps work: a handler can
ask the user a question mid-call and replay safely. Tasks work on one node with an in-memory
store, or on many nodes with a Redis or JDBC store. A tool's result can render as an
[MCP Apps](guides/apps.md) view in hosts that show them. As a beta, clients can poll
[events](guides/events.md) the application publishes, or have them pushed.
`clew-oauth2` makes the endpoint an OAuth2 resource server. Servers build as GraalVM native images and report Micrometer observations and
audit events through Spring Boot Actuator. Start with [Getting Started](guides/getting-started.md).
