# Example: stdio

Trailhead as an MCP server a client launches as a subprocess, over standard input and output. It
has two tools: `find_trails`, and `request_permit`, which asks the user a question. The handlers
are the ones you would write for HTTP; only the starter differs. Nothing here needs Docker.

## Run it

From the root of a fresh clone, build the example and the clew modules it needs, then run it:

```shell
./mvnw package -DskipTests -pl examples/stdio -am
cd examples/stdio
cat requests.jsonl | java -Xlog:disable -Xlog:all=warning:stderr -jar target/example-stdio.jar
```

The last command sends the three requests in `requests.jsonl` and prints one response line for
each on standard output. The banner and the logs scroll past on standard error. Closing standard
input (here, the end of `cat`) shuts the server down, and it answers what it was sent first.

stdio has no HTTP, so this example has no `requests.http`. `requests.jsonl` is the same idea: one
JSON-RPC request per line. Each carries the protocol version and the client's capabilities in
`params._meta`, as every request does. The third asks for `request_permit`, so its response is the
question (`resultType: input_required`) with a `requestState` token. A client answers by sending the
request again with that token and `inputResponses`; `StdioExampleTest` shows the retry.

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
  <artifactId>trailhead-stdio</artifactId>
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
    <!-- The one clew dependency. It brings no web stack. -->
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-stdio-spring-boot-starter</artifactId>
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

With `spring-boot-starter-parent`, `package` makes the executable jar, so there is no `repackage`
execution to add. It is `target/trailhead-stdio-0.0.1-SNAPSHOT.jar` (`<artifactId>-<version>.jar`),
not `target/example-stdio.jar`: use that path in the client config below.

Use the clew version you built, or the release once 0.1.0 is out. The pom leaves out the test
dependencies: they start the app as a subprocess, and they stay in the repo.

## Use it from a client

A client names the command to launch. For Claude Desktop (`claude_desktop_config.json`) or Claude
Code (`.mcp.json`):

```json
{
  "mcpServers": {
    "trailhead": {
      "command": "java",
      "args": [
        "-Xlog:disable", "-Xlog:all=warning:stderr",
        "-jar", "/path/to/example-stdio.jar"
      ]
    }
  }
}
```

A desktop app often has no `java` on its `PATH`: use the full path of the `java` binary as
`command` (or set `JAVA_HOME` for the client). The two `-Xlog` flags send the JVM's own messages (a class-data-sharing warning, for example) to
standard error, where they cannot corrupt the protocol stream.

## What it shows

| File | What it shows |
|------|---------------|
| `pom.xml` | `clew-stdio-spring-boot-starter` alone. It brings no web stack; Logback comes with it through `spring-boot-starter`, so no logging dependency is needed. |
| `TrailheadStdioApp` | A plain `@SpringBootApplication`. The transport runs because the starter is on the classpath and the app is not a web app. |
| `TrailTools` | `@ClewTool` methods, as over HTTP. Each logs one line with `LOG.info`. |
| `application.properties` | The server name and instructions. It leaves `spring.main.banner-mode` alone, to show the guard. |

Standard output is protocol-only, and clew guards it for you. Before logging starts it takes the
real standard output for the transport and points `System.out` at standard error. So the Spring
banner and the log lines (the `find_trails` one, for example) land on standard error without any
logging configuration. Run the jar without `cat` to see them. For the few writers the guard cannot
reach (the JVM's own logging, logback status messages), see
[Serving over stdio](https://jwcarman.org/clew/guides/transports/#serving-over-stdio) in the clew
manual.

The server seals the `requestState` token with a key it generates at startup, which is why it logs a
warning. To keep waiting requests across restarts, set `clew.replay.active-key`
(`openssl rand -base64 32`).

## Tests

```shell
../../mvnw test
```

`StdioExampleTest` starts the app as a subprocess with the test JVM's classpath, writes requests
to its standard input and reads standard output and standard error on separate threads. It does not
use `@SpringBootTest`: the stdio transport backs off there unless `clew.stdio.enabled=true`, since
standard input and output belong to the test runner. A subprocess is also the only way to see what a
real client sees. One test pipes `requests.jsonl` itself, so this file cannot go stale. Responses
are matched by `id`. `StdioJarIT` runs the packaged jar with the exact command above and checks that
standard output holds only JSON-RPC lines; it runs after `package`, with
`../../mvnw verify -Dexamples.skipITs=false`.
