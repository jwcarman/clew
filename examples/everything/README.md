# Example: everything

Every clew feature in one server, a labyrinth to explore: typed arguments, structured output, an
MCP Apps view, a tool error, a task, elicitation, a resource, a template, a prompt, completions and
a skill.
It is the server behind [Try clew in a minute](https://jwcarman.org/clew/try-clew/), which says how
to run the published images from an MCP client and what to try.

| Module | What it is |
|--------|------------|
| `everything-core` | The handlers, the same for both transports, and the map view (`src/main/frontend`) |
| `everything-http` | The Streamable HTTP app; port 8098 on the JVM, 8080 in its image |
| `everything-stdio` | The stdio app, launched by a client |
| `everything-e2e` | Playwright tests of the map view in basic-host (Node, not Maven) |

The transport is fixed when a native image is built, so the two apps share one handler module.

## The labyrinth guide skill

The server offers one [skill](https://jwcarman.org/clew/guides/skills/), `labyrinth-guide`, with a
nested skill, `expedition-planning`, and a reference page listing every room and its exits. The
guide says how to explore with `describe_room`, `show_map` and `labyrinth://map`, and when to walk
with the `walk_the_labyrinth` task and how to follow it; the nested skill says how to answer
`plan_expedition`'s questions. The server's instructions end by telling the model to load
`skill://labyrinth-guide/SKILL.md` before exploring.

The skill lives in `everything-core`, under
[`src/main/resources/labyrinth-skills/`](everything-core/src/main/resources/labyrinth-skills), so
both apps share it. The core is a library jar inside each app's boot jar, and clew's default
location, `classpath*:skills/`, serves only the application's own skills: it ignores every
dependency jar's, so a library can't publish skills to an app by being on its classpath. Each app
opts in by naming the core's folder in its `application.properties`:

```properties
clew.skills.locations=classpath*:labyrinth-skills/
```

## Run it on the JVM

From the root of a fresh clone:

```shell
./mvnw package -DskipTests -pl examples/everything/everything-http,examples/everything/everything-stdio -am
java -jar examples/everything/everything-http/target/example-everything-http-*.jar
```

The HTTP app listens at `http://localhost:8098/mcp`. A client launches the stdio app with this
command, whose `-Xlog` options keep the JVM's own output off standard output, which carries only
the protocol:

```shell
java -Xlog:disable -Xlog:all=warning:stderr -jar examples/everything/everything-stdio/target/example-everything-stdio-*.jar
```

### From a browser host

An MCP host that runs in a browser calls the server from a page on another origin, so the
browser asks the server for CORS first. List the host's page in `everything.cors.allowed-origins`:

```shell
java -jar examples/everything/everything-http/target/example-everything-http-*.jar \
  --everything.cors.allowed-origins=http://localhost:8093
```

With none listed, as by default, the app adds no CORS. clew still checks each request's `Origin`
itself: an origin that is not loopback must be in `clew.http.allowed-origins` too.
[everything-e2e](everything-e2e) tests the map view in such a host, basic-host.

## Build the images

```shell
examples/everything/test-images.sh
```

It builds both native images with `./mvnw -Pnative spring-boot:build-image`, tagged `local`, and
runs the same integration tests against each container. It needs a JDK 25 and Docker, with 8 GB
of memory for Docker on an Apple silicon Mac.
[Native Image](https://jwcarman.org/clew/guides/native-image/) has the details.

## Tests

`EverythingHttpTest` runs with `./mvnw -Pci verify`. `EverythingStdioIT` runs with
`-Dexamples.skipITs=false`: with no `clew.everything.stdio.command` set it launches the app from
the test classpath, which is how the examples workflow runs it on every push.
`EverythingBootJarIT` runs with it too: it starts the repackaged boot jar with `java -jar` and
checks the guide is served from the nested core jar, then adds a decoy jar with skills under
`skills/` through `loader.path` and checks clew ignores them.
`EverythingHttpRemoteIT` tests an HTTP server that is already running, at
`clew.everything.http.url`. `test-images.sh` runs both ITs against the images, and
`./native-acceptance.sh --leg everything` against the native binaries.

Tasks are kept in memory, so they don't survive a restart; [examples/tasks](../tasks) shows the
durable stores.
