# Getting Started

Clew turns annotated Spring bean methods into an MCP server. It targets MCP 2026-07-28, Java 25
and Spring Boot 4. It is at 0.x, so the API may still change before 1.0.

## Install

Import the BOM, then add the starter for the transport you serve:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-bom</artifactId>
      <version>${clew.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.jwcarman.clew</groupId>
    <artifactId>clew-streamable-http-spring-boot-starter</artifactId>
  </dependency>
</dependencies>
```

`clew-streamable-http-spring-boot-starter` serves Streamable HTTP and brings Spring MVC on Tomcat.
`clew-stdio-spring-boot-starter` serves a server a client launches as a subprocess (see
[Transports](transports.md)). Pick one per application.

`clew-api` and `clew-model` are the contract you write against, and follow semver. Elsewhere, only
the types these guides name as public are stable: the store classes (`RedisTaskStore`,
`JdbcTaskStore`, `JdbcEventStore`, `RedisEventStore`, `KafkaEventStore`,
`NatsEventStore`), `ClewOAuth2Configurer`
and `JwtIdentityResolver`, `TaskStore` and `TaskStoreContract`, `EventStore` and
`EventStoreContract` (beta), the override beans listed under [Configuring clew](#configuring-clew),
and `ClewAuditEvents`. Everything else is internal.

Compile with `-parameters`, which Spring Boot's parent POM does, so an argument is named after its
Java parameter. Without it, name each one with `@ClewParam(name = "...")`.

### Try an unreleased build

Every change to `main` that passes its build is published as a snapshot. To use one, add Central's
snapshot repository to your POM and set `clew.version` to the version in
[`main`'s POM](https://github.com/jwcarman/clew/blob/main/pom.xml), which ends in `-SNAPSHOT`:

```xml
<repositories>
  <repository>
    <id>central-portal-snapshots</id>
    <url>https://central.sonatype.com/repository/maven-snapshots/</url>
    <releases><enabled>false</enabled></releases>
    <snapshots><enabled>true</enabled></snapshots>
  </repository>
</repositories>
```

A snapshot changes with each build, is not signed, and is deleted after about 90 days. Use a
release in production.

## Your first tool

A tool is a public method on a Spring bean:

```java
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Optional;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.stereotype.Component;

@Component
public class WeatherTools {

  @ClewTool(description = "Reports the weather in a city", readOnly = Hint.TRUE)
  public String getWeather(
      @Schema(description = "The city, such as Cleveland") String city,
      @Schema(description = "celsius or fahrenheit; celsius when left out")
          Optional<String> unit) {
    return "Sunny in " + city;
  }
}
```

Run the application. The server answers `tools/list` with the tool `get_weather`, its input
schema generated from the signature, and `tools/call` runs the method. The default name is the
method name in snake_case.

Two rules apply to every handler (tool, prompt, resource and resource template):

- **Describe everything the model reads.** A blank `description` on the annotation, or a missing
  `@Schema(description = "...")` on a model-facing parameter, fails startup and names the fix. A
  model picks a handler and fills in its arguments from nothing but the names and descriptions it
  is sent.
- **The Java type alone decides whether an argument is optional.** An `Optional` (or
  `OptionalInt`, `OptionalLong`, `OptionalDouble`) or a non-primitive with a known `@Nullable` is
  optional; anything else is required. See [Tools](tools.md).

Handlers are found on singleton beans declared directly. Annotate the concrete method: an
annotation on an interface method alone is not seen, and the scanner warns about it.

## Test a tool

Test a tool over HTTP, as a client calls it: that also checks its name, its schema and the binding
of its arguments. This needs `spring-boot-starter-test` in test scope and nothing from clew. Put the
test in the package of your `@SpringBootApplication` class or below it:

```java
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

// Maven: org.springframework.boot:spring-boot-starter-test, scope test
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WeatherToolsTest {

  @LocalServerPort int port;

  @Test
  void reportsTheWeather() {
    RestTestClient.bindToServer()
        .baseUrl("http://localhost:" + port)
        .build()
        .post()
        .uri("/mcp")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        .header("MCP-Protocol-Version", "2026-07-28")
        .header("Mcp-Method", "tools/call")
        .header("Mcp-Name", "get_weather") // the same name as in the body
        .body(
            """
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {
              "name": "get_weather",
              "arguments": {"city": "Cleveland"},
              "_meta": {
                "io.modelcontextprotocol/protocolVersion": "2026-07-28",
                "io.modelcontextprotocol/clientCapabilities": {}}}}
            """)
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.result.isError")
        .doesNotExist() // only a failed call has it
        .jsonPath("$.result.content[0].text")
        .isEqualTo("Sunny in Cleveland");
  }
}
```

There is no `initialize` call and no session to open first. A failed tool call is HTTP 200 too, with
`isError` true in the result. To test the logic alone, call the method on the bean. Do not implement
`ClewToolContext` in a test: keep the logic of a tool that takes one in a class of its own, and test
that class. A stdio server is tested as a subprocess: see [Transports](transports.md).

## What a server can offer

| Offer | Annotation | Guide |
|---|---|---|
| A tool the model calls | `@ClewTool` | [Tools](tools.md) |
| A prompt template the user picks | `@ClewPrompt` | [Prompts](prompts.md) |
| A fixed resource, or a family of them | `@ClewResource`, `@ClewResourceTemplate` | [Resources and Templates](resources.md) |
| Suggestions for a prompt argument or template variable | `@ClewCompletion` | [Completion](completion.md) |
| A question for the user, mid-call | `ctx.elicit(...)` | [Elicitation](elicitation.md) |
| A long-running call a client polls | `@ClewTask` | [Tasks and Task Stores](tasks.md) |
| Instructions an agent loads when a task calls for them | a `skills/<name>/SKILL.md` folder, no annotation | [Skills](skills.md) |
| Events a client polls or has pushed (beta) | `@ClewEvent` on a record | [Events](events.md) |

### Handler contexts

A handler can declare a context parameter, of the type its kind takes. A tool, a prompt or a
resource can report progress
(`ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"))`), read who is calling
(`ctx.identity()`), check whether it was cancelled (`ctx.isCancelled()`), and run journaled steps
that replay safely (see [Elicitation](elicitation.md)). A completion's context
has the caller's identity only, because the spec forbids input-required results on
`completion/complete`.

| Handler | Context type | Methods |
| --- | --- | --- |
| `@ClewTool` (a task tool too) | `ClewToolContext` | `identity`, `progress`, `isCancelled`, `step`, `stepWithKey`, `elicit`, `supportsApps` |
| `@ClewPrompt` | `ClewPromptContext` | `identity`, `progress`, `isCancelled`, `step`, `stepWithKey`, `elicit` |
| `@ClewResource`, `@ClewResourceTemplate` | `ClewResourceContext` | `identity`, `progress`, `isCancelled`, `step`, `stepWithKey`, `elicit` |
| `@ClewCompletion` | `ClewCompletionContext` | `identity` |

A handler that declares another kind's context type fails startup. A context is never an argument
and never in a schema. Use it only on the handler's own thread.

### Packages

Each feature has a package of its own below `org.jwcarman.clew.api`:

| Package | Holds |
| --- | --- |
| `org.jwcarman.clew.api` | What every feature shares: `ClewParam`, `ClewIcon`, `Theme`, `Progress`, `StepKey`, `ClewIdentity`, `ClewClaims`, `ClewBeta` |
| `.tool` | `ClewTool`, `ClewToolContext`, `Hint`, `ToolResult`, `ClewTask`, `TakeoverPolicy` |
| `.prompt` | `ClewPrompt`, `ClewPromptContext`, `ClewPromptTemplate`, `ClewPromptTemplates` |
| `.resource` | `ClewResource`, `ClewResourceTemplate`, `ClewResourceContext` |
| `.completion` | `ClewCompletion`, `ClewCompletionContext` |
| `.elicit` | `ElicitForm`, `ElicitResult`, `ClewElicitationDeclinedException` |
| `.error` | `ClewToolException`, `ToolError`, `ClewProtocolException`, `ProtocolError`, `ClewExceptionTranslator`, `TranslatedError` |
| `.app` | `ClewApp`, `AppVisibility` |
| `.event` | `ClewEvent`, `ClewEventOccurrence`, `ClewEventAccess`, `ClewEventPredicate`, `ClewEventSource`, `ClewEventPage`, `ClewEventContext`, `ClewEventReadContext` |

A type marked `@ClewBeta` may change in any minor version.

## What clew does not do

### No sessions: keeping state between calls

Clew has no sessions, so there is no session ID and no per-session state: each tool call stands
alone, and any node may answer it. To keep state between calls, store it yourself (in a database, for
example), return its ID from the first tool, such as a cart ID, and take that ID as an argument of
the next one. Check that the caller may use it: an ID is not a secret. State within one call is
different: `ctx.step` and `ctx.elicit` keep it while the client answers, and the client, not your
code, sends the `requestState` token back (see [Elicitation](elicitation.md#how-a-call-replays)).

### No sampling: calling a model from a tool

Clew does not support sampling (`sampling/createMessage`) or roots: a tool cannot ask the client's
model for a completion. Call a model from the server with a client of your own, such as Spring AI's
`ChatClient`, inside `ctx.step` so that a replay does not call it again.

### No MCP log messages

Clew does not send `notifications/message` and has no `logging/setLevel`. Log with SLF4J as in any
Spring application; those lines are not sent as MCP messages. To tell the client how a call is going, use
`ctx.progress(Progress.of(50).withTotal(100).withMessage("Halfway"))`, which reaches a client that
sent a `progressToken`.

### No tools added at run time

Tools, prompts and resources are the annotated methods found at startup, and the lists do not change
while the server runs. There is no supported API to register a tool in code: `ToolRegistry` has
internal methods only. Clew has no resource subscriptions either.

## Describing the server

`server/discover` reports the server's name, version and title, and the instructions that tell a
client how to use it:

```properties
clew.server.name=orders
clew.server.title=Order service
clew.server.version=1.4.0
clew.server.instructions=Look an order up by id before you change it.
```

`clew.server.name` falls back to `spring.application.name`, then `clew-server`. The version comes
from `clew.server.version`, else Spring Boot's `BuildProperties` (add the `build-info` goal of the
Spring Boot Maven plugin), else `0.0.0`. `clew.server.instructions` has no default, and a blank
value counts as none; it is sent in `server/discover` only.

Every response, a result or an error, over plain JSON or SSE, also carries the server's identity
(name, version and title) in `_meta["io.modelcontextprotocol/serverInfo"]`. In an error it sits in
`error.data._meta`. Set `clew.server.include-server-info=false` to turn that off;
`server/discover` still reports the identity. A response that has no JSON object to hold it, and
the bodyless HTTP statuses (403, 406, 413 and 415), carry nothing.

The version is your application's build version by default, so every caller learns it, including
one whose request was malformed; behind [`clew-oauth2`](security.md) only authenticated callers
see responses. To disclose less, turn the identity off, or set `clew.server.version` to what you
are willing to publish.

## Icons

Put a repeatable `@ClewIcon` on a tool, prompt, resource or resource-template method:

```java
@ClewTool(name = "search", description = "Searches the catalog")
@ClewIcon(src = "https://example.com/search.png", mimeType = "image/png", sizes = "48x48")
@ClewIcon(src = "https://example.com/search-dark.png", theme = Theme.DARK)
public List<Item> search(@Schema(description = "What to look for") String query) { ... }
```

Set the server's own icons with `clew.server.icons[n].*`:

```properties
clew.server.icons[0].src=https://example.com/logo.png
clew.server.icons[0].mime-type=image/png
clew.server.icons[0].sizes[0]=48x48
clew.server.icons[0].theme=light
```

Startup fails, naming the handler or property, when an icon is invalid:

- `src` must be an `https:` URI with a host, no user information and a port, if any, from 1 to
  65535, or a `data:image/<subtype>[;params],<data>` URI with data, of at most 64 KiB in UTF-8 (it
  rides on every list result). A server icon's `src` is required;
- a handler, and the server, may have at most 8 icons;
- `theme` is a `Theme`: `DEFAULT` (not stated, not sent), `LIGHT` or `DARK`; the
  `clew.server.icons[n].theme` property binds to it in any case (`light`, `DARK`, `default`);
- each `sizes` entry is `<width>x<height>` in positive whole numbers, or `any`.

Clients render an SVG image, which can carry script, and clew does not sanitise it. The server's
icons appear in the `server/discover` result only, so a large `data:` icon is not sent on every
response.

## Configuring clew

Every setting is a `clew.*` property: see [Configuration](../configuration.md). The transports,
the stores and the OAuth2 resource server are configured by properties alone.
Nine beans are supported overrides:

- a `ToolRegistry`, `ExceptionTranslators` or `StringConverter` bean replaces clew's own of that
  type; they live in internal packages (`org.jwcarman.clew.engine.tool` and
  `org.jwcarman.clew.engine.handler`), and their Javadoc says what you may rely on;
- a `ClewPromptTemplates` bean, to use another template engine (see [Prompts](prompts.md));
- an `EncryptionKeys` bean, to supply the keys from somewhere other than properties (see
  [Elicitation](elicitation.md#the-encryption-key));
- a `TaskStore` bean, to keep tasks somewhere else (see [Tasks and Task Stores](tasks.md));
- an `EventStore` bean, to keep published events somewhere else (beta; see
  [Events](events.md#choosing-a-store));
- a `ClewIdentityResolver` bean, to say who is calling over HTTP, and an
  `IdentityAuthentications` bean, to say how a stored identity becomes a Spring `Authentication`
  (see [Security](security.md)).

Beside them, `ClewExceptionTranslator<E>` beans are contributions, not overrides: each one adds a
mapping from an exception to an error the client may see (see [Tools](tools.md)). The
application's `JsonMapper`, `Clock` and `ObservationRegistry` are used as they are: clew takes the
one of each that exists, and two `ObservationRegistry` beans, or two `Clock` beans, fail startup.

Clew's other beans are internal, and a plain user bean of another clew type fails startup.

### Two mappers

Clew has two JSON mappers. Its own writes only the MCP wire: the JSON-RPC envelope and the
`clew-model` records. Everything you supply or receive as a typed value uses the application's
`JsonMapper` bean (Boot's auto-configured one, or a plain default if there is none): tool
arguments, structured results, `ToolError` details, `ProtocolError` data, `_meta` values in a
result a handler returns, journaled step results and elicited records. So `spring.jackson.*`
and a `JsonMapperBuilderCustomizer` shape your tools' schemas and values as they shape the rest of
your application, including settings that change a value's shape (`WRAP_ROOT_VALUE` wraps a
structured result, which then no longer matches its generated `outputSchema`). A custom
serializer or deserializer is invisible to the schema generator: annotate the type, or supply
`@ClewTool(inputSchema = "...")`. Two `JsonMapper` beans with neither `@Primary` fail startup.

## At startup

Once the application has started, clew logs one INFO banner with the clew version, the MCP
version and the transport, then a row each for tools, prompts, resources, templates, completions
and task tools, with the count and, when there are ten or fewer, their names; with
[MCP Apps](apps.md) views, an `apps` row names them by path, and with [skills](skills.md), a
`skills` row names them by path. With [events](events.md), an `events` row has their number and
their store. Rows for the
pluggable pieces follow: the task store (with task tools; a replaced `TaskStore` shows here, by
its class), how callers are identified (over HTTP; a replaced `ClewIdentityResolver` shows here,
marked replaced), and whether observations are on. A replaced `ToolRegistry`,
`ExceptionTranslators`, `StringConverter` or `ClewPromptTemplates` bean gets a row of its own, and
an `IdentityAuthentications` bean gets none:

```text
clew 0.2.0 · MCP 2026-07-28 · Streamable HTTP at /mcp
  tools       3  export, import_, ping
  prompts     0
  resources   0
  templates   0
  completions 0
  tasks       2  export, import_
  task store  JdbcTaskStore
  encryption  1 key configured
  identity    OAuth2 resource server (JWT)
  observation on
```

Set `clew.banner.enabled=false` to silence it. Each handler registration also logs one DEBUG line.
