# Observability

The engine makes Micrometer observations itself, with no clew API around them. Add Spring Boot
Actuator (`spring-boot-starter-actuator`) and clew uses Boot's `ObservationRegistry`: the default
handlers turn each observation into a timer, and a tracer (a Micrometer Tracing bridge) into a
span. Without a registry nothing is observed, at no measurable cost. Two `ObservationRegistry`
beans fail startup.

| Observation | One per | Span name |
|---|---|---|
| `mcp.server.operation.duration` | request (a SERVER span) | `{method} {target}` for `tools/call`, `prompts/get` and `completion/complete` with a prompt reference (`tools/call get_weather`), else the method |
| `clew.task.round.duration` | task execution round | `clew.task.round {tool}` |
| `clew.step.duration` | executed step; a step replayed from the journal runs nothing and is not observed | `clew.step {step}` |
| `clew.event.append.duration` | write of an [event](events.md) to its store; a transaction's events are one write, observed once for each event name | `clew.event.append {event}` |
| `clew.event.trim.duration` | removal of an event's expired occurrences, every `clew.events.trim-interval` on every server | `clew.event.trim {event}` |

The names and keys follow the OpenTelemetry MCP semantic conventions, with a `clew.` prefix for
clew's own. Each key is present only when it applies, as the conventions have it, so the keys of
the meters of one name vary by operation: a resource read has no tool or prompt key, and a success
has no error key. Low-cardinality keys become metric tags:

