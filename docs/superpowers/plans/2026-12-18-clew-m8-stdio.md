# Milestone 8: stdio Transport Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Serve the same handlers over stdio (newline-delimited JSON-RPC on stdin and stdout),
for clients that launch the server as a subprocess, with nothing but protocol traffic on stdout.

**Architecture:**
- **New `clew-stdio` module.** A reader loop parses each stdin line and hands it to the existing
  `ClewEngine`, on its own virtual thread, through a `ResponseSink` that writes whole lines to
  the real stdout under one lock.
- **Autoconfigure.** Its `…autoconfigure.stdio` package wires the transport and redirects
  `System.out` to stderr before anything prints, so logs, the banner and stray `println` calls
  can never corrupt the protocol.
- **Shutdown.** When stdin ends, the transport cancels what is in flight and closes the
  application context, so the JVM exits without `System.exit`.
- **Engine change.** The engine learns that a transport may carry no headers.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Jackson 3, JUnit 5, plain `ProcessBuilder` for the
subprocess test.

**Spec:**
- `docs/superpowers/specs/2026-12-17-clew-design.md`: §5 (modules, the engine–transport contract,
  statelessness), §10 (the HTTP transport, for parity), §12.
- MCP 2026-07-28 stdio transport:
  - messages are newline-delimited and contain no embedded newlines;
  - stdout carries only valid MCP messages;
  - the server may log to stderr;
  - the client shuts down by closing stdin.

**Prior art:** mocapi's stdio transport may be read, but never copied verbatim (design §15,
James 2026-12-18):
- `mocapi-stdio-transport/src/main/java/com/callibrity/mocapi/transport/stdio/StdioServer.java`
  and `StdioTransport.java`;
- `mocapi-autoconfigure/.../transport/stdio/StdioAutoConfiguration.java`;
- their tests.

What carries over:
- the reader loop on the thread that runs an `ApplicationRunner`, with a thread-per-message
  virtual executor;
- on EOF, the executor's `close()` waits for in-flight messages, so a piped
  `echo '{...}' | java -jar app` still gets its response;
- a client's JSON-RPC response is dropped with a log, since there are no server-initiated
  requests.

What changes:
- a malformed line gets -32700 instead of being dropped;
- a line-length bound;
- a bounded shutdown grace;
- the stdout guard, instead of a required logback file and a `NOSONAR` on `System.out`;
- activation by the starter, instead of a required property.

**Prerequisites:** tasks hardening and M7 are merged to main, and the autoconfigure package split
is done (`…autoconfigure.http`, `.task`, and so on).

## Decisions (approved by James, 2026-12-18)

1. **Activation.** The transport runs when `clew-stdio` is on the classpath, unless
   `clew.stdio.enabled=false`.
   - The stdio starter brings no web stack. Its auto-configuration also defaults
     `spring.main.web-application-type=none` (a default property, so users can override it).
   - mocapi required an opt-in property; here, adding the starter is the opt-in.
2. **stdout guard.**
   - An `EnvironmentPostProcessor` in the stdio module runs before logging and the banner, and
     only when the transport is enabled.
   - It captures the real stdout (`new FileOutputStream(FileDescriptor.out)`, buffered) for the
     transport, then calls `System.setOut(System.err)`.
   - Logback's console appender, the Spring banner and user `println` calls all then reach
     stderr. No logging configuration is shipped or required.
3. **Concurrency.**
   - The reader loop runs on the `ApplicationRunner`'s thread (the main thread), so there is no
     extra platform thread.
   - Each message runs on its own virtual thread named `clew-request-N`, as over HTTP, so a slow
     handler never stalls the reader.
   - Writes are whole lines under one lock, flushed per message.
   - A JSON-RPC *response* from the client is dropped with a DEBUG log, since there are no
     server-initiated requests.
4. **Identity.** Every stdio request is anonymous (`ClewIdentity.ANONYMOUS`). One process
   serves one client, which launched it; there is no credential to resolve, and tasks are owned
   by the anonymous owner. A stdio identity SPI is left until someone asks for one.
5. **Cancellation and shutdown.**
   - `notifications/cancelled` is ignored; cancel is tasks-only, as everywhere in clew.
   - At stdin EOF the reader stops, and in-flight requests are allowed to finish and write their
     responses. Piped use (`echo … | java -jar app`) relies on that, as it did in mocapi.
   - After `clew.stdio.shutdown-grace` (10 s), every request still running has its sink report
     `cancelRequested()`, has its thread interrupted, and writes no response.
   - Then the runner returns and the context closes.
