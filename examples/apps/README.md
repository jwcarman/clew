# Example: apps

Trailhead trail cards: one MCP Apps view, `ui://trail`, that draws a trail's card with its
distance, climb, difficulty and an SVG elevation profile. The model calls `show_trail`; a host
that shows views draws the card, and every other client reads the result's one-line summary. The
view calls a second tool, `compare_trails`, to lay another trail's profile over the first; that
tool is app-only, so hosts keep it from the model. Nothing here needs Docker or any other service.

## Run it

From the root of a fresh clone, build the clew modules this example needs once, then run it:

```shell
./mvnw install -DskipTests -DskipITs -pl examples/apps -am
cd examples/apps
../../mvnw spring-boot:run
```

The server listens on <http://localhost:8099/mcp>. Run its tests, from this directory, with
`../../mvnw test`.

## The view

A view is an HTML file, and a tool links to it with `@ClewApp`. `TrailCardTools` carries
`@ClewApp("ui://trail")` on the class, which links every tool in it, and clew serves the view
from `ui/trail.html` on the classpath, the URI after `ui://` plus `.html`:

| Tool | Linked how | Who calls it |
|------|------------|--------------|
| `show_trail` | the class's `@ClewApp` | the model; the host then draws the card |
| `compare_trails` | its own `@ClewApp(value = "ui://trail", visibility = AppVisibility.APP)` | the view only, with `callServerTool` |

Both return a `ToolResult`: structured content for the view (a `TrailCard`, or a
`TrailComparison` of two) and text for the model, so the same result works for every client. A
text-only client calling `show_trail` with `cinder-ridge` reads
`Cinder Ridge: 11 miles, 3,040 ft of climb, hard.` An unknown trail is a tool error that lists the
trail ids.

The trails are `examples/http`'s four, each with a hand-written profile: one elevation per mile,
from the trailhead (mile 0) to the end. The climb is the sum of every rise along it.

`application.properties` sets the port, the server name, the instructions clients read from
`server/discover`, and `clew.apps.views.[trail].prefers-border=true`, which the view's
`_meta.ui` carries to ask the host for a border.

### Who sees `compare_trails`

By default, `clew.apps.listing=all`, every client lists `compare_trails`, marked
`"visibility": ["app"]` in its `_meta.ui`, and a host that follows the spec keeps it from the
model. With `clew.apps.listing=filtered`, only a client that declares the MCP Apps extension
(`io.modelcontextprotocol/ui`) lists it. Filter only when every host you serve declares the
extension: a host that draws views without declaring it would lose the tool.

## See it in a host

A host draws the view in a sandboxed iframe and passes it each tool result. basic-host, the MCP
Apps reference host, runs in a browser, so the browser asks this server for CORS first: list the
host's page in `trailhead.cors.allowed-origins` (`BrowserHostCors`). With none listed, as by
default, the app adds no CORS.

[`examples/everything/everything-e2e`](../everything/everything-e2e/README.md) builds basic-host
from source and tests clew everything's map view in it. Build basic-host there once
(`npm ci --ignore-scripts`, then `npm run build-host`), then run this app and the host side by
side:

```shell
# From examples/apps
../../mvnw spring-boot:run -Dspring-boot.run.arguments=--trailhead.cors.allowed-origins=http://localhost:8093

# From examples/everything/everything-e2e/ext-apps/examples/basic-host
HOST_PORT=8093 SANDBOX_PORT=8095 SERVERS='["http://localhost:8099/mcp"]' node serve.ts
```

Open <http://localhost:8093>, call `show_trail` with `{"name": "cinder-ridge"}`, and the card
appears; choose another trail under "Compare with" to overlay its profile.

## The frontend