| Key | Value |
|---|---|
| `mcp.method.name` | The method, when registered; else `_OTHER` |
| `gen_ai.tool.name`, `gen_ai.prompt.name` | The registered tool or prompt (a prompt also on `completion/complete` with a prompt reference); a name the client made up is never a value |
| `clew.event.name` | The registered event, on `events/poll`, `events/stream`, the [event streams](#event-streams), `clew.event.append.duration` and `clew.event.trim.duration` |
| `gen_ai.operation.name` | `execute_tool` on `tools/call` |
| `error.type` | Only for a failure; see [Errors and span status](#errors-and-span-status) |
| `rpc.status_code` | The JSON-RPC error code, whenever the response has one, a caller error's included |
| `mcp.protocol.version` | `2026-07-28` when the client sent a supported version, `_OTHER` for any other value; absent when it sent none |
| `network.transport` | `tcp` over HTTP, `pipe` over stdio |
| `network.protocol.name`, `network.protocol.version` | Over HTTP: `http` and the version (`1.1`, `2`); absent over stdio |
| `rpc.system.name` | `jsonrpc` |
| `clew.task.outcome` | On `clew.task.round.duration` only, once the round ends: `completed`, `failed`, `cancelled`, `input_required`, `lease_lost` or `handed_off` |

`jsonrpc.protocol.version` is never set: clew speaks only JSON-RPC 2.0, and a constant says
nothing. Rounds and steps carry `gen_ai.tool.name` when the task has a tool; a step carries no
outcome.

High-cardinality keys go on spans only: `jsonrpc.request.id` (control characters removed, at most
64 characters), `mcp.resource.uri` (sanitised the same way), `clew.task.id` and `clew.step.name`,
and on `events/poll` the number of events returned, `clew.event.served`, and of stored events that
no longer read, `clew.event.skipped`. A write has `clew.event.count`, its number of occurrences of
the event. `clew.task.id` is always the short task ID: the full ID is
the bearer capability for the task, so it never appears in an observation, an MDC key or a log
line. Session attributes (clew is stateless), the client's name, and argument, result and prompt
values are never recorded. The client's address is recorded only when you ask: see [Client
address](#client-address).

A refused call is attributed to the tool it named, since that is a registered name. A
`tasks/cancel` that takes effect is recorded on its request (`clew.task.id`), and the round it
stops ends `cancelled` as well. A round stopped because its lease was lost reports `lease_lost`,
even when the reason was a cancel on another node. The first round of a task runs on its own
thread and is not a child of the `tools/call` span that created it.

**A running call's tags.** With Boot's opt-in active long-task timer, `gen_ai.tool.name` and
`gen_ai.prompt.name` are absent while the call is running: the handler names its target once it
has been found, and the long-task timer takes its tags when the observation starts. The finished
timer and the span carry the names.

## Published events

`clew.event.append.duration` covers every event store, and only the events that clew stores:
one from a [source](events.md#events-you-already-keep) is never written. Its span is under whatever
published the event, such as a request or a job, even when clew writes it after the commit or on
another thread.

- **It times writes and counts them, not events.** A transaction that publishes three
  `incident_opened` is one write.
- **A failure is the metric to alert on.** With a store that writes after the commit, it means that
  an event may be [lost](events.md#in-a-transaction), and `publishEvent` threw nothing.
- **The JDBC store writes before the commit.** A write that succeeded is not stored if the
  transaction then rolls back.

A trim runs on a thread of its own, so its span is a root.

## Event streams

A request for a [stream](events.md#push) is observed until the stream is open, so
`mcp.server.operation.duration` and its span say how long the opening took. What the open stream does
is in three meters of its own, for each node:

| Meter | Type | Tags |
|---|---|---|
| `clew.event.streams` | gauge: the streams that are open | `clew.event.name` |
| `clew.event.pushed` | counter: the events sent on streams | `clew.event.name` |
| `clew.event.stream.duration` | timer: how long a stream was open | `clew.event.name`, `clew.event.stream.end` |

`clew.event.stream.end` says why a stream ended: `client` (it went away or cancelled), `lifetime`
(`clew.events.push.max-duration`), `expired` (the caller's credential), `revoked` (the access bean
refused), `shutdown` or `error`. Only `error` is a fault of the server.

These are meters, not observations, so `management.metrics.enable.*` turns them off.

**Boot's `http.server.requests` counts a stream when it ends, with all the time it was open**, as a
`POST` to `/mcp` like any other. An average or a maximum over that URI is then of no use; take
`mcp.server.operation.duration`.

## Errors and span status

A response with a JSON-RPC error code always has `rpc.status_code`. Whether it is also a failure
follows the conventions: a mistake of the caller is not.

| Outcome | `error.type` | Span status |
|---|---|---|
| Success | absent | unset |
| A caller error: `-32700` (parse), `-32600` (invalid request), `-32601` (method not found), `-32602` (invalid params, which includes an unknown tool), `-32002` (resource not found) and `-32023` (event not found) | absent; `rpc.status_code` holds the code | unset |
| Any other JSON-RPC error, such as `-32603` or `-32001` (forbidden) | the code, as a string | ERROR, described by the error's message |
| A tool result with `isError: true` | `_OTHER` | ERROR, with no description |
| A request that ran out of time (`clew.http.request-timeout`) | `timeout` | ERROR |
| A request whose client went away | `_OTHER` | ERROR |
| An exception that escaped the engine | its canonical class name (`Outer.Inner`) | ERROR |
| A write or trim that the event store failed | the canonical class name of what it threw; `_OTHER` for a Java `Error` | ERROR, described by that name only: the store's message may quote an event |

A failed operation's span also carries an exception event, recorded by Micrometer's tracing
handler, with `exception.type` `org.jwcarman.clew.engine.observe.OperationFailed` and, for a
JSON-RPC error, the error's message as `exception.message`. An exception that escaped the engine
records its own event as well.

A call refused as it starts, because its handler is hidden from the caller, is the unknown-name
`-32602` and so not an error. A refusal inside the call, in Spring's method-security proxy, is
`-32001` and is one.

## What is not observed

Notifications, and requests rejected before they are dispatched: a parse error, a header
mismatch, an unsupported protocol-version header and a malformed `_meta`. None of them reaches
the engine's dispatch, which is where the observation starts. Over HTTP, Boot's
`http.server.requests` still records those exchanges.

An exception that escapes the engine is recorded by its canonical class name, with status ERROR.
The `-32603` the transport then writes is not on the span or the metric.

## Trace context

A client can put `traceparent`, `tracestate` and `baggage` in the request's `_meta`. With a
tracer, clew reads them from there:

- When `_meta` carries a trace context, the client's span is the parent, and the HTTP server span
  of the request is attached as a link, so the request's own HTTP span is not lost.
- Otherwise the parent is what the tracer's propagator falls back to: over HTTP, the HTTP server
  span, and there is no link. A `_meta` with only `baggage` counts as having no trace context.
- Over stdio there is no HTTP span: the request span is a root, or a child of the client's span
  from `_meta`, and nothing is linked.

## Client address

`client.address` and `client.port` are off by default, because a client's IP address is personal
data. Set `clew.observability.record-client-address=true` to put them on each request's span.
They go on spans only, never on metrics, and the port is an integer. Over stdio there is no peer,
so they are never set.

Behind a reverse proxy the container sees the proxy's address, so tell Boot to honour the
forwarded headers. In Boot 4.2 that is `server.request.header.forwarded.strategy`, which replaces
`server.forward-headers-strategy` (deprecated since 4.2.0):

| Strategy (old name) | `client.address` | `client.port` |
|---|---|---|
| `web-server` (`native`): Tomcat's `RemoteIpValve` | The client, from `X-Forwarded-For`, when the connecting proxy is trusted | The port of the proxy's connection: the valve never changes the port |
| `framework`: Spring's `ForwardedHeaderFilter` | The client, from `X-Forwarded-For`, or from `Forwarded` with `server.request.header.forwarded.naming=rfc-7239` | Absent unless the `Forwarded` header gives one |
| `none` (the default when no cloud platform is detected) | The connecting peer | The connecting peer's port |

So behind a proxy, `client.address` is reliable once you set `web-server`; treat `client.port` as
the proxy's connection port, not the client's.

## Duration buckets

The request timer gets the semantic conventions' advisory boundaries, 0.01, 0.025, 0.05, 0.1,
0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120 and 300 seconds, from a `MeterFilter` bean named
`clewOperationDurationBuckets`. `management.metrics.distribution.slo.mcp.server.operation.duration`
wins over them. To replace them, declare your own `MeterFilter` bean with that name.

## Prometheus and OTLP

The keys of a meter vary by operation, so write queries for that. In Prometheus a missing label
matches the empty string, so failures are `error_type!=""` and successes `error_type=""`; do not
look for a placeholder value such as `none`. The series are
`mcp_server_operation_duration_seconds_*`, `clew_task_round_duration_seconds_*`,
`clew_step_duration_seconds_*`, `clew_event_append_duration_seconds_*`,
`clew_event_trim_duration_seconds_*` and `clew_event_stream_duration_seconds_*`, with
`clew_event_streams` and `clew_event_pushed_total`.

```promql
sum by (gen_ai_tool_name) (rate(mcp_server_operation_duration_seconds_count{error_type!=""}[5m]))
sum by (clew_event_name) (rate(clew_event_append_duration_seconds_count{error_type!=""}[5m]))
```

Prometheus keeps series with different label sets under one name with the Micrometer version
clew uses; `ClewMeterTagsTest` pins that.

Micrometer adds an `error` tag to every timer of an observation (`none` on success). clew drops it
from its own meters, with a `MeterFilter` bean named `clewMeterErrorTag`, so the metric and the
span carry the same `error.type` and a success carries none. Other meters are untouched.

Over OTLP, Micrometer exports durations in milliseconds unless told otherwise, and the
conventions want seconds. Set

```properties
management.otlp.metrics.export.base-time-unit=seconds
```

so the histogram is in seconds. It is registry-wide: it changes the unit of every timer the OTLP
registry exports, not only clew's. clew does not change the registry itself. Prometheus is always
in seconds.

## Your own names and keys

Declare a bean that implements `GlobalObservationConvention<ClewRequestObservationContext>` (or
`<ClewTaskObservationContext>` or `<ClewEventObservationContext>`), which Boot registers on the
`ObservationRegistry`. It replaces the default convention for that context. Extend the default to
change only what you must:

```java
@Component
class TenantConvention extends DefaultClewRequestObservationConvention
    implements GlobalObservationConvention<ClewRequestObservationContext> {

  @Override
  public KeyValues getLowCardinalityKeyValues(ClewRequestObservationContext context) {
    return super.getLowCardinalityKeyValues(context).and("app.tenant", "acme");
  }
}
```

`DefaultClewRequestObservationConvention`, `DefaultClewTaskObservationConvention` and
`DefaultClewEventObservationConvention` are in `org.jwcarman.clew.engine.observe`, with the contexts
`ClewRequestObservationContext`, `ClewTaskObservationContext` and `ClewEventObservationContext`. A
task convention whose `getName()` returns a name renames rounds and steps alike, and an event
convention writes and trims; `ObservationFilter` and `ObservationPredicate` beans apply as Boot
applies them to any observation.

## Turning observations off

`management.observations.enable.*` and `ObservationPredicate` beans see each observation's name.
`enable.mcp=false` turns off requests (`mcp.server.operation.duration`) only; `enable.clew=false`
turns off task rounds, steps, and the writes and trims of events; `enable.clew.task=false` turns off
rounds only, `enable.clew.step=false` steps only, `enable.clew.event=false` writes and trims, and
`enable.clew.event.trim=false` trims only. A convention that renames them is switched by its own
name. Turning off requests also turns off their audit (see [Audit](#audit)); to drop a metric only,
use `management.metrics.enable.*`.

## MDC

While it handles a request or runs a task round, the engine sets these MDC keys, then restores each
key's previous value. It never clears the MDC, so your keys and the tracer's `traceId` and
`spanId` stay.

| Key | Set |
|---|---|
| `mcp.method.name` | On every request |
| `jsonrpc.request.id` | On every request, sanitised and capped as the span key |
| `gen_ai.tool.name` | During a `tools/call`, and in a task round |
| `clew.execution.id` | During a `tools/call`, from when its execution ID is assigned, and in a task round |
| `clew.task.id` | In a task round, on the runner's thread: the short ID |

`mcp.method.name` is `_OTHER` for a method that is not registered, and `gen_ai.tool.name` is set
only for a tool the caller may use. Over stdio the keys are set on the request's own thread, as
over HTTP. To show them in Boot's log pattern:

```properties
logging.pattern.level=%5p [%X{mcp.method.name:-},%X{jsonrpc.request.id:-},%X{clew.task.id:-}]
```

## Audit

With an `AuditEventRepository` bean (and `management.auditevents.enabled` not false, the conditions
of Boot's own `AuditListener`), each call is an `AuditApplicationEvent`, stored in that repository.
It needs no web server. The types and keys are constants in `ClewAuditEvents`
(`org.jwcarman.clew.autoconfigure.actuate`), the one stable type in that package.

| Type | When |
|---|---|
| `MCP_TOOL_CALL`, `MCP_PROMPT_GET`, `MCP_RESOURCE_READ` | A call that names a registered tool, prompt, resource or resource template; one naming nothing registered is a protocol error and is not audited |

- **Principal:** the caller's `ClewIdentity.subject()`, or `anonymousUser` (always over stdio).
- **Call data:** `name` (a resource's registered URI or URI template, never the expanded URI: the
  entry that served the caller, so a hidden resource a template stands in for is never named);
  `outcome`, one of `success`, `tool_error`, `error` (with `code`, the JSON-RPC code) and
  `incomplete` (no response was sent: the call was cancelled or the client went away); `issuer`
  when the identity has one.
- Never: argument values, request IDs, tokens, claims, error messages or data.

**Audit rides on the observations.** clew's audit is an `ObservationHandler`: it sees only the
observations the registry makes. Turning off `mcp.server.operation.duration` (with
`management.observations.enable.mcp=false`, `enable.all=false` or an `ObservationPredicate`) also
turns off the audit. To drop the metric and keep the audit, deny the meter instead:
`management.metrics.enable.mcp.server.operation.duration=false`.

An `isError` result is `outcome=tool_error` in the audit, a call that reached the tool and failed
there, and `error.type=_OTHER` on the observation, with the span in status ERROR. The audit's
outcome stays `tool_error`, so the audit tells a tool error from a JSON-RPC error even where
`error.type` does not.

**Denials** are Spring Security's own events. Declare an `AuthorizationEventPublisher` bean and a
call that method security refuses publishes an `AuthorizationDeniedEvent`, which Boot's
`AuthorizationAuditListener` stores as `AUTHORIZATION_FAILURE`. Spring's interceptors in the proxy
publish a refusal inside the call. clew publishes a refusal at call start, where it hides a
handler from the caller. One call is never published twice:

```java
@Bean
AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher publisher) {
  return new SpringAuthorizationEventPublisher(publisher);
}
```

The refused call is also an `MCP_TOOL_CALL` (or prompt or resource) with `outcome=error`: a record
of the call, beside the record of the denial. Only a refused call is published, never a handler
left out of a list. See [Security](security.md#securing-the-actuator) for who may read the audit
events.

## Example

[`examples/observability`](https://github.com/jwcarman/clew/tree/main/examples/observability)
is a server whose observations you can watch in Grafana: Boot's Compose support starts the
otel-lgtm stack, and a provisioned dashboard shows operations, latency, errors by `error.type`, task
rounds, steps, traces and the logs of a trace. Its
[README](https://github.com/jwcarman/clew/tree/main/examples/observability#readme) walks through
it.