6. **Limits and errors.**
   - `clew.stdio.max-message-bytes` defaults to 4 MiB, the same as HTTP. A longer line is skipped
     without buffering it whole, and answered with -32600 and no id.
   - A line that is not JSON gets -32700 with no id. A JSON line that is not a valid request gets
     -32600 with its id when the id is readable (a string or an integer), and no id otherwise.
     A blank line is ignored.
   - Parsing failures never end the loop.
   - **Changed after approval (final review I5, 2026-12-19):** James approved `id: null`. The
     error omits `id` instead, because the MCP schema's `RequestId` is a string or an integer and
     never null (the codec already omits it, as HTTP does), and it echoes a readable id, because
     over stdio the id is the client's only link to the error. Needs James's acknowledgment.
7. **Headers.**
   - `Mcp-Param-*` headers (SEP-2243) are an HTTP-only mechanism. `RequestContext` gains
     `boolean carriesHeaders`: true for HTTP, false for stdio. Header requirements are enforced
     only when it is true.
   - Startup's header-safe name checks stay, so one handler set serves both transports.
8. **Conformance.** The official suite drives servers by URL only, so it can't test stdio.
   - Coverage comes from a subprocess IT in a new unpublished module, `clew-stdio-it`. It runs a
     small app over real pipes.
   - The design's "conformance over stdio where supported" is recorded as not supported by the
     suite today.

## Global Constraints

- Every build passes `./mvnw -Pci clean verify` with 0 noise lines.
- Lean, fast, stable (design §2). Statelessness rule (§5): the in-flight set used for EOF cancel
  is the only stdio state, and it points only at running threads.
- No warning suppression, no star imports, no FQNs. Tests use snake_case names with `@Nested`,
  no mocks and no `Thread.sleep`; wait on latches or the stream, never on time.
- Sonar: S6213, S7467, S5778, S1192, S1181, S3077, S1141, at most 7 parameters; zero issues at the
  gate.
- Each published module covers itself at ≥95% of lines (no coverage aggregation).
- Two mappers: the clew wire mapper writes and reads protocol messages.
- All auto-configuration lives in `clew-spring-boot-autoconfigure`, under `…autoconfigure.stdio`.
- CHANGELOG `[Unreleased]` is Added-only, in the present tense, with lines ≤100 characters.
- mocapi source may be read as prior art but never copied verbatim (design §15). ripcurl source
  is never opened.
- Native-image concerns are logged as M9 carry-overs, not solved here.

## Review Focus

1. **Twenty concurrent `tools/call` requests whose handlers emit progress.** Every stdout line
   parses as one whole JSON-RPC message, with no interleaving. Task 2 has
   `concurrent_responses_never_interleave`.
2. **A handler, or a library it calls, writes `System.out.println("hi")`.** The text appears on
   stderr and stdout stays clean. Task 4's IT has `stdout_carries_only_protocol_messages`.
3. **`echo '<request>' | java -jar app`, which closes stdin at once.** The response is still
   written, then the process exits. A request still blocked after the grace period is cancelled
   instead, and no non-daemon thread is left behind. Task 2 has
   `eof_lets_in_flight_requests_answer` and `eof_cancels_what_outlives_the_grace`; Task 4 has
   `a_piped_request_is_answered_then_the_process_exits`.
4. **A 5 MiB line, then a valid request.** The big line gets -32600 with `id: null`, memory stays
   bounded (the line is never buffered whole), and the next request is answered. Task 2 has
   `an_oversized_line_is_rejected_and_the_next_is_served`.
5. **A tool with an `x-mcp-header` parameter, called over stdio.** It succeeds with no header
   check, while over HTTP a missing header still gets -32020. Task 1 has
   `header_requirements_apply_only_when_headers_are_carried`.

---

### Task 1: Engine: headers are optional per transport

**Files:**
- `clew-engine/.../RequestContext.java`: the new component `boolean carriesHeaders`. `of(meta)`
  and the existing factories keep `true`. `withoutHeaders()` returns a copy with `false` and an
  empty `paramHeaders`.
- `clew-engine/.../tool/ToolHandlers.java`: `requireHeaders` runs only when
  `ctx.carriesHeaders()`.
- Tests in the engine's tool tests.

**Interfaces:** It produces `RequestContext.withoutHeaders()` and `carriesHeaders()`.

- [ ] **Step 1: Write the failing test** `header_requirements_apply_only_when_headers_are_carried`.
  A tool with a header-mapped parameter succeeds with `ctx.withoutHeaders()` and no headers; with
  the default context and no headers, it still fails as today.