The view's source is in `src/main/frontend`: `trail.html`, `src/main.ts` and `src/style.css`,
with no framework. `main.ts` uses the `App` class of `@modelcontextprotocol/ext-apps`: its
`toolresult` handler draws the card from the result's structured content, and the select calls
`compare_trails` with `app.callServerTool`. The chart is one SVG, a polyline per trail over axes
in miles and feet, labelled with `aria-label` for screen readers; the select is a plain, labelled
`<select>`, so it is reachable from the keyboard.

Vite and `vite-plugin-singlefile` build it into one file, every script and style inlined, at
`src/main/resources/ui/trail.html`. `third-party-notices.ts` puts the license notice of each
bundled package at the top of the script. The built file is committed, so building the server
needs no Node. After a change to the frontend, rebuild it with the `frontend` profile, which
downloads a pinned Node into `target/node` and installs the dependencies `package-lock.json`
pins:

```shell
../../mvnw -Pfrontend generate-resources
```

Commit the rebuilt `trail.html` with the change. The Examples workflow rebuilds it and fails when
the result differs from the committed file.

## Try it

`requests.http` has one request for each step above: `server/discover`, `tools/list`, the view
from `resources/read`, `show_trail` (a card and an unknown trail) and `compare_trails`. The tests
are the source of truth: no test runs `requests.http` itself.

- **IntelliJ IDEA:** open `requests.http`, choose the `dev` environment (`http-client.env.json`
  sets the port to 8099) and run a request.
- **curl:** send the same JSON. Every request needs these headers, and `Mcp-Name` must equal the
  `name` (or `uri`) in the body:

  ```shell
  curl http://localhost:8099/mcp \
    -H 'Content-Type: application/json' \
    -H 'Accept: application/json, text/event-stream' \
    -H 'MCP-Protocol-Version: 2026-07-28' \
    -H 'Mcp-Method: tools/call' \
    -H 'Mcp-Name: show_trail' \
    -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{
          "name":"show_trail",
          "arguments":{"name":"cinder-ridge"},
          "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                   "io.modelcontextprotocol/clientCapabilities":{}}}}'
  ```

## Use it outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
this standalone `pom.xml` builds the same app, the `frontend` profile included:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.1</version>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>trailhead-cards</artifactId>
  <version>0.0.1-SNAPSHOT</version>

  <properties>
    <java.version>25</java.version>
    <frontend-maven-plugin.version>2.0.2</frontend-maven-plugin.version>
    <frontend.node.version>v26.15.1</frontend.node.version>
  </properties>

  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>org.jwcarman.clew</groupId>
        <artifactId>clew-bom</artifactId>
        <version>0.5.0</version>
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
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>

  <profiles>
    <profile>
      <!-- Rebuilds src/main/resources/ui/trail.html from src/main/frontend. -->
      <id>frontend</id>
      <build>
        <plugins>
          <plugin>
            <groupId>com.github.eirslett</groupId>
            <artifactId>frontend-maven-plugin</artifactId>
            <version>${frontend-maven-plugin.version}</version>
            <configuration>
              <workingDirectory>src/main/frontend</workingDirectory>
              <installDirectory>${project.build.directory}/node</installDirectory>
            </configuration>
            <executions>
              <execution>
                <id>install-node</id>
                <goals>
                  <goal>install-node-and-npm</goal>
                </goals>
                <configuration>
                  <nodeVersion>${frontend.node.version}</nodeVersion>
                </configuration>
              </execution>
              <execution>
                <id>npm-ci</id>
                <goals>
                  <goal>npm</goal>
                </goals>
                <configuration>
                  <arguments>ci --no-audit --no-fund</arguments>
                </configuration>
              </execution>
              <execution>
                <id>build-view</id>
                <goals>
                  <goal>npm</goal>
                </goals>
                <configuration>
                  <arguments>run build</arguments>
                </configuration>
              </execution>
            </executions>
          </plugin>
        </plugins>
      </build>
    </profile>
  </profiles>
</project>
```

The pom leaves out the test dependencies: the tests use `example-test-support`, a small MCP
client in this repo's `examples/` folder, so they stay in the repo.
