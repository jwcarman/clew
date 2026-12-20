# Example: http

Trailhead, a small trail guide, as an MCP server over Streamable HTTP. It shows the whole surface
of a plain clew app on one screen: a tool with a validated argument, a tool that journals its
steps, a tool that asks the user a question, two resources, and a prompt. Nothing here needs
Docker or any other service.

## Run it

From the root of a fresh clone, build the clew modules this example needs once, then run it:

```shell
./mvnw install -DskipTests -pl examples/http -am
cd examples/http
../../mvnw spring-boot:run
```

The server listens on <http://localhost:8093/mcp>. Run its tests, from this directory, with
`../../mvnw test`.

## Use it outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
this standalone `pom.xml` builds the same app:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.1</version>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>trailhead</artifactId>
  <version>0.0.1-SNAPSHOT</version>

  <properties>
    <java.version>25</java.version>
  </properties>

  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>org.jwcarman.clew</groupId>
        <artifactId>clew-bom</artifactId>
        <version>0.1.0-SNAPSHOT</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>

  <dependencies>
    <!-- The one clew dependency: it brings Spring MVC on Tomcat. -->
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-streamable-http-spring-boot-starter</artifactId>
    </dependency>
    <!-- Jakarta Validation: the annotations on TrailQuery and PermitRequest. -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>
    <dependency>
      <groupId>org.jspecify</groupId>
      <artifactId>jspecify</artifactId>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

Use the clew version you built, or the release once 0.1.0 is out. The pom leaves out the test
dependencies: the tests use `example-test-support`, a small MCP client in this repo's `examples/`
folder, so they stay in the repo.

## What each handler shows

Handlers are public methods on Spring beans. There is no registration code.

| File | What it shows |
|------|---------------|
| `TrailTools.findTrails` | `@ClewTool`. Each parameter is an argument named after it, so the `TrailQuery` record nests under `query`: `{"query": {"difficulty": "EASY"}}`, never `{"difficulty": "EASY"}`. The record's fields are its schema, and its Jakarta annotations (`@Size`, `@Positive`, `@Max`) become schema keywords, and clew returns an error result when an argument breaks one. The `List<Trail>` result is structured content. |
| `TrailTools.planHike` | `ctx.step` runs a piece of work once and journals it, so a replayed request does not repeat it. `ctx.progress` reports how far along the work is; a client sees it only when the request carries a `progressToken` in `_meta`, which these examples do not send. |
| `TrailTools.requestPermit` | `ctx.elicit` asks the user to fill in a form built from the `PermitRequest` record. `@Schema` gives each field a title and description, `@Min` and `@Max` bound the party size, and the form customizer (`form.choose`, `form.defaultValue`) fills the trailhead menu and sets a default party size. See [Elicitation](https://jwcarman.org/clew/guides/elicitation/). |
| `TrailResources` | `@ClewResource` for a fixed URI, `@ClewResourceTemplate` for `trails://{id}`. |
| `TrailPrompts` | `@ClewPrompt`, rendered from `src/main/resources/prompts/briefing.txt` through `ClewPromptTemplates`. An `Optional` parameter is an optional argument, and the template supplies the default. |

`application.properties` sets the port, the server name (from `spring.application.name`) and the
instructions clients read from `server/discover`. In that reply the server's identity is under
`_meta["io.modelcontextprotocol/serverInfo"]`, not a top-level `serverInfo`; `instructions` is top
level.

`request_permit` waits for an answer without holding a thread: the reply carries a `requestState`
token, and the client sends it back with the user's answer. The server seals that token with a key
it generates at startup, which is why the app logs a warning. For more than one node, or to keep
waiting requests across a restart, set `clew.replay.active-key` (`openssl rand -base64 32`).

## Try it

`requests.http` has one request for each of the above, in the same order as the tests, and the
two rounds of the `request_permit` form. The tests are the source of truth: no test runs
`requests.http` itself.

- **IntelliJ IDEA:** open `requests.http`, choose the `dev` environment (`http-client.env.json`
  sets the port to 8093) and run a request. The first `request_permit` request stores its
  `requestState` for the second.
- **curl:** send the same JSON. Every request needs these headers, and `Mcp-Name` must equal the
  `name` (or `uri`) in the body:

  ```shell
  curl http://localhost:8093/mcp \
    -H 'Content-Type: application/json' \
    -H 'Accept: application/json, text/event-stream' \
    -H 'MCP-Protocol-Version: 2026-07-28' \
    -H 'Mcp-Method: tools/call' \
    -H 'Mcp-Name: find_trails' \
    -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{
          "name":"find_trails",
          "arguments":{"query":{"difficulty":"EASY"}},
          "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                   "io.modelcontextprotocol/clientCapabilities":{}}}}'
  ```
