# Observability

The engine makes Micrometer observations itself, with no clew API around them. Add Spring Boot
Actuator (`spring-boot-starter-actuator`) and clew uses Boot's `ObservationRegistry`: the default
handlers turn each observation into a timer, and a tracer (a Micrometer Tracing bridge) into a
span. Without a registry nothing is observed, at no measurable cost. Two `ObservationRegistry`
beans fail startup.

| Observation | One per | Span name |
|---|---|---|
| `mcp.server.operation.duration` | request (a SERVER span) | `{method} {target}` for `tools/call` and `prompts/get` (`tools/call get_weather`), else the method |
| `clew.task.round` | task execution round | |
| `clew.step` | executed step; a step replayed from the journal runs nothing and is not observed | |

The names and keys follow the OpenTelemetry MCP semantic conventions, with a `clew.` prefix for
clew's own. Low-cardinality keys, which become metric tags, are always present, with `none` when
they do not apply, so every meter of one name has the same tag keys, as Prometheus requires:

| Key | Value |
|---|---|
| `mcp.method.name` | The method, when registered; else `_OTHER` |
| `gen_ai.tool.name`, `gen_ai.prompt.name` | The registered tool or prompt; a name the client made up is never a value |
| `gen_ai.operation.name` | `execute_tool` on `tools/call` |
| `error.type` | The JSON-RPC error code, `tool_error` for an `isError` result, or the class of an `Error` that escaped with no response |
| `rpc.response.status_code` | The JSON-RPC error code |
| `network.transport` | `tcp` over HTTP, `pipe` over stdio |
| `rpc.system.name`, `jsonrpc.protocol.version` | `jsonrpc`, `2.0` |
| `clew.task.outcome` | On `clew.task.round`: `completed`, `failed`, `cancelled`, `input_required`, `lease_lost` or `handed_off`; `none` on `clew.step` |

High-cardinality keys go on spans only: `jsonrpc.request.id` (control characters removed, at most
64 characters), `mcp.protocol.version`, `mcp.resource.uri` (sanitised the same way),
`clew.task.id` and `clew.step.name`. `clew.task.id` is always the short task ID: the full ID is the
bearer capability for the task, so it never appears in an observation, an MDC key or a log line.
Session attributes (clew is stateless), the client's name and address, and argument, result and
prompt values are never recorded.

A refused call is attributed to the tool it named, since that is a registered name. A
`tasks/cancel` that takes effect is recorded on its request (`clew.task.id`), and the round it
stops ends `cancelled` as well. A round stopped because its lease was lost reports `lease_lost`,
even when the reason was a cancel on another node. The first round of a task runs on its own
thread and is not a child of the `tools/call` span that created it. A request that ends with no
response, because the client went away, has `error.type=none`; the audit records it as
`incomplete`.

**A running call's tags.** With Boot's opt-in active long-task timer, `gen_ai.tool.name` and
`gen_ai.prompt.name` read `none` while the call is running: the handler names its target once it
has been found, and the long-task timer takes its tags when the observation starts. The finished
timer and the span carry the names.

## Trace context

A client can put `traceparent`, `tracestate` and `baggage` in the request's `_meta`. The request
observation reads them from there, so with a tracer the client's span is the parent, over HTTP and
stdio alike. Without them, the parent is what the tracer's propagator falls back to: with the
OpenTelemetry bridge, the current span, which over HTTP is the server span of the HTTP request.

## Duration buckets

The request timer gets the semantic conventions' advisory boundaries, 0.01, 0.025, 0.05, 0.1,
0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 120 and 300 seconds, from a `MeterFilter` bean named
`clewOperationDurationBuckets`. `management.metrics.distribution.slo.mcp.server.operation.duration`
wins over them. To replace them, declare your own `MeterFilter` bean with that name.

## Your own names and keys

Declare a bean that implements `GlobalObservationConvention<ClewRequestObservationContext>` (or
`<ClewTaskObservationContext>`), which Boot registers on the `ObservationRegistry`. It replaces the
default convention for that context. Extend the default to change only what you must:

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

`DefaultClewRequestObservationConvention` and `DefaultClewTaskObservationConvention` are in
`org.jwcarman.clew.engine.observe`, with the contexts `ClewRequestObservationContext` and
`ClewTaskObservationContext`. A task convention whose `getName()` returns a name renames rounds and
steps alike, which is why steps carry `clew.task.outcome=none` too; `ObservationFilter` and
`ObservationPredicate` beans apply as Boot applies them to any observation.

## Turning observations off

`management.observations.enable.*` and `ObservationPredicate` beans see each observation's name.
`enable.mcp=false` turns off requests (`mcp.server.operation.duration`) only; `enable.clew=false`
turns off task rounds and steps; `enable.clew.task=false` turns off rounds only, and
`enable.clew.step=false` steps only. A task convention that renames them is switched by its own
name. Turning off requests also turns off their audit (see [Audit](#audit)); to drop a metric only,
use `management.metrics.enable.*`.

## MDC

While it handles a request or runs a task round, the engine sets these MDC keys, then restores each
key's previous value. It never clears the MDC, so your keys and the tracer's `traceId` and
`spanId` stay.

| Key | Set |
|---|---|
| `mcp.method` | On every request |
| `mcp.request.id` | On every request, sanitised and capped as `jsonrpc.request.id` |
| `mcp.tool` | During a `tools/call`, and in a task round |
| `mcp.execution.id` | During a `tools/call`, from when its execution ID is assigned, and in a task round |
| `mcp.task.id` | In a task round, on the runner's thread: the short ID |

`mcp.method` is `_OTHER` for a method that is not registered, and `mcp.tool` is set only for a
tool the caller may use. Over stdio the keys are set on the request's own thread, as over HTTP. To
show them in Boot's log pattern:

```properties
logging.pattern.level=%5p [%X{mcp.method:-},%X{mcp.request.id:-},%X{mcp.task.id:-}]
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
there, and `error.type=tool_error` on the observation. Neither is an infrastructure failure: a
dashboard of `error.type` values counts tool errors and JSON-RPC errors apart.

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
