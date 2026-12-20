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
servers. It is pre-release: this site fills in as the pieces land.

**Status:** tools, prompts, resources, resource templates and completions work over Streamable
HTTP, with progress and cancellation. Elicitation and journaled steps work: a handler can ask the
user a question mid-call and replay safely. Tasks work on one node with an in-memory store, or
on many nodes with a Redis or JDBC store. Servers run over stdio too, build as GraalVM native
images, and report Micrometer observations, task store health and audit events through Spring
Boot Actuator.
