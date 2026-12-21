# Example: everything

Every clew feature in one server, a labyrinth to explore: typed arguments, structured output, an
MCP Apps view, a tool error, a task, elicitation, a resource, a template, a prompt and completions.
It is the server behind [Try clew in a minute](https://jwcarman.org/clew/try-clew/), which says how
to run the published images from an MCP client and what to try.

| Module | What it is |
|--------|------------|
| `everything-core` | The handlers, the same for both transports, and the map view (`src/main/frontend`) |
| `everything-http` | The Streamable HTTP app; port 8098 on the JVM, 8080 in its image |
| `everything-stdio` | The stdio app, launched by a client |
| `everything-e2e` | Playwright tests of the map view in basic-host (Node, not Maven) |

The transport is fixed when a native image is built, so the two apps share one handler module.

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
`EverythingHttpRemoteIT` tests an HTTP server that is already running, at
`clew.everything.http.url`. `test-images.sh` runs both ITs against the images, and
`./native-acceptance.sh --leg everything` against the native binaries.

Tasks are kept in memory, so they don't survive a restart; [examples/tasks](../tasks) shows the
durable stores.