- [ ] **Step 2: Run it and quote the failing output.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4:** Run `./mvnw -pl clew-engine -am verify` and see it pass.
- [ ] **Step 5:** Commit as `feat(engine): header requirements apply only to transports that carry headers`.

### Task 2: `clew-stdio` transport

**Files:**
- Create the module `clew-stdio`, depending on `clew-engine`, with no Spring dependency.
- `StdioTransport`: `StdioTransport(ClewEngine engine, JsonMapper wire, InputStream in,
  OutputStream out, StdioSettings settings)`, with these methods:
  - `void run()`, which blocks until EOF, lets in-flight requests finish for up to the grace
    period, then cancels the rest;
  - `void close()`, which stops reading and cancels in-flight requests.
- `StdioSettings(int maxMessageBytes, Duration shutdownGrace)`, with the defaults 4 MiB and 10 s;
  both must be positive.
- `StdioResponseSink`: package-private. It implements `notify`, `respond` and
  `cancelRequested`, and writes through a shared `LineWriter` (one lock, serialize, `\n`, flush).
- `LineReader`: package-private. It reads up to `maxMessageBytes` per line and discards the rest
  of an oversized line, never buffering it whole. It decodes UTF-8 and accepts `\n` or `\r\n`.
- Tests are written against piped streams.

**Interfaces:**
- Consumes `ClewEngine.handle(JsonRpcMessage, RequestContext, ResponseSink)`,
  `handleNotification`, `RequestContext.withoutHeaders()` from Task 1, and `ClewIdentity.ANONYMOUS`.
- Produces `StdioTransport` and `StdioSettings` for Task 3.

- [ ] **Step 1: Write the failing tests:**
  - `a_request_line_gets_one_response_line`;
  - `notifications_get_no_response`;
  - `progress_precedes_the_response_on_its_own_lines`;
  - `concurrent_responses_never_interleave`: 20 parallel handlers, each emitting 5 progress
    notifications, and every output line parses;
  - `a_non_json_line_gets_parse_error_with_null_id`, which is -32700;
  - `a_blank_line_is_ignored`;
  - `an_oversized_line_is_rejected_and_the_next_is_served`, which is -32600 with `id: null`;
  - `eof_lets_in_flight_requests_answer`: a request whose handler is released after EOF still
    writes its response before `run()` returns;
  - `eof_cancels_what_outlives_the_grace`: a handler blocked past the grace period is
    interrupted, sees `cancelRequested()`, writes no response, and `run()` returns;
  - `a_client_response_is_dropped`;
  - `a_request_that_ignores_interrupts_is_abandoned`: `run()` still returns shortly after the
    grace period;
  - `output_lines_contain_no_embedded_newlines`, using a string result containing `\n`;
  - `requests_run_on_named_virtual_threads`.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement.** Before handing a message to the engine, the transport builds the
  `RequestContext` from the message's `_meta` the same way the HTTP transport does, minus the
  header checks. Reuse the engine's existing meta parsing; do not copy HTTP code into this
  module.
- [ ] **Step 4:** Run `./mvnw -pl clew-stdio -am verify` and see it pass, at ≥95% coverage.
- [ ] **Step 5:** Commit as `feat(stdio): newline-delimited JSON-RPC transport`.

### Task 3: Auto-configuration and starter

**Files:**
- `clew-spring-boot-autoconfigure/.../autoconfigure/stdio/`:
  - `ClewStdioAutoConfiguration`:
    - `@ConditionalOnClass(StdioTransport.class)`, with
      `@ConditionalOnBooleanProperty(name = "clew.stdio.enabled", matchIfMissing = true)`;
    - builds `StdioTransport` from the engine, the wire mapper and the guard's captured stdout;
    - runs it from an `ApplicationRunner`, after the context refreshes;
    - when `run()` returns, closes the `ConfigurableApplicationContext`.
  - `ClewStdioProperties`, holding `clew.stdio.enabled`, `max-message-bytes` and
    `shutdown-grace`.
  - `StdioOutputGuard`:
    - an `EnvironmentPostProcessor`, registered in `META-INF/spring.factories`, ordered before
      `LoggingApplicationListener`;
    - when stdio is enabled and the class is present, it captures real stdout once (idempotent
      across context restarts in tests), calls `System.setOut(System.err)`, and adds the default
      property `spring.main.web-application-type=none`;
    - exposes `static OutputStream protocolOut()`, the captured stream.
  - The banner shows the transport as `stdio`.
