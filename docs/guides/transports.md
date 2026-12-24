# Transports

The same handlers serve both transports. Add one starter per application:

| Starter | Transport | Brings |
|---|---|---|
| `clew-streamable-http-spring-boot-starter` | Streamable HTTP | Spring MVC on Tomcat |
| `clew-stdio-spring-boot-starter` | stdio | No web stack |

Over either, every request gets exactly one response, and a notification gets none (HTTP answers
it with 202, stdio drops it). A handler answers with its result, or by throwing a
`ClewProtocolException` for its JSON-RPC error; tools, prompts, resources and completers turn their
other exceptions into the errors their guides describe. An exception that still leaves clew's
engine is answered by the transport with one internal error (-32603) that carries the request's
id, and logged at ERROR. An `Error` is never caught: it ends the request's thread, but the client
gets the same internal error, and the `Error` is logged at ERROR and passed to the JVM's default
uncaught exception handler if you set one. `notifications/cancelled` is accepted and ignored on
both, except that over stdio it ends an open [event stream](events.md#push). Cancel a task with
`tasks/cancel` (see [Tasks and Task Stores](tasks.md)).

## Streamable HTTP

The endpoint is one path, `/mcp` by default (`clew.http.path`; it must start with a slash). It
accepts `POST` of one JSON-RPC message; `GET` and `DELETE` get Spring's 405 with `Allow: POST`,
and clew keeps no session, so session and resumption headers are ignored.

A request must carry:

- `Accept` that allows `application/json` and `text/event-stream` (else 406);
- `Content-Type: application/json`, parameters such as `charset` allowed (else 415);
- the MCP routing headers, which clew checks against the body: `MCP-Protocol-Version`,
  `Mcp-Method`, and `Mcp-Name` on the methods that name a target (a tool, prompt or event name, a
  resource URI or a task ID; the `=?base64?...?=` form is decoded first). A mismatch is -32020 with
  HTTP 400. See [Tools](tools.md#mirroring-an-argument-into-a-header) for `Mcp-Param-*`;
- `_meta` in the params with `io.modelcontextprotocol/protocolVersion` and
  `io.modelcontextprotocol/clientCapabilities` (an object), and a `progressToken`, when present,
  that is a string or an integer. Otherwise the client gets -32602 with HTTP 400.

The checks run before dispatch, in this order: `Accept`, `Origin`, `Content-Type`, then the body
limit (406, 403, 415 and 413, with no body). Every other rejection before dispatch is HTTP 400,
whatever its JSON-RPC code. A plain JSON error is HTTP 400 for client errors (-32700, -32600,
-32602, -32020, -32021, -32022), 404 for an unknown method (-32601) and 200 for the server's own
errors.

| Property | Default | Meaning |
|---|---|---|
| `clew.http.path` | `/mcp` | The endpoint path |
| `clew.http.allowed-origins` | loopback only | The exact `Origin` values to accept (403 otherwise) |
| `clew.http.max-request-bytes` | `4MB` | The largest request body (413 above it); at most 2147483646 bytes |
| `clew.http.request-timeout` | `5m` | How long a request may run; `0` means no timeout |

**Origin.** With no allowlist only a missing or loopback `Origin` is accepted. Each entry of
`clew.http.allowed-origins` is `scheme://host` with an optional `:port` and nothing else, in lower
case and without the scheme's default port, as a browser sends it. A host with a trailing dot or
any other entry fails startup with a message that starts `clew.http.allowed-origins: `. A host in a
browser needs CORS as well: see [Browser hosts](#browser-hosts).

**Plain JSON or SSE.** A response is plain JSON unless a handler sends a notification first
(progress, for example), when it switches to a Server-Sent Events stream. Either way the handler
runs on its own virtual thread named `clew-request-N`, inside a context-propagation snapshot of the
servlet thread, so registered thread-local context (the security context, the current observation,
MDC) reaches the handler.

**An exception that leaves the engine.** It is handed to Spring MVC, and an exception handler of
clew's own controller, which applies to that controller only, answers it with the internal error,
HTTP 200, through the same server info and writing as any other response. Once the response has
switched to a stream, the internal error for the request's id is the stream's last event and the
stream ends normally. Your other controllers keep Spring Boot's default error handling.

**Cancellation and the timeout.** A plain call is cancelled when its stream closes (the client
disconnects or the exchange fails) or when `clew.http.request-timeout` passes. Either way the
handler's thread is interrupted and nothing more is written to the client: an exception it ends
with is logged at DEBUG only.

`clew.http.request-timeout` is the one timeout of the MCP endpoint: it overrides
`spring.mvc.async.request-timeout`, which does not apply to it. The time is counted from the
start of the request, and when the response switches to a stream, the stream gets the time that is
left, not a fresh timeout. Set `0` for none: a request is then held until it is answered or the
client disconnects. An [event stream](events.md#push) must open within the timeout, and has none once
it is open.

**Identity.** The caller is what the `ClewIdentityResolver` makes of the servlet request: by
default its user principal, or the validated token under [`clew-oauth2`](security.md). Declare a
`ClewIdentityResolver` bean to replace it; never put a credential in the identity it returns. Override
its `credentialExpiry` too if callers may keep event streams open: see [When a stream
ends](events.md#when-a-stream-ends).

### Browser hosts

A host that runs in a browser, such as basic-host, the [MCP Apps](apps.md) reference host, calls
the endpoint from a page on another origin, so the browser sends a CORS preflight first. clew
adds no CORS of its own: configure it with Spring MVC for the endpoint's path, allowing `POST` and
any request header (a `tools/call` can carry an `Mcp-Param-*` header per argument). The everything
example does it this way, reading the origins from a property where this has them inline:

```java
@Configuration(proxyBeanMethods = false)
public class BrowserHostCors implements WebMvcConfigurer {

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    registry
        .addMapping("/mcp")
        .allowedOrigins("http://localhost:8093")
        .allowedMethods("POST")
        .allowedHeaders("*");
  }
}
```

CORS is the browser's rule, and clew's [`Origin`](#streamable-http) check still applies. With
`clew.http.allowed-origins` empty, a page on a loopback host (`localhost`, `127.0.0.1` or `[::1]`,
on any port) passes it; any other page must be listed there, or clew answers 403. A list replaces
the loopback default, so once you set one, list every host's page.

## Serving over stdio

A client such as a desktop app or an IDE can launch the server as a subprocess and talk to it
over standard input and output: newline-delimited JSON-RPC, one message per line. Add the stdio
starter instead of the HTTP one:

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-stdio-spring-boot-starter</artifactId>
</dependency>
```

Adding the starter is the opt-in: the transport runs whenever `clew-stdio` is on the classpath and
the application is not a web application, unless `clew.stdio.enabled=false`. It brings no web
stack and defaults `spring.main.web-application-type` to `none`. Pick one starter per application:
with both, the application is a web application, so it serves HTTP only and logs one INFO line
saying stdio is off (set `spring.main.web-application-type=none` to serve stdio instead).

**Standard output is protocol-only, and guarded for you.** Before logging starts, clew captures the
real standard output for the transport and points `System.out` at standard error. From then on,
Spring Boot's console logging, the Spring banner and any `System.out.println` in your code or a
library all land on standard error. Spring Boot has no property that sends console logging to
standard error; the guard does that for you, so no logging configuration is needed. A few writers
bypass `System.out` and are out of the guard's reach:

- **The JVM's own logging** goes to standard output by default (a class-data-sharing or AOT-cache
  warning, for example). Start the JVM with `-Xlog:disable -Xlog:all=warning:stderr`, and add
  `-XX:+DisplayVMOutputToStderr` if you take thread dumps. These are JVM options: a native binary
  takes none (see [Native Image](native-image.md)).
- **Logback's status messages** print to standard output while logback starts, before clew runs,
  whenever a configuration file has a problem or sets `debug="true"`. Name your file
  `logback-spring.xml` (so Spring Boot loads it, and `<springProfile>` works), not `logback.xml`,
  and leave `debug` off.
- **A stream a library kept** from before startup (a static `PrintStream` captured early).

| Property | Default | Meaning |
|---|---|---|
| `clew.stdio.enabled` | `true` | Run the transport when `clew-stdio` is on the classpath; unset, it is off in a `@SpringBootTest` |
| `clew.stdio.max-message-bytes` | `4MB` | The longest line accepted; a longer one gets -32600, and the next line is read as usual |
| `clew.stdio.shutdown-grace` | `10s` | How long requests still running at the end of input may take to answer |

A client's configuration names the command and its arguments, for example:

```json
{
  "mcpServers": {
    "weather": {
      "command": "java",
      "args": [
        "-Xlog:disable", "-Xlog:all=warning:stderr",
        "-jar", "/path/to/weather-server.jar"
      ]
    }
  }
}
```

- **Requests are anonymous.** One process serves the one client that launched it, so there is no
  credential to check: `ctx.identity()` is `ClewIdentity.ANONYMOUS`, and tasks belong to the
  anonymous owner. `clew-oauth2` does not apply. With Spring Security on the classpath, handlers
  run as an `AnonymousAuthenticationToken`, so only handlers that anonymous callers may use are
  listed (see [Security](security.md#method-security)).
- **No `Mcp-Param-*` headers.** stdio carries no headers, so a `@ClewParam(header = ...)` argument
  is not checked against one; the same handler still serves HTTP, where it is.
- **Shutdown.** The client shuts the server down by closing its standard input. Requests still
  running then have `clew.stdio.shutdown-grace` to answer, so `echo '<request>' | java -jar app`
  gets its response. An open event stream is cancelled at once. Any request left after that is cancelled (its thread is interrupted and it
  writes nothing more), the application context closes, and the JVM exits on its own.
- **Ending an event stream.** The client sends `notifications/cancelled` with the id of its
  `events/stream` request. There is no answer to that request then. Over HTTP a client closes the
  response instead.
- **Errors.** A line that is not JSON gets -32700 without an id. One that is not a valid request
  gets -32600, with its id when the line has a readable one (a string or an integer), since over
  stdio the id is the client's only link to the error; without one the error has no id. A blank
  line is ignored, and a JSON-RPC response from the client is dropped, since the server sends no
  requests of its own. Each request runs on its own virtual thread, so a slow tool never holds up
  the next line, and output lines never interleave.
- **The runner blocks.** The transport serves from an `ApplicationRunner` ordered last, and it
  returns only once the context has closed. So `ApplicationReadyEvent` never fires, runners
  ordered after it run only after the context has closed, and code after
  `SpringApplication.run(...)` in `main` runs after shutdown. Use `ApplicationStartedEvent` for
  warm-up work.
- **Testing.** In a `@SpringBootTest`, standard input and output belong to the test runner, so the
  transport and the guard stay off unless you set `clew.stdio.enabled=true`. Outside Spring Boot's
  test support (a test that calls `SpringApplication.run` itself), set `clew.stdio.enabled=false`.
  To test the protocol end to end, launch the server as a subprocess.
