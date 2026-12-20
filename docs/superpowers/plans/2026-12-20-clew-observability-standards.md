# Observability Standards Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** clew's spans, metrics and MDC follow the OpenTelemetry MCP semantic conventions exactly,
and a new `examples/observability` app shows them in Grafana.

**Architecture:**
- The conventions in `clew-engine` emit a key only when it applies, so spans and OTLP metrics are
  exact. Tag keys therefore vary by operation, as the conventions have it; Micrometer's Prometheus
  registry keeps those series, which Task 1's `ClewMeterTagsTest` pins.
- A failed operation calls `Observation.error()` with a stackless signal whose message is the
  JSON-RPC error message. Micrometer's tracing handler then sets span status ERROR with that
  description, on any tracer bridge.
- One clew `PropagatingReceiverTracingObservationHandler` subclass, autoconfigured ahead of Boot's,
  links the ambient (HTTP) span when `_meta` carried the parent, and writes `client.address` and
  an integer `client.port` when the opt-in property is on.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Micrometer Observation 1.18, Micrometer Tracing 1.8.1
with the OpenTelemetry bridge, OpenTelemetry SDK 1.68.0 (Boot-managed), `micrometer-registry-prometheus`,
`grafana/otel-lgtm`, Boot's Docker Compose support.

**Spec:** the observability audit of 2026-12-20 (`observability-audit.md`, James's session
scratchpad; not in the repo). Executors do not have it: everything they need from it is in
"Rules" and "Decisions" below. The standard is the OpenTelemetry GenAI semantic-conventions repo,
main at `2c35770`, fetched 2026-12-20. Rules are cited by document and section, never by file.

## Global Constraints

- Every build passes `./mvnw -Pci verify`.
- No warning suppression (no `@SuppressWarnings`, `NOSONAR`). No star imports. No fully-qualified
  names in code.
- snake_case JUnit names with `@Nested`. No mocks. Awaitility for polling, never sleeps.
- Never catch `Error` or `Throwable`. `catch (RuntimeException)` only at the edges listed in
  `docs/notes/error-handling.md`.
- CHANGELOG `[Unreleased]`: Added-only, present tense, lines ≤100 characters, edited in place
  (pre-release: describe current behaviour, never "changed"/"removed").
- The docs site is the manual: `docs/guides/observability.md` and `llms.txt` must match the code.
- Spring-native first: Micrometer/Boot mechanisms, with clew adding only MCP glue.
- Never `mvn install` on a branch (`~/.m2` stays main's). Targeted tests while iterating
  (`-Dtest=...`), a module `-Pci verify` per task (`./mvnw -Pci verify -pl <module> -am`), and the
  full reactor only at the gate.
- Native: anything new reached by reflection needs runtime hints. Native acceptance
  (`./native-acceptance.sh`) is part of the gate.
- Ports: anything an agent starts uses 8093–8095. Never 8081 or 8091.
- `maven-dependency-plugin:analyze` runs in `-Pci`: declare every artifact a module's code uses
  directly, at the narrowest scope.
- `clew-spring-boot-autoconfigure/src/main/resources/META-INF/spring-configuration-metadata.json`
  is hand-written and tested by `ClewConfigurationMetadataTest`: a new property goes in it.

## Review Focus

1. **Prometheus tag keys.** Tag keys vary by operation, per the conventions: a tool call, a list
   and a step outside any tool carry different keys. That is safe on Prometheus with the Micrometer
   version clew uses (1.18.1): a real `PrometheusMeterRegistry` scrape keeps one series for each,
   none dropped, and no padding is needed. Task 1's `ClewMeterTagsTest` pins it, so a Micrometer
   upgrade that starts losing series fails the build.
2. **Boot's receiver handler backing off.** Boot declares `propagatingReceiverTracingObservationHandler`
   with `@ConditionalOnMissingBean`. A clew subclass registered first would remove it, and HTTP
   server spans would lose their incoming `traceparent`. Task 2 pins both beans present, and the
   HTTP span joining the client's trace.
3. **High-cardinality leaks.** No meter tag ever carries a step name, URI, request ID, task ID,
   client address or port, whatever is enabled. Task 1 and Task 5 pin each meter's tag keys to the
   allowed list.
4. **stdio.** There is no HTTP span and no network peer: a span without `_meta` is a root, with
   `_meta` its parent is the client's span, there is no link, and there is no `network.protocol.*`
   or `client.*` even with the opt-in on. Pinned in Tasks 2 and 5.
5. **Task rounds on worker threads.** A round's span is a root (no stale parent from a worker
   thread), its steps are its children, and the MDC on the worker carries the new keys. Task 6
   pins this.

Dashboards on old names are pinned by Task 8's dashboard test. Native image is covered by the
gate's native acceptance run.

## Rules (from the conventions)

- **OTel MCP server span, "Span name":** the first of `{mcp.method.name} {gen_ai.tool.name}`,
  `{mcp.method.name} {gen_ai.prompt.name}`, `{mcp.method.name}` whose attributes are all present.
- **OTel MCP server span, "Span status":** follow Recording Errors. If status is ERROR, the
  description SHOULD match `JSONRPCError.message`.
- **OTel MCP server span, note [1] on `error.type`:**
  - For a JSON-RPC error code that classifies as an error, it is that code as a string.
  - For an HTTP response that ends the operation in error without a JSON-RPC code, it is the HTTP
    status.
  - Otherwise (timeouts, transport errors) it is the canonical name of the exception or error.
  - For `CallToolResult.isError=true` it is `_OTHER`.
  - Conditionally Required: if and only if the operation fails.
- **OTel MCP server span, note [5] on `rpc.status_code`:**
  - -32700, -32600, -32601, -32602 and -32002 SHOULD NOT be considered errors.
  - Any other code SHOULD be.
  - It is set if the response has an error code, whether or not that code is an error.
- **OTel MCP server span, Attributes:**
  - `gen_ai.tool.name` and `gen_ai.prompt.name`: when the operation relates to a tool or prompt.
  - `gen_ai.operation.name=execute_tool`: only for a tool call (note [8]).
  - `jsonrpc.protocol.version`: Recommended when it is not `2.0`.
  - `mcp.protocol.version`: Recommended.
  - `client.address` and `client.port`: Recommended. `client.port` is an int. Behind a proxy,
    both describe the real client (notes [6], [7]).
  - `network.protocol.name` and `network.protocol.version`: when applicable.
- **OTel MCP, "Recording MCP transport":** stdio is `network.transport=pipe` with no
  `network.protocol.name`. Streamable HTTP is `tcp` and `http`.
- **OTel MCP, "Context propagation":** the server SHOULD use the context in `params._meta` as the
  parent, and SHOULD link the ambient context if present. MCP and transport contexts are
  independent.
- **OTel Recording errors, "Recording errors on spans":**
  - Leave the status unset on success.
  - On error, set ERROR and `error.type`, and set a description only when it adds information
    that is not sensitive.
- **OTel Recording errors, "Recording errors on metrics":** a successful operation SHOULD NOT
  include `error.type`, and a span and its metric carry the same `error.type`.
- **OTel metric `mcp.server.operation.duration`:**
  - Histogram, unit `s`.
  - Buckets `[0.01 … 300]`.
  - The same attributes as the span. `mcp.resource.uri` is Opt-In.
- **OTel Naming, "Namespaces owned by other registries" and "Recommendations for application
  developers":** `mcp.*` and `gen_ai.*` belong to the GenAI registry. App-specific names take an
  app prefix (`clew.`).
- **OTel Naming, "Instrument naming":** a duration histogram is `{operation}.duration`.

## Decisions

James's decisions (binding):

- **D1.** When `_meta` has no trace context, the HTTP span stays the parent. When it has one,
  that context is the parent and the MCP span links to the ambient (HTTP) span.
- **D2.** An `isError` tool result is `error.type=_OTHER`. The audit's `outcome` stays `tool_error`.
- **D3.** A call-start refusal (-32602 "Unknown tool", the method-security gate hiding a handler)
  is not an error. A proxy refusal (-32001) is. No marker is added.
- **D4.** Notifications and pre-dispatch rejections are not observed. The guide says so.
- **D5.** `client.address` and `client.port` are opt-in through
  `clew.observability.record-client-address`, off by default, and documented.
- **D6.** `completion/complete` with a prompt `ref` sets `gen_ai.prompt.name`, so the span is
  `completion/complete {prompt}`.
