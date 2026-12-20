# Observability: OpenTelemetry MCP semantic conventions

Input for the observability work. These notes record how clew should align
with the OpenTelemetry semantic conventions for MCP. They were gathered on
2026-12-17 from two sources:
- the conventions themselves;
- the ideas in mocapi's ADRs and design docs, mainly ADR-0030 "OTel MCP
  semconv alignment" and `design/observability-stack.md`. Only docs were
  read, never source.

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
  `mcp.server.operation.duration`. Its span kind is SERVER: create it with a
  receiver context.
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
| `mcp.protocol.version` | when the client sent one | bounded: `2026-07-28`, or `_OTHER` for an unsupported value |
| `gen_ai.operation.name` | `tools/call` | the execute-tool value |
| `gen_ai.tool.name` | `tools/call` | only once the tool has been resolved (see the cardinality note under Lessons) |
| `gen_ai.prompt.name` | `prompts/get`, and `completion/complete` with a prompt ref | only once the prompt has been resolved |
| `mcp.resource.uri` | `resources/read` | a span attribute only, never a metric tag |
| `network.transport` | always | `tcp` for streamable HTTP; decided at startup, not per call |
| `network.protocol.name`, `network.protocol.version` | over HTTP | `http` and the version; absent over stdio |
| `rpc.system.name` | always | `jsonrpc` |
| `jsonrpc.request.id` | requests | high cardinality: put it on spans only |
| `error.type` | on failure | see Errors |
| `rpc.status_code` | whenever the response has an error code | the JSON-RPC code, a caller error's too |

`jsonrpc.protocol.version` is never set: clew speaks only 2.0, so a constant says nothing. Every
key is present only when it applies, so the keys of one meter's series vary by operation.

Left out on purpose:
- `mcp.session.id` and the session metrics: clew is stateless.
- `mcp.client.name`: it isn't in the registry, so it belongs in logs only.
- `client.address` and `client.port`, unless asked for: they are opt-in through
  `clew.observability.record-client-address`, personal data, and go on spans only.
- Arguments, results and prompt variables (`gen_ai.tool.call.arguments`,
  `gen_ai.tool.call.result`, `gen_ai.prompt.variable`). These are opt-in only,
  and never on by default, because they may carry sensitive data.

The registry's method-name list predates 2026-07-28. New methods such as
`server/discover` and `tasks/*` are legal extensions of that open enum.

**Instead of a session id:** per-request correlation using the JSON-RPC
request id, the protocol version, and the client info in the request `_meta`.
Long-running work is correlated by the task ID or execution ID, under clew's
own names: `clew.task.id` (on the request, round and step spans, and in the
MDC) and `clew.execution.id` (in the MDC).

## Errors

- **A caller error** (-32700, -32600, -32601, -32602, -32002, which includes an
  unknown tool): the response has `rpc.status_code`, but it is not an error. There
  is no `error.type` and the span status is left unset.
- **Any other JSON-RPC error:** `error.type` is the error code as a string. Take it
  from the same mapping the engine uses for the wire response, so the span and
  the client always agree. The span status is ERROR, described by the error's message.
- **A tool result with `isError: true`:** `error.type` is `_OTHER`, and the span
  status is ERROR with no description, because no exception was thrown.
- **A timeout:** `error.type` is `timeout`, with status ERROR. **A disconnect:**
  `_OTHER`, with status ERROR. An exception that escapes the engine is its
  canonical class name.
- **A deliberate deviation:** a failed operation's span carries an exception event,
  `exception.type` `org.jwcarman.clew.engine.observe.OperationFailed`, with the
  JSON-RPC error message. The conventions' Recording errors calls recording an
  exception the library handled NOT RECOMMENDED; clew follows Micrometer's
  tracer-neutral `observation.error` instead, whose tracing handler records the
  event as it sets the status.
- **Audit differs:** a tool-error result is `outcome=tool_error` in the audit,
  where it is told apart from a JSON-RPC error, and visible to the model. The
  audit's outcome stays `tool_error` even though `error.type` is `_OTHER`.

## Trace context

- Take the remote parent from the request `_meta`. Its keys are unprefixed:
  `traceparent`, `tracestate` and `baggage`. The client's parent wins over
  the local parent, and the local HTTP server span is linked, not dropped. With
  no trace context in `_meta`, the HTTP span is the parent and nothing is linked.
- Don't rely on HTTP headers: the spec moved trace context into `_meta`
  because headers may not carry it.

## Lessons to carry over

- **Metric cardinality.** Tag tool and prompt names only after the handler
  has been resolved. For an unknown name, leave the key off. Otherwise any
  caller can create unlimited metric series by calling tools that don't exist.
  This was a real defect in mocapi.
- **Virtual-thread context.** A new virtual thread inherits no thread-local
  state: not the security context, the observation scope or the MDC. Capture
  a context snapshot on the request thread and restore it on the handler
  thread (Spring's `ContextSnapshot`). Under native, prefer an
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
    new clew SPI. The design forbids new seams.
  - Precompute attribute keys at startup.
- **Telemetry names are part of the contract.** Renaming spans or metrics
  breaks users' dashboards, so settle the names before 1.0.
