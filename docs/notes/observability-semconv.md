# Observability: OpenTelemetry MCP semantic conventions

Input for milestone 7 (design §12). These notes record how clew should align
with the OpenTelemetry semantic conventions for MCP. They were gathered on
2026-12-17 from two sources:
- the conventions themselves;
- the ideas in mocapi's ADRs and design docs, mainly ADR-0030 "OTel MCP
  semconv alignment" and `design/observability-stack.md`. Only docs were
  read, never source, per design §15.

Re-check every name below against the live registry when you implement it.
All MCP attributes are at "development" stability.

## Standard

- MCP conventions: https://opentelemetry.io/docs/specs/semconv/gen-ai/mcp/.
  The attribute definitions now live in the `semantic-conventions-genai` repo
  under `model/mcp/`. The main semconv repo keeps deprecated copies.
- Related conventions:
  - JSON-RPC: https://opentelemetry.io/docs/specs/semconv/rpc/json-rpc/
  - GenAI: https://opentelemetry.io/docs/specs/semconv/gen-ai/
- **Layering rule:** for MCP requests, follow the MCP convention, not the
  generic RPC one. The most specific convention owns the span, so one server
  span carries the MCP, GenAI and JSON-RPC attribute families together.

## Spans and metrics

- **One span per request**, from the Micrometer observation
  `mcp.server.operation`. Its span kind is SERVER: create it with a receiver
  context.
- **Span name:** `{mcp.method.name} {target}`, for example `tools/call echo`.
  - The target is the tool or prompt name.
  - Never use the resource URI as a target, because it is high cardinality.
  - With no target, the name is the method alone.
- **Where to observe:** at the engine's dispatch boundary, so the duration
  covers everything from receiving the request to sending the response.
  - Observing only around the user handler under-reports, because it misses
    parsing, validation and serialization.
  - An optional narrower child observation can time the handler alone. If
    you add one, label it as a non-standard extension.
- **Metric:** a duration histogram, `mcp.server.operation.duration`.
  - The unit is seconds.
  - Use the convention's advisory bucket boundaries, and test them.
  - mocapi's docs gave neither the unit nor the buckets.
- **Don't double-observe.** A generic JSON-RPC observation alongside the MCP
  one produced two spans per call in mocapi. Have exactly one.

## Attributes

| Attribute | When | Notes |
|---|---|---|
| `mcp.method.name` | always | required; low cardinality |
| `mcp.protocol.version` | always | `2026-07-28` |
| `gen_ai.operation.name` | `tools/call` | the execute-tool value |
| `gen_ai.tool.name` | `tools/call` | only once the tool has been resolved (see the cardinality note under Lessons) |
| `gen_ai.prompt.name` | `prompts/get` | only once the prompt has been resolved |
| `mcp.resource.uri` | `resources/read` | a span attribute only, never a metric tag |
| `network.transport` | always | `tcp` for streamable HTTP; decided at startup, not per call |
| `rpc.system.name`, `jsonrpc.protocol.version` | always | |
| `jsonrpc.request.id` | requests | high cardinality: put it on spans only |
| `error.type` | on failure | see Errors |
| `rpc.response.status_code` | on failure | the JSON-RPC code |

Left out on purpose:
- `mcp.session.id` and the session metrics: clew is stateless.
- `mcp.client.name`: it isn't in the registry, so it belongs in logs only.
- `client.address`, `client.port` and `network.protocol.version`, unless the
  HTTP layer can supply them cheaply.
- Arguments, results and prompt variables (`gen_ai.tool.call.arguments`,
  `gen_ai.tool.call.result`, `gen_ai.prompt.variable`). These are opt-in only,
  and never on by default, because they may carry sensitive data.

The registry's method-name list predates 2026-07-28. New methods such as
`server/discover` and `tasks/*` are legal extensions of that open enum.

**Instead of a session id:** per-request correlation using the JSON-RPC
request id, the protocol version, and the client info in the request `_meta`.
Long-running work is correlated by the task ID or execution ID (design §8.4).
That one is clew's own decision: whether to emit it, and under which
attribute name, is decided in milestone 7.

## Errors

- **A JSON-RPC error:** `error.type` is the error code as a string. Take it
  from the same mapping the engine uses for the wire response, so the span and
  the client always agree.
- **A tool result with `isError: true`:** `error.type` is `tool_error`, and
  the span status is left unset, because no exception was thrown.
- **Audit differs:** if clew adds auditing, a tool-error result counts as a
  success there, since it is visible to the model and is not an infrastructure
  failure. Document that difference.

## Trace context

- Take the remote parent from the request `_meta`. Its keys are unprefixed:
  `traceparent`, `tracestate` and `baggage`. The client's parent wins over
  the local parent.
- Don't rely on HTTP headers: the spec moved trace context into `_meta`
  because headers may not carry it.

## Lessons to carry over

- **Metric cardinality.** Tag tool and prompt names only after the handler
  has been resolved. For an unknown name, use a fixed value such as
  `unknown`. Otherwise any caller can create unlimited metric series by
  calling tools that don't exist. This was a real defect in mocapi.
- **Virtual-thread context.** A new virtual thread inherits no thread-local
  state: not the security context, the observation scope or the MDC. Capture
  a context snapshot on the request thread and restore it on the handler
  thread (design §10 names Spring's `ContextSnapshot`). Under native, prefer an
  explicit context object over reflective accessor discovery.
- **Lean.** The engine uses the Micrometer Observation API directly, with no
  clew-owned abstraction over it.
  - It costs no extra dependency: `spring-context` 7.1 already depends on
    `micrometer-observation` at compile scope.
  - Only the API is used: no meter registry, tracing bridge or OTel SDK.
    Users add those, for example `micrometer-tracing-bridge-otel` or
    actuator.
  - With no registry configured, the engine uses `ObservationRegistry.NOOP`,
    which costs next to nothing.
  - Customisation goes through Micrometer's own `ObservationConvention`, not a
    new clew SPI. Design §2 forbids new seams.
  - Precompute attribute keys at startup.
- **Telemetry names are part of the contract.** Renaming spans or metrics
  breaks users' dashboards, so settle the names before 1.0.