- **D7.** The registry's time unit is unchanged. The guide documents
  `management.otlp.metrics.export.base-time-unit=seconds` (property name checked in Boot
  4.2.1's `spring-boot-micrometer-metrics` metadata; it defaults to `milliseconds`).
- **D8.** Timeouts and disconnects get an `error.type` and status ERROR.
- **D9.** Step spans are named `clew.step {name}`.
- **D10.** The MDC keys leave the unregistered `mcp.*` names before 0.1.0.
- **D11.** Emit only the keys that apply; no padding. Task 1 proved that Micrometer 1.18.1's
  Prometheus registry keeps series whose tag keys differ (James's ruling: drop the padding).
  Micrometer's own `error` tag is dropped from clew's timers.
- Every other Deviation or Missing row of the audit is fixed:
  - caller-error codes are not counted as errors;
  - status ERROR carries the message;
  - `rpc.status_code` and canonical exception names are used;
  - `jsonrpc.protocol.version` is set only when not 2.0, which in clew is never;
  - `mcp.protocol.version` is on the metric;
  - `network.protocol.*` is set over HTTP;
  - the ambient span is linked;
  - the meters are named `clew.step.duration` and `clew.task.round.duration`;
  - steps no longer carry `clew.task.outcome`.

Planner decisions, where the audit offered options:

- **P1. Signal choice.** `Observation.error(new OperationFailed(message))` is the portable
  Micrometer route. The OTel-only `setStatus` route does nothing on Brave. `OperationFailed` is
  stackless.
  - An `isError` result and a cancel pass a null message: status ERROR with no description.
  - That keeps tool output off the span (Recording errors: no sensitive description).
  - `error.type` is always computed from the context's fields, never from the signal's class.
- **P2. Dropping `error`.** The `error`-tag drop is a global `MeterFilter` bean on clew's meter
  names, because OTLP metrics must be exact too.
- **P3. Timeout and disconnect values.** A timeout is `error.type=timeout`; a disconnect is
  `_OTHER`.
  - The HTTP-status option does not fit: clew never writes a status for a cancelled request.
    Before the hand-over Spring writes one, and after it the status was already 200.
  - `timeout` is the conventions' own example value.
- **P4. Protocol version.** `mcp.protocol.version` is low cardinality and bounded:
  `ProtocolVersion.CURRENT` when `ProtocolVersions.isSupported(v)`, else `_OTHER`. It is absent
  when the client sent none.
  - One key name means one value on span and metric, since Micrometer merges both sets onto the
    span. The raw value leaves the span.
- **P5. Client attributes.** `client.address` and `client.port` are written by the receiver
  tracing handler, on spans only. They never become `KeyValue`s, so they can never become tags,
  and the port is a long through `Span.tag(String, long)`.
- **P6. MDC names.** The MDC keys are the registered attribute names where one exists
  (`mcp.method.name`, `jsonrpc.request.id`, `gen_ai.tool.name`), else `clew.*`
  (`clew.execution.id`, `clew.task.id`).
- **P7. Round span name.** A round's span is `clew.task.round {gen_ai.tool.name}` (or
  `clew.task.round` with no tool), in step with `tools/call {tool}`.
- **P8. Failed rounds.** A failed round gets no `error.type` or status. It is not an audit
  Deviation or Missing row, and `clew.task.outcome=failed` already carries it.
- **P9. Example test.** The example's span test is a surefire `*Test`, not a `*IT`, because it
  needs no Docker: CI runs it, and `examples.skipITs` keeps governing Docker-backed ITs. Grafana
  is verified by hand from the README.
- **P10. Example ports.**
  - The app runs on 8095 and Grafana on host port 3000. `docs/examples.md`'s Port table lists both.
  - The OTLP ports 4317 and 4318 publish on ephemeral host ports, which Boot's Compose support
    reads. Boot's OTLP tracing factory reads both ports, so both must be published.

---

### Task 1: Attribute model (only keys that apply)

**Files:**
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/DefaultClewRequestObservationConvention.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/DefaultClewTaskObservationConvention.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/completion/CompletionHandlers.java` (after `argumentsVisibleTo` succeeds)
- Create: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation/ClewMeterTags.java`
- Modify: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation/ClewMetricsAutoConfiguration.java`
- Modify: `clew-spring-boot-autoconfigure/pom.xml`. Add `io.micrometer:micrometer-registry-prometheus` (optional). Move
  `spring-boot-micrometer-metrics` from test scope to optional compile scope, for `MeterRegistryCustomizer`.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java`,
  `ObservationEdgesTest.java`; create `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/observation/ClewMeterTagsTest.java`
- Modify: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservedServer.java`: register
  `CompletionHandlers` with a completer on prompt `greeting`'s `name` argument and one on resource
  template `item`'s `id`.

**Interfaces:**
- Produces, in `DefaultClewRequestObservationConvention`:
  - `STATUS_CODE = "rpc.status_code"`.
  - `NETWORK_PROTOCOL_NAME = "network.protocol.name"` and
    `NETWORK_PROTOCOL_VERSION = "network.protocol.version"`. Task 5 sets their values.
  - `COMPLETION_COMPLETE = "completion/complete"` (package-private, like `TOOLS_CALL`).
  - `public static final List<String> LOW_CARDINALITY_KEYS`, in this order: `mcp.method.name`,
    `gen_ai.tool.name`, `gen_ai.prompt.name`, `gen_ai.operation.name`, `error.type`,
    `rpc.status_code`, `mcp.protocol.version`, `network.transport`, `network.protocol.name`,
    `network.protocol.version`, `rpc.system.name`.
  - Removed: `NONE`, `JSONRPC_VERSION` and every `NO_*` constant. `TOOL_ERROR` stays until Task 3.
- Produces, in `DefaultClewTaskObservationConvention`:
  - `ROUND_KEYS = List.of(TOOL_NAME, OUTCOME)` and `STEP_KEYS = List.of(TOOL_NAME)`.
- Produces `ClewMeterTags` (package-private, final):
  - `static final String PAD`.
  - `static Map<String, List<String>> keysByMeter()`. It maps each clew meter name, and the same
    name plus `.active` (Boot's long-task timer), to its key list. The names are read from
    `DefaultClewRequestObservationConvention.NAME`, `DefaultClewTaskObservationConvention.ROUND.getName()`
    and `STEP.getName()`, so Task 6's renames flow through.
  - `static MeterFilter padMissingKeys()`.
  - `static MeterFilter dropMicrometerErrorTag()`.
- Produces beans in `ClewMetricsAutoConfiguration`:
  - `MeterFilter clewMeterErrorTag()`, named `clewMeterErrorTag`, global.
  - A nested `@Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({PrometheusMeterRegistry.class, MeterRegistryCustomizer.class})`
    declaring `MeterRegistryCustomizer<PrometheusMeterRegistry> clewPrometheusTagPadding()`.

> **Ruling (James, after Step 1):** under Micrometer 1.18.1 the Prometheus registry keeps series
> with differing tag keys, so there is no padding: no `PAD`, no `padMissingKeys()`, no Prometheus
> customizer, no `micrometer-registry-prometheus` at compile scope (test scope only), and
> `spring-boot-micrometer-metrics` stays test-scoped. `ClewMeterTagsTest` is a regression pin.
> Read Steps 1, 2, 8 and 9 and the Interfaces below with that ruling: ignore everything about
> padding.

- [ ] **Step 1: Write the padding-value test first (D11 verification)**

In `ClewMeterTagsTest`, `@Nested class Prometheus`:

```java
@Test
void an_empty_tag_value_keeps_both_series() {
  PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
  Timer.builder("pad.check").tags("a", "x", "b", "").register(registry).record(Duration.ofMillis(5));
  Timer.builder("pad.check").tags("a", "y", "b", "z").register(registry).record(Duration.ofMillis(5));
  String scrape = registry.scrape();
  assertThat(scrape).contains("a=\"x\"").contains("a=\"y\"").contains("b=\"\"");
}

@Test
void differing_tag_keys_lose_a_series() {
  // Two timers of one name, with keys {a} and {a, b}. The scrape lacks one of them.
}
```

`differing_tag_keys_lose_a_series` proves padding is needed under Micrometer 1.18.1. If the scrape
does not lack one, stop and report to James before writing the padding.

- [ ] **Step 2: Run it**

Run: `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest=ClewMeterTagsTest -Dsurefire.failIfNoSpecifiedTests=false`
- If it passes: `PAD = ""`.
- If it fails (the registry throws, or drops the series): `PAD = "none"`. Change the test to use
  `"none"` and record in the commit message that `""` was refused, with the error.
- Either way the test stays, named for the value chosen. Task 7 documents `PAD`.

- [ ] **Step 3: Write the failing engine tests**

In `ObservationTest.Requests`, replace `every_outcome_has_the_same_tag_keys` with the tests
below. Use the existing `ObservedServer` and recorder helpers. Assert keys with a new private
`lowKeys(Observation.Context)` beside `low`/`high` (the timer tests have `tagKeys(Meter)`).

```java
@Test
void a_successful_tool_call_has_only_the_keys_that_apply() {
  // tools/call echo, success
  assertThat(lowKeys(observed)).containsExactlyInAnyOrder(
      "mcp.method.name", "gen_ai.tool.name", "gen_ai.operation.name",
      "mcp.protocol.version", "network.transport", "rpc.system.name");
}

@Test
void a_resource_read_has_no_tool_prompt_operation_or_error_keys() { /* doesNotContainKeys */ }

@Test
void the_protocol_version_is_bounded() {
  // CURRENT → "2026-07-28"; an unsupported "1999-01-01" → "_OTHER"; none sent → key absent
}

@Test
void a_json_rpc_error_carries_rpc_status_code() {
  // code present → "rpc.status_code" = the code; "rpc.response.status_code" absent
}

@Test
void jsonrpc_protocol_version_is_never_emitted() { }
```

In `ObservationTest.Targets`:

```java
@Test
void a_completion_of_a_prompt_names_the_prompt() {
  // completion/complete with ref {type: ref/prompt, name: greeting}
  // contextual name "completion/complete greeting"; gen_ai.prompt.name = "greeting"
}

@Test
void a_completion_of_a_resource_template_names_no_prompt() {
  // contextual name "completion/complete"; no gen_ai.prompt.name key
}
```

In `ObservationEdgesTest.The_task_convention`, replace `the_tool_is_a_tag_and_its_absence_is_none`
with:
- `a_step_has_no_outcome_key`;
- `a_round_without_a_tool_has_no_tool_key`;
- `a_finished_round_carries_its_outcome`.

- [ ] **Step 4: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-engine -Dtest='ObservationTest,ObservationEdgesTest'`
Expected: FAIL. The keys are still present with `none`, and the key is `rpc.response.status_code`.

- [ ] **Step 5: Rework the request convention**

- `getLowCardinalityKeyValues` builds from `KeyValues.empty()` and adds only the keys that apply:
  - `mcp.method.name` (the method, else `_OTHER`), always.
  - `gen_ai.tool.name` and `gen_ai.operation.name=execute_tool` only on `tools/call` with a
    target.
  - `gen_ai.prompt.name` on `prompts/get` or `completion/complete` with a target.
  - `error.type` only when the current `errorType` logic yields a code, `tool_error` or a
    thrown class.
  - `rpc.status_code` when a code is set.
  - `mcp.protocol.version` per P4, when one was sent.
  - `network.transport` and `rpc.system.name=jsonrpc`, always.
- `PROTOCOL_VERSION` moves from the high-cardinality set to the low one.
- `namedTarget` also covers `completion/complete`.
- Rewrite the class Javadoc: keys appear only when they apply, and every value comes from what is
  registered.
- `CompletionHandlers.complete`: when `ref.isPrompt()` and `argumentsVisibleTo` returned a list,
  call `replay.observations().targetNamed(ref.name())`. The name matched a registered prompt, so
  it is bounded.
- `ClewObservations.stepContext` keeps reading the tool only for `tools/call`.

- [ ] **Step 6: Rework the task convention**

- The tool is added only when it is non-null, and the outcome only when it is non-null, so steps
  never carry it.
- Remove the "keeps the key" comment.

- [ ] **Step 7: Run the engine tests**

Also rewrite `ObservationEdgesTest.the_protocol_version_is_a_tag_only_when_there_is_one` for the
low-cardinality, bounded value (it asserts the high-cardinality set today).

Run: `./mvnw -q test -pl clew-engine -Dtest='Observation*Test,ClewMdcTest'`
Expected: PASS. Fix any other engine test that asserted `none` (grep `"none"` in
`clew-engine/src/test`).

- [ ] **Step 8: Write the padding and error-tag tests**

In `ClewMeterTagsTest`:

```java
@Test
void a_success_an_error_and_a_step_without_a_tool_all_reach_the_scrape() {
  // A PrometheusMeterRegistry with padMissingKeys() and dropMicrometerErrorTag().
  // ObservationRegistry + DefaultMeterObservationHandler(registry). Observe through ClewObservations:
  //  - a request context with a 200 result;
  //  - one with error code -32603;
  //  - a step outside any request.
  // The scrape has a line for each.
  // Each mcp_server_operation_duration_seconds_count line has the same label names
  // (the eleven keys, translated).
}

@Test
void micrometer_s_error_tag_is_dropped_from_clew_meters_only() {
  // Observation.error(new IllegalStateException()) on a clew request observation → its timer
  // has no "error" tag. On an observation named "other" the tag stays.
}

@Test
void meter_tags_never_carry_a_high_cardinality_key() {
  // After a resources/read with a URI and a step: no clew meter has jsonrpc.request.id,
  // mcp.resource.uri, clew.task.id, clew.step.name or error. Every key is in keysByMeter().get(name).
}
```

In `ClewObservationAutoConfigurationTest`, add `@Nested class Prometheus_padding`:
- `the_customizer_applies_only_to_the_prometheus_registry`: with `PrometheusMetricsExportAutoConfiguration`
  and a `SimpleMeterRegistry`, the simple registry's timer has no padded keys, and the Prometheus
  one has all of them.
- `without_prometheus_on_the_classpath_there_is_no_customizer`: `FilteredClassLoader(PrometheusMeterRegistry.class)`.

- [ ] **Step 9: Implement `ClewMeterTags` and the beans**

- `padMissingKeys().map(id)`: when `keysByMeter()` has `id.getName()`, return
  `id.withTags(missing)`, where `missing` is `Tag.of(key, PAD)` for each listed key absent from
  `id.getTags()`. Otherwise return `id` unchanged.
- `dropMicrometerErrorTag()`: `map(id)` returns `id.replaceTags(tags without "error")` for a
  name in `keysByMeter()`.
- The customizer calls `registry.config().meterFilter(ClewMeterTags.padMissingKeys())`.
- Javadoc on the customizer: why it exists (Micrometer's Prometheus registry requires one key set
  per name), and that keys from an application's own convention are not padded.

- [ ] **Step 10: Run the module tests, then the module gate**

Run: `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest='ClewMeterTagsTest,ClewObservationAutoConfigurationTest' -Dsurefire.failIfNoSpecifiedTests=false`, then
`./mvnw -Pci verify -pl clew-engine,clew-spring-boot-autoconfigure -am`
Expected: PASS, including the dependency analysis.

- [ ] **Step 11: Commit**

```bash
git add clew-engine clew-spring-boot-autoconfigure
git commit -m "feat(observe): emit only applicable keys; pad them for Prometheus"
```

---

### Task 2: Parent and link through a clew receiver tracing handler

**Files:**
- Create: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation/ClewReceiverTracingObservationHandler.java`
- Create: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation/ClewTracingAutoConfiguration.java`
- Modify: `clew-spring-boot-autoconfigure/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- Modify: `clew-spring-boot-autoconfigure/pom.xml`:
  - optional: `io.micrometer:micrometer-tracing` and `org.springframework.boot:spring-boot-micrometer-tracing`;
  - test: `io.micrometer:micrometer-tracing-bridge-otel`, `io.opentelemetry:opentelemetry-api`
    (`AttributeKey`, `StatusCode`, `SpanContext` and `SpanKind` in the Task 2, 3 and 5 tests),
    `io.opentelemetry:opentelemetry-sdk-testing`,
    `io.opentelemetry:opentelemetry-sdk-trace`, `org.springframework.boot:spring-boot-opentelemetry`,
    `org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry`.
  - `maven-dependency-plugin` `ignoredUnusedDeclaredDependencies`: add
    `io.micrometer:micrometer-tracing-bridge-otel` (and any other runtime-only test artifact
    `analyze` names), with a comment that Boot's tracing auto-configuration needs it at runtime.
- Test: create `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/observation/ClewTracingTest.java`

**Interfaces:**
- Produces `ClewReceiverTracingObservationHandler` (package-private, final). It extends
  `PropagatingReceiverTracingObservationHandler<ClewRequestObservationContext>`.
  - Constructor `(Tracer tracer, Propagator propagator)`.
  - `supportsContext`: `ClewRequestObservationContext` only.
  - `customizeExtractedSpan(context, builder)`: links the ambient span, as in Step 3.
  - `tagSpan(context, span)`: calls `super`. Task 5 extends it.
- Produces `ClewTracingAutoConfiguration`:
  - `@AutoConfiguration(after = MicrometerTracingAutoConfiguration.class)`,
    `@ConditionalOnClass(Tracer.class)`, `@ConditionalOnBean({Tracer.class, Propagator.class})`.
  - Bean `clewReceiverTracingObservationHandler`, with
    `@Order(MicrometerTracingAutoConfiguration.RECEIVER_TRACING_OBSERVATION_HANDLER_ORDER - 1)`.
    Boot groups tracing handlers first-match, in `@Order` order.
- Produces the harness in `ClewTracingTest`, which Tasks 3–6 reuse:
  - `private ApplicationContextRunner traced()`. It is web, with Boot's `ObservationAutoConfiguration`,
    `OpenTelemetrySdkAutoConfiguration`, `OpenTelemetryTracingAutoConfiguration`,
    `MicrometerTracingAutoConfiguration`, clew's engine, HTTP, metrics and tracing
    autoconfigurations, and Spring MVC.
  - An `InMemorySpanExporter` bean; Boot picks up `SpanExporter` beans.
  - `management.tracing.sampling.probability=1.0` and the replay key.
  - `private List<SpanData> spansNamed(InMemorySpanExporter, String)`, polled with Awaitility.
  - `post(MockMvc, String body)`, the async-dispatch loop already in `ClewObservationAutoConfigurationTest`.
  - The HTTP server span comes from Boot's `ServerHttpObservationFilter`. Add Boot's web MVC
    observation auto-configuration to the runner (find its class in `spring-boot-webmvc` 4.2.1's
    imports file), and `MockMvcBuilders...addFilters(filter)`.

- [ ] **Step 1: Write the failing tests**

`@Nested class Parent_and_link` in `ClewTracingTest`:

```java
@Test
void without_meta_context_the_http_span_is_the_parent_and_there_is_no_link() {
  SpanData mcp = one("tools/call greet"); SpanData http = one(name -> name.startsWith("http post"));
  assertThat(mcp.getParentSpanId()).isEqualTo(http.getSpanId());
  assertThat(mcp.getLinks()).isEmpty();
}

@Test
void with_meta_context_the_client_span_is_the_parent_and_the_http_span_is_linked() {
  // _meta.traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
  assertThat(mcp.getTraceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
  assertThat(mcp.getParentSpanId()).isEqualTo("00f067aa0ba902b7");
  assertThat(mcp.getLinks()).singleElement()
      .satisfies(link -> assertThat(link.getSpanContext().getSpanId()).isEqualTo(http.getSpanId()));
}

@Test
void the_http_span_still_joins_a_traceparent_header() {   // Review Focus 2
  // header traceparent → the http span's trace id is the header's
}

@Test
void boots_receiver_handler_and_clews_are_both_registered() {   // Review Focus 2
  assertThat(context).getBeans(PropagatingReceiverTracingObservationHandler.class).hasSize(2);
}

@Test
void a_baggage_only_meta_has_the_http_span_as_parent_and_no_link() {
  // _meta carries only "baggage": not a parent, so no link duplicating the ambient span
}
```

`@Nested class Stdio` (Review Focus 4). Serve stdin as `ClewObservationAutoConfigurationTest` does.

```java
@Test void without_meta_context_the_span_is_a_root() { /* parent span context invalid, no links */ }
@Test void with_meta_context_the_client_span_is_the_parent_and_nothing_is_linked() { }
```

`@Nested class Without_a_tracer`: `no_handler_without_a_tracer`.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest=ClewTracingTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL. There is no link, and the handler class does not exist.

- [ ] **Step 3: Implement the handler and its auto-configuration**

`customizeExtractedSpan`:
- `fromMeta` is true when any of `propagator.fields()`, excluding `baggage`, is a string key in
  `context.getCarrier()`. A `baggage`-only `_meta` leaves the ambient span as the parent, and a
  link would duplicate it.
- The ambient span is `getTracer().currentSpan()`. On HTTP it is the span the request thread's
  `ContextSnapshot` restored.
- If `fromMeta && ambient != null`, call `builder.addLink(new Link(ambient))`.
- Never call `setNoParent`, per D1.

`ClewTracingAutoConfiguration` is registered in the imports file after
`ClewMetricsAutoConfiguration`. Its `after = MicrometerTracingAutoConfiguration.class` makes Boot's
`@ConditionalOnMissingBean` receiver handler be evaluated before clew's exists, so Boot's bean
stays.

- [ ] **Step 4: Run the tests to verify they pass**

Run: as Step 2. Expected: PASS.

- [ ] **Step 5: Module gate and commit**

Run: `./mvnw -Pci verify -pl clew-spring-boot-autoconfigure -am`. Expected: BUILD SUCCESS.

```bash
git add clew-spring-boot-autoconfigure
git commit -m "feat(tracing): link the ambient span when _meta carries the parent"
```

---

### Task 3: Error classification and span status

**Files:**
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/jsonrpc/ErrorCodes.java`
- Create: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/OperationFailed.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/DefaultClewRequestObservationConvention.java` (`errorType`)
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/ClewEngine.java` (`handleRequest`, `recordResponse`)
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/jsonrpc/ErrorCodesTest.java` (create if absent),
  `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java`,
  `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/observation/ClewTracingTest.java`
- Modify: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservedServer.java`: add a tool
  `crashing` that throws an untranslated `IllegalStateException` (answered -32603 `Internal error`),
  and a tool `forbidden` that throws
  `ClewProtocolException(ProtocolError.of(ErrorCodes.FORBIDDEN, ErrorCodes.FORBIDDEN_MESSAGE))`
  (-32001). The existing `failing` is an `isError` result and `refusing` is -32602 `invalidParams`;
  neither yields -32603 or -32001.

**Interfaces:**
- Consumes: Task 2's `ClewTracingTest` harness.
- Produces, in `ErrorCodes`:
  - `RESOURCE_NOT_FOUND = -32002`.
  - `public static boolean isError(int code)`: false for -32700, -32600, -32601, -32602 and
    -32002, true otherwise.
- Produces `public final class OperationFailed extends RuntimeException`:
  - Constructor `(String description)`, with a nullable description. It calls
    `super(description, null, false, false)`.
  - Javadoc: never thrown; passed to `Observation.error` so a tracing handler marks the span
    ERROR with this description.
- Produces, in the convention:
  - `public static String errorTypeOf(Throwable thrown)`: the canonical name, else `getName()`
    when that is null (anonymous or local classes).
  - `TOOL_ERROR` is removed. An `isError` result uses `OTHER`.

- [ ] **Step 1: Write the failing tests**

`ErrorCodesTest`:
- `the_caller_errors_are_not_errors`: parameterized over the five codes.
- `every_other_code_is_an_error`: -32603, -32001, -32000, -32020, -32021, -32022, -32050.

`ObservationTest.Requests`:

```java
@Test void an_internal_error_is_an_error_with_its_message() {
  // crashing tool → -32603: error.type "-32603", rpc.status_code "-32603",
  // context.getError() isInstanceOf OperationFailed, hasMessage("Internal error")
}
@Test void an_unknown_tool_is_not_an_error() {
  // an unregistered tool name (or `refusing`) → -32602: rpc.status_code "-32602", no error.type key, context.getError() null
}
@Test void an_is_error_result_is_other_with_no_description() {
  // error.type "_OTHER", getError() OperationFailed with null message
}
@Test void a_forbidden_call_is_an_error() { /* forbidden tool → -32001 → error.type "-32001" */ }
@Test void an_escaping_exception_is_named_canonically() {
  // a nested exception class Outer.Inner → error.type "....Outer.Inner" (not "Outer$Inner")
}
```

Rename `an_is_error_result_sets_tool_error`, and update `a_json_rpc_error_sets_error_type_and_status_code`
to use a code that is an error.

`ClewTracingTest`, `@Nested class Status`:
- `an_internal_error_is_status_error_described_by_its_message`: `StatusCode.ERROR`, description
  `"Internal error"`.
- `an_is_error_result_is_status_error_without_a_description`: an empty description.
- `an_unknown_tool_leaves_the_status_unset`.
- `a_success_leaves_the_status_unset_and_has_no_error_type`.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-engine -Dtest='ErrorCodesTest,ObservationTest'`
Expected: FAIL. `isError` does not exist, and -32602 still has an `error.type`.

- [ ] **Step 3: Implement**

- `ClewEngine.handleRequest` keeps `observe(...)`, so Micrometer still records any `Throwable`
  and clew catches none.
  - It holds `Observation observation = observations.request(context)` before building the
    `GuardedSink`.
  - It passes `observation` into `recordResponse(observation, context, response)`.
- `recordResponse`:
  - `JsonRpcError` with `ErrorCodes.isError(code)` → `observation.error(new OperationFailed(error.message()))`.
  - A result with `isError` → `observation.error(new OperationFailed(null))`.
- The order in `errorType`:
  1. code set and `isError(code)` → the code;
  2. code set → none;
  3. `isError()` → `_OTHER`;
  4. Task 4 inserts cancels here;
  5. `getError()` non-null and not an `OperationFailed` → `errorTypeOf`;
  6. else none.
- Update the convention's and `ClewEngine`'s Javadoc.
- `AuditingObservationHandler` is unchanged: `outcome=tool_error` stays (D2).

- [ ] **Step 4: Run engine and tracing tests**

Run: `./mvnw -q test -pl clew-engine -Dtest='ErrorCodesTest,Observation*Test'`, then
`./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest='ClewTracingTest,AuditingObservationHandlerTest,ClewMeterTagsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS. Check in `ClewMeterTagsTest` that the timer of an `OperationFailed` has no
`error` tag.

- [ ] **Step 5: Module gate and commit**

Run: `./mvnw -Pci verify -pl clew-engine,clew-spring-boot-autoconfigure -am`

```bash
git add clew-engine clew-spring-boot-autoconfigure
git commit -m "feat(observe): classify JSON-RPC errors per semconv and set span status"
```

---

### Task 4: Timeouts and disconnects

**Files:**
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/ResponseSink.java`, `GuardedSink.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/ClewRequestObservationContext.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/DefaultClewRequestObservationConvention.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/ClewEngine.java`
- Modify: `clew-http/src/main/java/org/jwcarman/clew/http/RequestLifecycle.java`, `HttpResponseSink.java`, `ClewHttpController.java` (the `onTimeout` callbacks)
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java`,
  `clew-engine/src/test/java/org/jwcarman/clew/engine/GuardedSinkTest.java`,
  `clew-http/src/test/java/org/jwcarman/clew/http/RequestLifecycleTest.java`; create
  `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/observation/ClewTracingTimeoutIT.java`
- Modify: `clew-engine/src/test/java/org/jwcarman/clew/engine/RecordingSink.java`: add
  `timeOutByTransport()`, which sets both `cancelRequested()` and `timedOut()`.

**Interfaces:**
- Consumes: `OperationFailed` and the `errorType` order from Task 3.
- Produces:
  - `ResponseSink`: `default boolean timedOut() { return false; }`. Javadoc: true only once
    `cancelRequested()` is true and the cancel was the transport's time limit. A wrapping sink
    must forward it.
  - `GuardedSink.timedOut()` forwards it.
  - `RequestLifecycle`: `void timeOut()`, which records a timeout only if this call is the one that
    closes the request; `boolean isTimedOut()`. Implement `timeOut()` as a private
    `close(boolean timedOut)` that sets `timedOut` inside the `closed.getAndSet(true)` winner
    branch; `close()` delegates with `false`.
  - `HttpResponseSink.timedOut()` returns `lifecycle.isTimedOut()`.
  - `ClewRequestObservationContext`: `void setCancelled(boolean timedOut)`, `boolean isCancelled()`,
    `boolean isTimedOut()`.
  - The convention: `TIMEOUT = "timeout"`.

- [ ] **Step 1: Write the failing tests**

- `RequestLifecycleTest`:
  - `a_time_out_closes_and_is_remembered`;
  - `a_close_is_not_a_time_out`;
  - `a_time_out_after_a_close_is_not_remembered`. The first cause wins.
- `GuardedSinkTest`: `timed_out_is_forwarded`.
- `ObservationTest.Requests`. Extend the cancelled-request test with a sink whose
  `cancelRequested()` and `timedOut()` you control (`RecordingSink.timeOutByTransport()` for the
  timeout). The existing `a_cancelled_request_is_not_responded` asserts `getError()` is null, and
  must change: a cancelled request now carries an `OperationFailed`.
  - `a_timed_out_request_is_error_type_timeout`: `error.type` is `"timeout"`, `getError()` is an
    `OperationFailed` with a null message, and `isResponded()` is false.
  - `a_disconnected_request_is_error_type_other`: `"_OTHER"`.
- `ClewTracingTimeoutIT.a_request_past_clew_http_request_timeout_is_status_error_timeout`. MockMvc
  never fires `AsyncListener.onTimeout`, so this runs on a real embedded Tomcat
  (`TomcatServletWebServerAutoConfiguration`, a random port; `spring-boot-tomcat` and
  `spring-boot-web-server` are already test scope), like `ClewHttpTimeoutIT`, and posts with
  `java.net.http`. Use `clew.http.request-timeout=200ms` and a tool that blocks until interrupted.
  Await the span: `StatusCode.ERROR`, and attribute `error.type` is `"timeout"`.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-engine,clew-http -Dtest='ObservationTest,GuardedSinkTest,RequestLifecycleTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL on the missing methods.

- [ ] **Step 3: Implement**

- `ClewHttpController.startRequest` and `HttpResponseSink.open` register `onTimeout(lifecycle::timeOut)`.
  The error and completion callbacks keep `close()`.
- `ClewEngine`: the observed lambda becomes `respond(...)`, then `recordCancel(observation, context, sink)`.
  When `!sink.responded() && sink.cancelRequested()`, `recordCancel` calls
  `context.setCancelled(sink.timedOut())` and `observation.error(new OperationFailed(null))`.
- `errorType`, step 4 of the order: `isCancelled()` → `isTimedOut() ? TIMEOUT : OTHER`.
- Update `ResponseSink`'s and `ClewHttpController`'s Javadoc.

- [ ] **Step 4: Run the tests**

Run: as Step 2, then `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest='ClewTracingTest,AuditingObservationHandlerTest' -Dsurefire.failIfNoSpecifiedTests=false`.
The IT runs under failsafe: `./mvnw -q verify -pl clew-spring-boot-autoconfigure -am -Dit.test=ClewTracingTimeoutIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`
Expected: PASS. The audit still records `incomplete`.

- [ ] **Step 5: Module gate and commit**

Run: `./mvnw -Pci verify -pl clew-engine,clew-http,clew-spring-boot-autoconfigure -am`

```bash
git add clew-engine clew-http clew-spring-boot-autoconfigure
git commit -m "feat(observe): timeouts and disconnects are errors with error.type"
```

---

### Task 5: Network attributes and opt-in client address

**Files:**
- Create: `clew-engine/src/main/java/org/jwcarman/clew/engine/NetworkPeer.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/RequestContext.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/ClewObservations.java`, `ClewRequestObservationContext.java`, `DefaultClewRequestObservationConvention.java`
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/ClewEngine.java` (`observedRequest`)
- Modify: `clew-http/src/main/java/org/jwcarman/clew/http/ClewHttpController.java` (`startRequest`)
- Modify: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/ClewProperties.java`, `ClewEngineAutoConfiguration.java` (`clewObservations`), `observation/ClewReceiverTracingObservationHandler.java` (`tagSpan`), `src/main/resources/META-INF/spring-configuration-metadata.json`
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/NetworkPeerTest.java`, `RequestContextTest.java`, `observe/ObservationTest.java`; `ClewTracingTest`; `ClewMeterTagsTest`; `ClewConfigurationMetadataTest` (unchanged, must pass)
- Modify (callers broken by the signature changes):
  `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/actuate/AuditingObservationHandlerTest.java`,
  `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationEdgesTest.java` (`request(...)`),
  `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/ClewPropertiesTest.java`
  (line ~186, `new ClewProperties(null, null, replay, null, null, null)`)

**Interfaces:**
- Consumes: the `NETWORK_PROTOCOL_*` keys (Task 1) and the handler (Task 2).
- Produces:
  - `public record NetworkPeer(String protocolName, String protocolVersion, String clientAddress, int clientPort)`.
    - `public static NetworkPeer http(String servletProtocol, String remoteAddr, int remotePort)`
      gives name `http`, and the version after `HTTP/` with a trailing `.0` dropped for major
      version 2 or more: `HTTP/1.1`→`1.1`, `HTTP/1.0`→`1.0`, `HTTP/2.0`→`2`, `HTTP/3`→`3`.
    - `public NetworkPeer withoutClient()` keeps the name and version, with a null address and
      port 0.
  - `RequestContext`: a new last component `NetworkPeer peer`, nullable, null over stdio.
    - The existing 4- and 5-argument constructors delegate with `null`.
    - `withIdentity` and `withParamHeaders` keep it.
    - `withPeer(NetworkPeer)` is added.
    - `withoutHeaders()` keeps it; stdio never sets one.
  - `ClewObservations(ObservationRegistry registry, boolean recordClientAddress)`. A one-argument
    constructor delegates with `false`, and `NOOP` uses `false`.
  - `ClewRequestObservationContext` keeps its six-argument constructor, which delegates with a null
    peer, so `AuditingObservationHandlerTest`, `ObservationEdgesTest` and Task 1's `ClewMeterTagsTest`
    keep compiling. The seven-argument one takes `NetworkPeer peer` last, nullable, and there is
    `getPeer()`. It keeps Task 4's `setCancelled`.
  - The engine passes `peer` when `recordClientAddress`, else `peer.withoutClient()`, or null.
  - `ClewProperties.Observability(@DefaultValue("false") boolean recordClientAddress)` as the new
    last component `@DefaultValue Observability observability` (like its siblings), bound to
    `clew.observability.record-client-address`. Update `ClewPropertiesTest`.

- [ ] **Step 1: Write the failing tests**

- `NetworkPeerTest`:
  - `http_versions_are_normalised`, parameterized: `HTTP/1.1`→`1.1`, `HTTP/1.0`→`1.0`,
    `HTTP/2.0`→`2`, `HTTP/3`→`3`;
  - `without_client_drops_address_and_port`.
- `ObservationTest.Requests`:
  - `an_http_peer_adds_network_protocol_name_and_version`: low-cardinality `network.protocol.name=http`
    and `network.protocol.version=1.1`.
  - `stdio_has_no_network_protocol_keys`: no peer, so neither key.
- `ClewTracingTest`, `@Nested class Client_address`:

```java
@Test void off_by_default_no_client_attributes() { /* attributes lack client.address, client.port */ }
@Test void opted_in_the_span_has_client_address_and_an_integer_port() {
  // clew.observability.record-client-address=true; MockMvc remoteAddr 127.0.0.1
  assertThat(span.getAttributes().get(AttributeKey.stringKey("client.address"))).isEqualTo("127.0.0.1");
  assertThat(span.getAttributes().get(AttributeKey.longKey("client.port"))).isNotNull();
  assertThat(span.getAttributes().get(AttributeKey.stringKey("client.port"))).isNull();
}
@Test void opted_in_stdio_still_has_no_client_attributes() { }   // Review Focus 4
```

- `ClewMeterTagsTest`: `opted_in_meters_still_carry_no_client_key` (Review Focus 3).
- `ClewObservationAutoConfigurationTest`: `the_property_reaches_clew_observations`.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-engine -Dtest='NetworkPeerTest,RequestContextTest,ObservationTest'`
Expected: FAIL on the missing `NetworkPeer`.

- [ ] **Step 3: Implement**

- `ClewHttpController.startRequest` adds
  `.withPeer(NetworkPeer.http(servletRequest.getProtocol(), servletRequest.getRemoteAddr(), servletRequest.getRemotePort()))`.
  With `server.forward-headers-strategy`, Boot makes these the real client (OTel MCP server span,
  note [6]).
- The convention adds `network.protocol.name` and `network.protocol.version` when the peer is
  non-null.
- `ClewReceiverTracingObservationHandler.tagSpan`: after `super`, when `getPeer()` has a non-null
  `clientAddress`, call `span.tag("client.address", address)` and
  `span.tag("client.port", (long) port)`.
- Add the `clew.observability` group and property to the metadata JSON, with a description
  saying it is off by default and that an IP address is personal data.

- [ ] **Step 4: Run the tests**

Run: as Step 2, then `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest='ClewTracingTest,ClewMeterTagsTest,ClewObservationAutoConfigurationTest,ClewConfigurationMetadataTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS.

- [ ] **Step 5: Module gate and commit**

Run: `./mvnw -Pci verify -pl clew-engine,clew-http,clew-stdio,clew-spring-boot-autoconfigure -am`

```bash
git add clew-engine clew-http clew-spring-boot-autoconfigure
git commit -m "feat(observe): network.protocol over HTTP; opt-in client.address and client.port"
```

---

### Task 6: Task and step names, and MDC keys

**Files:**
- Modify: `clew-engine/src/main/java/org/jwcarman/clew/engine/observe/DefaultClewTaskObservationConvention.java`, `ClewObservations.java` (Javadoc), `ClewMdc.java`
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/observe/ObservationTest.java`, `ObservationEdgesTest.java`, `ClewMdcTest.java`;
  `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/observation/ClewObservationAutoConfigurationTest.java`, `ClewTracingTest.java`

**Interfaces:**
- Consumes: `ROUND_KEYS`, `STEP_KEYS` and `ClewMeterTags.keysByMeter()` (Task 1).
- Produces:
  - `ROUND` is named `clew.task.round.duration`, and `STEP` is named `clew.step.duration`.
  - Constants `ROUND_SPAN = "clew.task.round"` and `STEP_SPAN = "clew.step"`.
  - `getContextualName(context)`:
    - a step is `clew.step {stepName}`;
    - a round is `clew.task.round {toolName}`, or `clew.task.round` with no tool.
  - `ClewMdc`: `METHOD = "mcp.method.name"`, `REQUEST_ID = "jsonrpc.request.id"`,
    `TOOL = "gen_ai.tool.name"`, `EXECUTION_ID = "clew.execution.id"`, `TASK_ID = "clew.task.id"`.

- [ ] **Step 1: Write the failing tests**

- `ObservationEdgesTest.The_task_convention`:
  - `rounds_and_steps_have_duration_meter_names`;
  - `a_step_span_is_named_after_the_step`: `"clew.step forecast"`;
  - `a_round_span_is_named_after_its_tool`, and `a_round_without_a_tool_is_clew_task_round`.
- `ClewMdcTest`: change the expected keys to the five new names, and add
  `no_key_is_an_unregistered_mcp_name`: none of the five starts with `mcp.` except `mcp.method.name`.
- `ClewObservationAutoConfigurationTest.BootsSwitches`: update the expected names. Then:
  - `enable.clew.task=false` still turns off rounds only;
  - `enable.clew.step=false` steps only;
  - `enable.clew=false` both.
- `ClewTracingTest`, `@Nested class Tasks` (Review Focus 5), on the memory store. A task tool with
  two `ctx.step` calls, driven over HTTP:
  - `a_round_is_a_root_span`: span `clew.task.round survey` has an invalid parent span context.
  - `steps_are_children_of_their_round`: each `clew.step …` span's parent is the round's span ID.
  - `the_round_logs_with_the_new_mdc_keys`: capture with a Logback `ListAppender`. The round's
    log events carry `clew.task.id` and `gen_ai.tool.name`, and no key starts `mcp.task`.
- `ClewMeterTagsTest`: `task_meters_carry_only_their_applicable_keys_under_their_new_names`.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl clew-engine -Dtest='ObservationEdgesTest,ClewMdcTest,ObservationTest'`
Expected: FAIL on the names.

- [ ] **Step 3: Implement**

Rename the constants and add `getContextualName`. Step names are client-independent but may be
computed (`"checkpoint-" + n`). They stay off metrics: `clew.step.name` is high-cardinality, and
`STEP_KEYS` has only the tool. Say so in the convention's Javadoc. Update `ClewObservations`'s
`observeStep` Javadoc to the new names.

- [ ] **Step 4: Run the tests**

Run: as Step 2, then `./mvnw -q test -pl clew-spring-boot-autoconfigure -am -Dtest='ClewObservationAutoConfigurationTest,ClewTracingTest,ClewMeterTagsTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS.

- [ ] **Step 5: Module gate and commit**

Run: `./mvnw -Pci verify -pl clew-engine,clew-spring-boot-autoconfigure -am`

```bash
git add clew-engine clew-spring-boot-autoconfigure
git commit -m "feat(observe): duration meter names, named step and round spans, semconv MDC keys"
```

---

### Task 7: Guide, llms.txt and CHANGELOG

The guide is rewritten once here, not piecemeal in Tasks 1–6. Every one of those tasks changes the
same tables, and the reviewer judges the manual as a whole against the finished code.

**Files:**
- Modify: `docs/guides/observability.md`, `llms.txt` (the observations bullet, about lines 98–104),
  `CHANGELOG.md` (the observability entries under `[Unreleased] / Added`, about lines 892–909)
- Modify: `docs/notes/observability-semconv.md`. It is published (`mkdocs.yml` nav includes `notes/`)
  and contradicts the new behaviour. Correct, in place:
  - The attribute table: `rpc.response.status_code` becomes `rpc.status_code`, set whenever the
    response has an error code, even a caller-error code; `mcp.protocol.version` is bounded
    (`_OTHER` for an unsupported value) and present only when the client sent one;
    `jsonrpc.protocol.version` is never set (clew speaks only 2.0); `gen_ai.prompt.name` also
    covers `completion/complete` with a prompt ref; add `network.protocol.name` and
    `network.protocol.version` over HTTP.
  - "Left out on purpose": `client.address` and `client.port` are opt-in through
    `clew.observability.record-client-address`, and `network.protocol.version` is no longer left out.
  - Errors: caller-error codes (-32700, -32600, -32601, -32602, -32002) are not errors and carry no
    `error.type`; an `isError` result is `error.type=_OTHER` (not `tool_error`) with status ERROR
    and no description; a JSON-RPC error is status ERROR described by its message; timeouts are
    `timeout` and disconnects `_OTHER`; the audit outcome stays `tool_error`.
  - Trace context: when `_meta` carries the parent, the HTTP span is linked, not dropped.

**Interfaces:**
- Consumes: every name and constant of Tasks 1–6, `ClewMeterTags` (Task 1) and the property
  `clew.observability.record-client-address` (Task 5).

- [ ] **Step 1: Rewrite `docs/guides/observability.md`**

Keep its section order, and change what each says:
- **Observations table.**
  - `mcp.server.operation.duration`: span `{method} {target}` for `tools/call`, `prompts/get` and
    `completion/complete` with a prompt ref.
  - `clew.task.round.duration`: span `clew.task.round {tool}`.
  - `clew.step.duration`: span `clew.step {step}`.
- **Keys.**
  - Each key is present only when it applies, per the OTel MCP conventions.
  - The table lists `rpc.status_code`, the `error.type` rules (error codes only, `_OTHER` for
    `isError`, `timeout`, `_OTHER` for a disconnect, the canonical exception name),
    `mcp.protocol.version` (bounded), `network.protocol.*` over HTTP, and `clew.task.outcome` on
    rounds only.
  - Say that `jsonrpc.protocol.version` is never set, because clew speaks only 2.0.
- **New "Errors and span status".**
  - List the codes that are not errors.
  - Status ERROR's description is the JSON-RPC message.
  - An `isError` result is ERROR with no description.
  - D3: a call-start refusal is -32602 and not an error, while a refusal in the proxy is -32001
    and is one.
- **New "What is not observed" (D4).** Notifications, and rejections before dispatch: parse
  errors, header mismatches, an unsupported header version, a bad `_meta`. Over HTTP, Boot's
  `http.server.requests` still records those exchanges.
- **"Trace context".** D1, the link, and stdio (a root, or the client's span; no link).
- **New "Client address".** The property, off by default, personal data, spans only, the port
  as an int, `server.forward-headers-strategy`.
- **New "Prometheus and OTLP".**
  - Tag keys vary by operation: a key is present only when it applies, so a success has no
    `error_type`. Query with `error_type!=""` or `absent`-style selectors, not a placeholder value.
  - Prometheus keeps those series with the Micrometer version clew uses; `ClewMeterTagsTest` pins
    it.
  - Micrometer's `error` tag is dropped from clew's meters.
  - For OTLP, set `management.otlp.metrics.export.base-time-unit=seconds` (D7) so the histogram
    is in seconds as the conventions require. Say that it is registry-wide.
- **"A running call's tags".** The tool and prompt keys are absent, not `none`.
- **"Your own names and keys".** Drop the sentence about steps carrying `clew.task.outcome=none`.
- **"Turning observations off".** The prefixes still match the new names.
- **"MDC".** The new keys and a `logging.pattern.level` using them.
- **"Audit".** `outcome=tool_error` beside `error.type=_OTHER`.
- **New "What is not observed" addendum.** An exception that escapes the engine is recorded by its
  canonical name, with status ERROR. The -32603 the transport then writes is not on the span or the
  metric.
- **End.** Link to the example with the absolute GitHub URL, as `docs/examples.md` does:
  `https://github.com/jwcarman/clew/tree/main/examples/observability`. A relative link out of
  `docs/` breaks `mkdocs build --strict`.

- [ ] **Step 1b: Update `docs/notes/observability-semconv.md`**

Make the corrections listed under Files for that note. Re-read it against the finished code, with
the same attention as the guide.

- [ ] **Step 2: Update `llms.txt` and the CHANGELOG**

- `llms.txt`: the three observation names, "keys only when they apply",
  `clew.observability.record-client-address`, and the OTLP base-time-unit property.
- CHANGELOG: edit the existing Added entries in place, in present tense, with lines ≤100
  characters. Then add entries for:
  - the link;
  - span status;
  - the opt-in client address;
  - the `error`-tag filter and the keys-vary-by-operation rule;
  - the new MDC keys.

- [ ] **Step 3: Verify the docs against the code**

Run: ``grep -n 'rpc.response.status_code\|tool_error\|`none`\|mcp\.tool`\|mcp\.task\.id' docs/guides/observability.md docs/notes/observability-semconv.md llms.txt``
Expected: only the audit's `outcome=tool_error` lines match.

The names `` `clew.task.round` `` and `` `clew.step` `` are legitimate span prefixes (P7), so they are
not in that pattern. Check the meter names separately:
`grep -n 'clew_task_round_seconds\|clew_step_seconds\|clew\.task\.round` meter\|clew\.step` meter' docs/guides/observability.md llms.txt`
Expected: no match.

Run: `mkdocs build --strict` if `mkdocs.yml` is set up locally, else skip.
Expected: no warnings.

- [ ] **Step 4: Commit**

```bash
git add docs/guides/observability.md docs/notes/observability-semconv.md llms.txt CHANGELOG.md
git commit -m "docs: observability follows the OTel MCP conventions"
```

---

### Task 8: `examples/observability`

**Files:**
- Create: `examples/observability/pom.xml`. The parent is `clew-examples`, the artifactId
  `example-observability`, and it uses `spring-boot-maven-plugin`, like `examples/tasks/pom.xml`.
- Create, under `examples/observability/src/main/java/org/jwcarman/clew/examples/observability/`:
  - `RangerStationApp.java`;
  - `ConditionTools.java`;
  - `SurveyTools.java`;
  - `BriefingPrompts.java`;
  - `NoticeResources.java`;
  - `TrafficGenerator.java`;
  - `LogExport.java`.
- Create, under `examples/observability/src/main/resources/`: `application.properties` and
  `logback-spring.xml`.
- Create: `examples/observability/compose.yaml`, `examples/observability/grafana/dashboards.yaml`,
  `examples/observability/grafana/clew-mcp.json`
- Create: `examples/observability/README.md`, `requests.http`, `http-client.env.json`
- Create: `examples/observability/src/test/java/org/jwcarman/clew/examples/observability/ObservabilityExampleTest.java`, `DashboardTest.java`
- Modify: `examples/pom.xml` (modules), `.github/workflows/examples.yml` (the `-pl` list),
  `docs/examples.md` (table row, run section and Port table), `CHANGELOG.md` (the example-apps line,
  which lists "http, tasks, secured and stdio"), `llms.txt` (the Examples line, "four runnable
  apps": five, adding observability)
- Modify: `examples/example-test-support/src/main/java/org/jwcarman/clew/examples/support/McpTestClient.java`:
  `send` merges into an existing `_meta` (`sent.withObjectProperty("_meta")`) instead of replacing
  it; add a test in example-test-support if it has tests. `TrafficGenerator` uses the same merge
  rule. Prefer one helper that builds the headers and `_meta`, so the generator does not duplicate
  the client.

**Interfaces:**
- Consumes: every span and meter name and key from Tasks 1–6.
- Produces, in the example: tools `check_conditions(trailId)`, `read_gauge(gaugeId)`,
  `plan_route(trailId)` and `survey_trail(trailId, checkpoints)`; the prompt `trip_briefing(trailId)`
  with a completion on `trailId`; the resource `trailhead://notices`; the template
  `trailhead://trails/{id}`.

The example's contents:

- **Dependencies:**
  - `clew-streamable-http-spring-boot-starter`, `spring-boot-starter-actuator` and
    `spring-boot-starter-opentelemetry`;
  - `spring-boot-docker-compose` (runtime, optional, as in tasks);
  - `io.micrometer:micrometer-tracing` (the generator uses `Tracer` and `Propagator`);
  - `io.opentelemetry:opentelemetry-api`;
  - `io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0`. It is not Boot-managed:
    pin it with a property in this pom, at the release built on `opentelemetry-api` 1.68.x.
    `2.33.1-alpha` is in `~/.m2` but is built on 1.67.0. If no release is built on 1.68.x, keep
    `2.33.1-alpha` and note in the pom comment that Boot's BOM lifts the API to 1.68.0. Check with
    `./mvnw dependency:tree -pl examples/observability`.
  - Test: `example-test-support`, `spring-boot-test`, `assertj-core`, `awaitility`,
    `io.micrometer:micrometer-core` (for `MeterRegistry`; `io.micrometer` is not in the examples'
    ignore list), `opentelemetry-sdk-testing` and `opentelemetry-sdk-trace`. Also Boot 4.2.1's test
    auto-configuration that turns tracing and metrics back on in `@SpringBootTest`. Boot turns
    them off in tests; in 4.x the annotations are `@AutoConfigureTracing` and `@AutoConfigureMetrics`.
    Check the artifact that holds them on Maven Central for 4.2.1.
- **Tools.** Each failure shape is deterministic, chosen by input:
  - `check_conditions`: a known trail succeeds. An unknown one throws `ClewToolException`, an
    `isError` result.
  - `read_gauge`: gauge `broken` throws `ClewProtocolException(ProtocolError.of(-32050, "Gauge offline"))`.
    Other gauges succeed after a short random 10–300 ms of work, for the latency panels.
  - `plan_route`: two `ctx.step`s, `forecast` and `route`.
  - `survey_trail`: `@ClewTask`, with `ctx.step("checkpoint-" + n)` for each checkpoint.
- **`TrafficGenerator`.**
  - `@Component @ConditionalOnProperty("trailhead.traffic.enabled")`, with `@EnableScheduling` on
    the app.
  - Every `trailhead.traffic.interval`, default `500ms`, it POSTs a weighted mix to its own
    `/mcp` with `java.net.http`. It sends the headers and `_meta` that `McpTestClient` sends.
  - The mix:
    - mostly `check_conditions` and `read_gauge` successes;
    - some `isError` calls, some `broken` gauges, some unknown tools (-32602);
    - `plan_route`, `prompts/get`, `completion/complete`, both resource reads, and a
      `survey_trail` every tenth tick.
  - Every other call opens a CLIENT span (`tracer.spanBuilder().kind(Span.Kind.CLIENT)`) and
    injects it into `_meta` with the `Propagator`, so Tempo shows both parent shapes of D1. It merges
    into `_meta`, as `McpTestClient.send` now does.
  - It records the server port from an `@EventListener(WebServerInitializedEvent.class)`
    (`event.getWebServer().getPort()`), and skips ticks until it has one. `local.server.port` is set
    only after the web server starts, so an `@Value` constructor argument would fail startup.
- **`LogExport`.** An `InitializingBean` calling `OpenTelemetryAppender.install(openTelemetry)`.
  `logback-spring.xml` adds the `OpenTelemetryAppender` beside Boot's console appender. Follow
  Boot 4.2's reference section on OpenTelemetry logging.
- **`application.properties`:**
  - `server.port=8095`, `spring.application.name=trailhead-observability`;
  - `management.tracing.sampling.probability=1.0`;
  - `management.otlp.metrics.export.base-time-unit=seconds`, `management.otlp.metrics.export.step=10s`;
  - `management.metrics.distribution.percentiles-histogram.clew.step.duration=true`, and the same
    for `clew.task.round.duration`;
  - a commented `# clew.observability.record-client-address=true`.
- **`compose.yaml`:**
  - The license header and a comment: "Started by Spring Boot's Docker Compose support".
  - Service `lgtm`, image `grafana/otel-lgtm:<newest release tag>`. Pin it, never `latest`.
  - Ports `"3000:3000"`, `"4317"` and `"4318"`. Boot reads the ephemeral OTLP ports (P10).
  - Volumes mount `grafana/dashboards.yaml` and `grafana/clew-mcp.json` where the image's Grafana
    provisions dashboards. Read the path first:
    `docker run --rm --entrypoint sh grafana/otel-lgtm:<tag> -c 'ls -R /otel-lgtm/grafana/conf/provisioning'`.
    Read the datasource UIDs from its `datasources` file.
- **`clew-mcp.json`.** Written for OTLP-to-Prometheus names: dots become underscores, and the
  unit `s` adds `_seconds`. Check the real names in Step 5 before finishing. Panels:
  - Operations/s by `mcp_method_name`, and by `gen_ai_tool_name`:
    `sum by (mcp_method_name) (rate(mcp_server_operation_duration_seconds_count[$__rate_interval]))`.
  - p50, p95 and p99 latency by method and by tool:
    `histogram_quantile(0.95, sum by (le, mcp_method_name) (rate(mcp_server_operation_duration_seconds_bucket[$__rate_interval])))`.
  - Error rate by `error_type`: `sum by (error_type) (rate(...count{error_type!=""}[$__rate_interval]))`,
    with a stat of the error ratio.
  - Task outcomes: `sum by (clew_task_outcome) (increase(clew_task_round_duration_seconds_count[$__range]))`.
    Step latency p95 by `gen_ai_tool_name` from `clew_step_duration_seconds_bucket`.
  - Recent traces: a Tempo table with `{ resource.service.name = "trailhead-observability" && span.mcp.method.name != nil }`.
  - Logs: Loki, `{service_name="trailhead-observability"}`, with a `trace_id` textbox variable
    applied as `| trace_id=~"$trace_id"`.
- **`README.md`.** Follow `examples/tasks/README.md`'s shape:
  - what it shows, and the prerequisites (Docker);
  - the install line from `docs/examples.md`, then `../../mvnw spring-boot:run -Dspring-boot.run.arguments=--trailhead.traffic.enabled=true`;
  - open `http://localhost:3000`, then the "clew MCP" dashboard;
  - a walkthrough: an error spike by `error.type`; click a trace; the parent and link; a task's
    root round span with its step children; from the trace ID to its logs;
  - the D7 property and why it is set;
  - a table of the failure inputs.
- **`docs/examples.md`.** A row: `observability`, "Spans, metrics and logs in Grafana (OTel
  semconv)", 8095, Docker. Add 8095 and Grafana's 3000 to the Port table too.

- [ ] **Step 1: Write the failing tests**

`ObservabilityExampleTest`:
- `@SpringBootTest(webEnvironment = RANDOM_PORT)` with the tracing and metrics test annotations,
  `management.otlp.metrics.export.enabled=false`, and a `@TestConfiguration` with an
  `InMemorySpanExporter` bean.
- It sets `management.tracing.export.otlp.enabled=false` and
  `management.logging.export.otlp.enabled=false`, and registers the replay key with
  `@DynamicPropertySource` and `TestKeys`, as `HttpExampleTest` does.
- It uses `McpTestClient`, and `client.send(...)` with a raw `_meta` traceparent for the link
  case (`send` merges into `_meta`; see Files).
- Each test awaits its span with Awaitility. `@Nested` classes:

```java
class Tools {
  @Test void a_success_is_unset_with_tool_keys_and_no_error_type() {
    // "tools/call check_conditions": SERVER, UNSET, gen_ai.tool.name, gen_ai.operation.name=execute_tool,
    // network.transport=tcp, network.protocol.name=http, mcp.protocol.version; no error.type,
    // jsonrpc.protocol.version or client.address
  }
  @Test void an_is_error_result_is_error_other() { }
  @Test void a_protocol_error_is_error_with_its_code_and_message() {
    // read_gauge broken: ERROR, description "Gauge offline", error.type "-32050", rpc.status_code "-32050"
  }
  @Test void an_unknown_tool_is_unset_with_status_code_only() { /* name "tools/call", rpc.status_code -32602 */ }
  @Test void steps_are_named_children_of_the_call() { /* "clew.step forecast", "clew.step route" */ }
}
class Prompts_and_resources {
  @Test void a_prompt_is_named() { }                    // "prompts/get trip_briefing"
  @Test void a_completion_names_its_prompt() { }        // "completion/complete trip_briefing"
  @Test void a_resource_read_carries_its_uri_not_in_its_name() { }
  @Test void a_template_read_carries_its_uri_not_in_its_name() { }
}
class Tasks {
  @Test void a_round_is_a_root_with_step_children() { } // "clew.task.round survey_trail", parent invalid
}
class Trace_context {
  @Test void a_meta_parent_is_used_and_the_http_span_is_linked() { }
  @Test void without_meta_the_http_span_is_the_parent() { }
}
class Metrics {
  @Test void the_timers_carry_no_error_tag_and_success_no_error_type() {
    // MeterRegistry bean: every mcp.server.operation.duration timer lacks "error", and the success
    // timer lacks "error.type"
  }
}
```

`DashboardTest` parses `grafana/clew-mcp.json` with Jackson (`Path.of("grafana/clew-mcp.json")`;
Maven runs tests from the module directory). It concatenates every `expr` and `query`:
- `queries_use_only_the_current_names`: no `rpc_response_status_code`, `tool_error`,
  `error_type!="none"`, `clew_task_round_seconds`, `clew_step_seconds`, `mcp_tool` or
  `jsonrpc_protocol_version`;
- `queries_cover_every_panel_the_readme_names`: the expressions mention
  `mcp_server_operation_duration_seconds_bucket`, `error_type`, `clew_task_outcome`,
  `clew_step_duration_seconds_bucket`, and the Tempo and Loki datasource UIDs.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q test -pl examples/observability -am -Dtest='ObservabilityExampleTest,DashboardTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL. Nothing exists yet.

- [ ] **Step 3: Build the app, compose file, dashboard and README as described above**

- [ ] **Step 4: Run the tests**

Run: as Step 2. Expected: PASS, with no Docker running.

- [ ] **Step 5: Verify it by hand with Docker**

Build the branch with `./mvnw -q package -DskipTests -pl examples/observability -am`, then run the
repackaged jar from `examples/observability`, so Boot's Compose support finds `compose.yaml`:
`java -jar target/example-observability-*.jar --trailhead.traffic.enabled=true`. From the repo
root, add `--spring.docker.compose.file=examples/observability/compose.yaml`.
`spring-boot:run` would resolve clew from `~/.m2`, which is main's (never `install` on a branch),
and would show the old names. The README keeps the `spring-boot:run` line for users, who install
first. After a minute:
- `curl -s 'http://localhost:3000/api/datasources/proxy/uid/<prometheus uid>/api/v1/label/__name__/values' | tr , '\n' | grep -E 'mcp_|clew_'`
  lists `mcp_server_operation_duration_seconds_bucket`, `clew_task_round_duration_seconds_bucket`
  and `clew_step_duration_seconds_bucket`. If the translated names differ, fix the dashboard and
  `DashboardTest` to the real names.
- `.../api/v1/label/error_type/values` contains `_OTHER` and `-32050`, and has no `none`.
- The dashboard shows data in every panel. A trace opens in Tempo, and its trace ID finds its
  logs in Loki.
- Stop the app; Boot stops the compose services.

- [ ] **Step 6: Module gate and commit**

Run: `./mvnw -Pci verify -pl examples/observability -am`. Expected: BUILD SUCCESS, with the license
headers, dependency analysis and Sonar-relevant checks passing.

```bash
git add examples/pom.xml examples/example-test-support examples/observability .github/workflows/examples.yml docs/examples.md CHANGELOG.md llms.txt
git commit -m "feat(examples): observability example with a Grafana dashboard on otel-lgtm"
```

---

## Final gate

- [ ] `./mvnw -Pci verify` on the whole reactor: BUILD SUCCESS.
- [ ] `./native-acceptance.sh --host hodor` on the committed HEAD: all four legs pass. A local run
  sets `CLEW_CONFORMANCE_PORT=8093 CLEW_SMOKE_PORT=8094`, since the defaults are 8081 and 8092. The new handler and filters are auto-configuration beans,
  which AOT processes. Nothing new is reached by reflection; if a leg fails, add hints in
  `ClewRuntimeHints`.
- [ ] SonarCloud: zero new issues on the branch.
- [ ] `grep -rn '"none"\|rpc.response\|TOOL_ERROR\|"mcp\.tool"\|"mcp\.method"' clew-engine/src/main/java/org/jwcarman/clew/engine/observe clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/observation`
  returns nothing.
- [ ] Re-read `docs/guides/observability.md` against the final code: every key, name, property and
  value matches.