- New module `clew-stdio-spring-boot-starter`, bundling api, engine, stdio and autoconfigure.
  It has no web dependency.
- `clew-bom` gains `clew-stdio` and the stdio starter.
- `clew-stdio` is an optional dependency of the autoconfigure module.

- [ ] **Step 1: Write the failing tests** (an `ApplicationContextRunner` with piped streams
  injected through a package-private seam):
  - `the_transport_starts_when_stdio_is_on_the_classpath`;
  - `clew_stdio_enabled_false_backs_off`;
  - `the_guard_redirects_system_out_to_stderr`;
  - `the_guard_does_nothing_when_stdio_is_disabled`;
  - `properties_bind_and_validate`, which rejects a max of 0 and a negative grace;
  - `eof_closes_the_context`;
  - `the_banner_names_the_stdio_transport`.
- [ ] **Step 2: Run them and quote the failing output.**
- [ ] **Step 3: Implement.** The HTTP auto-configuration must keep backing off without web
  classes; check that the existing no-web test run still passes.
- [ ] **Step 4:** Run `./mvnw -pl clew-spring-boot-autoconfigure,clew-stdio-spring-boot-starter -am verify`
  and see it pass.
- [ ] **Step 5:** Commit as `feat(autoconfigure): stdio transport, its starter and the stdout guard`.

### Task 4: Subprocess integration tests (`clew-stdio-it`, unpublished)

**Files:**
- New module `clew-stdio-it`:
  - `StdioTestApp`: a Spring Boot app on the stdio starter. It has a tool emitting progress, a
    tool that elicits, a `@ClewTask` tool, and a tool that calls `System.out.println`.
  - `StdioProcessIT`: starts the app with `ProcessBuilder` using the test JVM's `java` and
    classpath, writes lines to its stdin, and reads stdout and stderr on separate threads.
- The module is skipped by `maven-deploy-plugin`.

- [ ] **Step 1: Write the ITs:**
  - `server_discover_answers`;
  - `tools_call_with_progress`;
  - `an_elicitation_round_trip_with_request_state`: the first call returns the input request,
    and resending with `requestState` and the answer completes;
  - `a_task_is_created_polled_and_completed`: `tasks/get` until completed, with the tasks
    capability declared;
  - `stdout_carries_only_protocol_messages`: every stdout line parses as JSON-RPC, and the
    `println` text and the startup logs appear on stderr;
  - `a_piped_request_is_answered_then_the_process_exits`: write one request and close stdin at
    once; the response arrives and the process exits with code 0;
  - `a_blocked_call_is_cut_off_at_the_grace`: with `clew.stdio.shutdown-grace=1s`, closing stdin
    mid-call makes the process exit with code 0 and no response for that call.
- [ ] **Step 2: Run them**, red until Task 3 is in place, and quote the output.
- [ ] **Step 3:** Fix anything they expose in Tasks 2–3, with a regression unit test in the
  owning module.
- [ ] **Step 4:** Run `./mvnw -Pci -pl clew-stdio-it -am verify` and see it pass.
- [ ] **Step 5:** Commit as `test(stdio): subprocess integration tests`.

### Task 5: Docs

- **README** gets a stdio section:
  - the starter dependency;
  - that stdout is protocol-only, guarded automatically;
  - the properties;
  - a client configuration example (command, args, `java -jar`);
  - that requests are anonymous;
  - the shutdown behaviour;
  - that `notifications/cancelled` is ignored.
- **`llms.txt`**, and the **CHANGELOG** (Added only).
- **Design spec:**
  - a new §10a "stdio transport" recording Decisions 1–8;
  - §5's module table gains the starter and `clew-stdio-it`;
  - §14 notes that the conformance suite is HTTP-only.
- **Roadmap:** row 8 is marked done when merged.
- **M9 carry-over:** check the `System.setOut` guard and the `FileDescriptor.out` capture under
  native-image.

- [ ] Write the docs and commit as `docs(stdio): transport guide`.

### Task 6: Gate

- [ ] `./mvnw -Pci clean verify` in a detached worktree: exit 0, 0 noise lines.
- [ ] javadoc: exit 0.
- [ ] HTTP conformance on port 8091 still passes.
- [ ] Per-module coverage ≥95% for `clew-stdio` and autoconfigure.
- [ ] A whole-branch Opus review, one fix wave and a scoped re-review.
- [ ] Merge to main, push, and confirm Sonar shows 0 issues.
