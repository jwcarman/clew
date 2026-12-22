# Example: observability

A ranger station: a small MCP server whose spans, metrics and logs go over OTLP to Grafana's
[otel-lgtm](https://github.com/grafana/docker-otel-lgtm) stack (Loki, Grafana, Tempo and
Prometheus in one container). A provisioned dashboard, "clew MCP", shows clew's observations by
the names of the OpenTelemetry MCP semantic conventions: operations per second, latency
quantiles, errors by `error.type`, task round outcomes, step latency, recent traces and the logs
of a trace. The [Observability guide](https://jwcarman.org/clew/guides/observability/) describes
every name and key.

It needs Docker. Boot's Compose support starts the stack from `compose.yaml` and stops it when the
app exits.

## Run it

From the root of a fresh clone, build the clew modules this example needs once:

```shell
./mvnw install -DskipTests -DskipITs -pl examples/observability -am
cd examples/observability
../../mvnw spring-boot:run -Dspring-boot.run.arguments=--trailhead.traffic.enabled=true
```

The first start pulls `grafana/otel-lgtm` and waits for it to be healthy, about half a minute.
The server listens on <http://localhost:8097/mcp>. `--trailhead.traffic.enabled=true` turns on
`TrafficGenerator`, which calls the server twice a second (`trailhead.traffic.interval`), so the
dashboard fills by itself. Leave it out to send only your own requests (`requests.http`).

Open <http://localhost:3000> (no login), then Dashboards, "clew MCP". The metrics are pushed every
10 seconds and Prometheus queries look back a few minutes, so give the panels a minute or two.

Grafana uses host port 3000, bound to localhost on purpose: it logs everyone in as admin and the
OTLP receivers accept anything, so `compose.yaml` publishes nothing to the network. The OTLP
ports, 4317 and 4318, are published on ports Docker picks; Boot reads them and points the trace,
metric and log exporters there, so nothing names them.

The app logs a warning that it has no `clew.encryption.active-key`: it seals request state with a
key it generates at startup. Set one with `openssl rand -base64 32` for real use.

## Walk through it

1. **An error spike.** "Errors/s by error.type" has two lines: `1001`, the broken gauge's own
   JSON-RPC error, and `_OTHER`, a tool result with `isError: true`. The unknown tool's `-32602` is
   not there: a caller's mistake is not an error, though its `rpc.status_code` is on the metric.
   In PromQL a success has no `error_type` label, so failures are `error_type!=""`. The generator
   fails about one call in ten on purpose, so "Error ratio" is red.
   `1001` is an application code: JSON-RPC reserves -32768 to -32000, and MCP and clew use codes
   in that range, so an application's own codes go outside it.
2. **Open a trace.** "Recent MCP spans" lists the server's request spans, named
   `tools/call check_conditions`, `prompts/get trip_briefing`, `completion/complete trip_briefing`
   or `resources/read`, with their tool, `error.type` and `rpc.status_code`. Click a trace ID to
   open the trace; a failed span is in status ERROR, described by the JSON-RPC message.
3. **The parent and the link.** Every other request the generator sends is made inside an MCP
   CLIENT span, named and keyed as the conventions' client span is, and carries that span's
   `traceparent` in `_meta`. There the request span is a child of the client span, and the HTTP
   server span (`http post /mcp`, in a trace of its own) is attached as a link. Without `_meta`
   trace context, the HTTP span is the parent and there is no link. The client span records a
   failure by the server's rules too.
4. **A task.** Every tenth request starts `survey_trail` as a task. Each round is a root span,
   `clew.task.round survey_trail`, with a `clew.step checkpoint-n` child for each checkpoint. Every
   third survey is of an unknown trail and fails, so "Task rounds by outcome" shows `completed` and
   `failed`.
5. **From a trace to its logs.** Copy a trace ID into the `trace_id` box at the top of the
   dashboard: "Logs" shows that request's log lines. Each carries clew's MDC keys
   (`mcp.method.name`, `jsonrpc.request.id`, `gen_ai.tool.name`, `clew.execution.id`, and
   `clew.task.id` in a task round) as attributes. The image's Tempo data source also links each
   span to its logs.

The `method` and `tool` boxes filter the metric panels; the task panels, which have no method,
by `tool` only.

## What to make fail

| Input | Result | `error.type` | Span status |
|-------|--------|--------------|-------------|
| `check_conditions` with a known trail (`heron-marsh`) | success | absent | unset |
| `check_conditions` with any other trail | `isError: true` | `_OTHER` | ERROR, no description |
| `read_gauge` with gauge `broken` | JSON-RPC error `1001` | `1001` | ERROR, "Gauge offline" |
| `read_gauge` with any other gauge | success after 10 to 300 ms | absent | unset |
| A tool that does not exist | JSON-RPC error `-32602` | absent | unset |
| `trip_briefing` with an unknown trail | JSON-RPC error `-32602` | absent | unset |
| `survey_trail` with an unknown trail | a task that fails at its first checkpoint | absent on the round; `clew.task.outcome=failed` | unset |

The trail ids are in `trailhead://notices`: `cinder-ridge`, `heron-marsh`, `fernhollow-loop` and
`aspen-switchbacks`.

## How it is wired

| File | What it does |
|------|--------------|
| `pom.xml` | `spring-boot-starter-actuator` and `spring-boot-starter-opentelemetry` (the SDK, the OTLP exporters and the Micrometer tracing bridge), `opentelemetry-logback-appender-1.0` for logs, and `spring-boot-docker-compose` |
| `application.properties` | Samples every trace, sets the OTLP time unit (below), pushes metrics every 10 seconds, and turns on histograms for the task meters |
| `logback-spring.xml` | Boot's console logging plus the OpenTelemetry appender, which copies the MDC into each log record |
| `LogExport` | Installs Boot's `OpenTelemetry` into that appender, so logs are exported over OTLP with their trace ID |
| `compose.yaml` | The `grafana/otel-lgtm` service, and the dashboard mounted into its Grafana |
| `grafana/` | The dashboard (`clew-mcp.json`) and the provider file that loads it |
| `TrafficGenerator` | The traffic, on a schedule, when `trailhead.traffic.enabled` is true |

**The OTLP time unit.** The conventions measure `mcp.server.operation.duration` in seconds.
Micrometer's OTLP registry exports timers in milliseconds unless told otherwise, so this example
sets

```properties
management.otlp.metrics.export.base-time-unit=seconds
```

It is registry-wide: every timer the OTLP registry exports changes unit, not only clew's. In
Prometheus the series are `mcp_server_operation_duration_seconds_*`,
`clew_task_round_duration_seconds_*` and `clew_step_duration_seconds_*`, and the dotted keys
become labels with underscores (`mcp_method_name`, `gen_ai_tool_name`, `error_type`).

`clew.observability.record-client-address=true`, commented out in `application.properties`, adds
`client.address` and `client.port` to each request span. It is off by default, because an IP
address is personal data.

## Tests

`ObservabilityExampleTest` runs the app with an in-memory span exporter and checks the name,
status and keys of each kind of span above, the parent and link of trace context, and the
metric's tags. `DashboardTest` checks that the dashboard's queries use the current names. Neither
needs Docker: `../../mvnw test`.
