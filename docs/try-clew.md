# Try clew in a minute

clew everything is one MCP server that uses every feature clew has: typed arguments, structured
output, an MCP Apps view, a tool error, a task, elicitation, a resource, a template, a prompt,
completions and a skill. It ships as two native container images, so you need Docker and an MCP
client, and no JDK or Maven:

| Image | Transport |
|-------|-----------|
| `ghcr.io/jwcarman/clew-everything` | Streamable HTTP, port 8080 in the container |
| `ghcr.io/jwcarman/clew-everything-stdio` | stdio, launched by the client |

Both are published from the 0.1.0 release onward, tagged with the version and `latest`, for
linux/amd64 and linux/arm64. Each starts with no environment, no file and no secret. To build
them yourself, `examples/everything/test-images.sh` builds both, tagged `local`
([Native Image](guides/native-image.md) has the details).

## Your client must speak MCP 2026-07-28

clew speaks MCP 2026-07-28 and nothing older, so the client must speak it too:

| Client | Works |
|--------|-------|
| [Claude Code](#claude-code) | Yes |
| [MCP Inspector](#mcp-inspector) | Yes, with the Modern protocol era |
| basic-host, the MCP Apps reference host | With ext-apps pull request #858 applied (see [The map view](#the-map-view)) |
| Claude Desktop | Once it supports 2026-07-28 |
| VS Code | Once it supports 2026-07-28 |

Checked with Claude Code 2.1.352 and MCP Inspector 2.20.0 in December 2026. The Inspector's
`--protocol-era modern` option arrived in 2.7.0, per its release notes, so releases from 2.7.0 on
may work too; only 2.20.0 was tested.

## Claude Code

Over stdio, Claude Code starts the container itself:

```bash
claude mcp add --transport stdio clew-everything -- docker run -i --rm ghcr.io/jwcarman/clew-everything-stdio
```

`-i` keeps the container's standard input open: that is the client's side of the conversation,
and without it the server reads end of input and exits at once. Never add `-t`: a terminal
rewrites the bytes and corrupts the JSON-RPC stream. `--rm` deletes the container when the client
stops it.

Over HTTP, start the server, then add it:

```bash
docker run -p 127.0.0.1:8080:8080 ghcr.io/jwcarman/clew-everything
claude mcp add --transport http clew-everything http://localhost:8080/mcp
```

`127.0.0.1:` publishes the port on this machine's loopback interface only, so nothing else on
your network can reach the server, which has no authentication.

## MCP Inspector

Start the HTTP server as above, then open the Inspector on it:

```bash
docker run -p 127.0.0.1:8080:8080 ghcr.io/jwcarman/clew-everything
npx @modelcontextprotocol/inspector --server-url http://localhost:8080/mcp --protocol-era modern
```

Switch the server on in the page that opens; it shows "MCP 2026-07-28" once connected. Without
`--protocol-era modern` the Inspector uses the older initialize handshake, which clew refuses. You
can also pick Modern under the server's Protocol Era setting.

## Another host

To reach the server from another host, drop the `127.0.0.1:` so Docker publishes the port on
every interface. Anyone who can reach that port can then use the server, which has no
authentication.

By default the HTTP server accepts requests with no `Origin` header or a loopback one, which is
what a client on the same machine sends. When a browser on another origin calls it, list that
origin:

```bash
docker run -p 8080:8080 -e CLEW_HTTP_ALLOWEDORIGINS=https://your.origin ghcr.io/jwcarman/clew-everything
```

The list replaces the loopback default; separate several origins with commas.

## What to try

The labyrinth has eight rooms; `labyrinth://map` lists their ids.

| Try | It shows |
|-----|----------|
| `measure_thread` with `corridors` 3, then 0 | Typed arguments and a generated schema; 0 is a tool error naming the limit |
| `describe_room` with `room` `bull-court` | A `ToolResult`: a sentence for the model, the room as structured content, with an output schema |
| `show_map` | A text map of every room for the model; in a host that shows [the map view](#the-map-view), the labyrinth drawn |
| `pull_the_thread` | A tool error with a code (`THREAD_SNAGGED`) and details the model can act on |
| `walk_the_labyrinth` with `corridors` 20 | A task: progress per corridor; cancel it partway |
| `plan_expedition` | Elicitation: a form with a room to choose and 2 torches by default |
| Read `labyrinth://map` | A static resource |
| Read `labyrinth://rooms/{room}`, typing `s` for `room` | A template whose variable completes (`sunken-stair`) |
| Get the `escape_plan` prompt, typing `b` for `room` | Prompt arguments: `room` completes, `companion` is optional |
| Read `skill://labyrinth-guide/SKILL.md`, or list skills in a host that supports them | [The labyrinth guide](#the-labyrinth-guide): a skill with a nested skill |

## The map view

`show_map` and `describe_room` link to an [MCP Apps](guides/apps.md) view, `ui://labyrinth/map`,
which a host that shows views draws as the labyrinth with the current room marked. Click a room:
the view calls `describe_room` for it, then the app-only `unwind_thread`, and Ariadne's thread is
laid from the Entrance to the room. Each tool sends the same result to every client, so a client
that shows no views, Claude Code among them, reads the text.

The host that draws it today is basic-host, the MCP Apps reference host, with
[pull request #858](https://github.com/modelcontextprotocol/ext-apps/pull/858) applied so it speaks
MCP 2026-07-28. Claude's custom connectors cannot connect to clew today: they open with the older
`initialize` handshake. basic-host runs in a browser, so the server must allow its page by CORS.
[everything-e2e](https://github.com/jwcarman/clew/tree/main/examples/everything/everything-e2e)
builds basic-host with that pull request, runs the server with CORS for it, and tests the view
with Playwright; its README shows how to run it.

## The labyrinth guide

The server offers one [skill](guides/skills.md), `labyrinth-guide`, from 0.3.0 on: how to explore
the labyrinth with `describe_room`, `show_map` and `labyrinth://map`, and when to walk it with the
`walk_the_labyrinth` task and how to follow its progress. Its `reference/rooms.md` lists every room
and its exits, and a nested skill, `labyrinth-guide/expedition-planning`, says how to answer
`plan_expedition`'s questions.

A host that implements the Skills extension lists both skills and loads one when it applies,
checking every file against the manifest's digests. The server's instructions also end with "Load
skill://labyrinth-guide/SKILL.md before exploring", so a host without the extension can still read
the guide with `resources/read`, without the digest checks. At the time of writing, Claude Code is
such a host.

## What else to know

The server logs one warning at startup, that no `clew.encryption.active-key` is set. That is
expected: the image uses an ephemeral key, so an answer the server is waiting for doesn't survive a
restart.

Tasks live in memory, so they don't survive a restart either, and two containers keep separate
tasks. [examples/tasks](examples.md#tasks) runs the same kind of task on Redis or PostgreSQL. A
tool hidden by method security needs a real identity, so it is in
[examples/secured](examples.md#secured), not here.

## JVM or native

The images are native, compiled with GraalVM. The same apps on the JVM against the native
binaries, outside a container, measured on an x86_64 Linux machine by the `everything` leg of
`./native-acceptance.sh` (the median of 3 runs):

| App | JVM startup | Native startup | JVM memory | Native memory |
|-----|-------------|----------------|------------|---------------|
| HTTP | 2485 ms | 110 ms | 497 MiB | 116 MiB |
| stdio | 1824 ms | 53 ms | 455 MiB | 76 MiB |

Startup is the time from launch to the first `server/discover` reply over stdio, or the first 200
over HTTP, which is polled about every 20 ms. Memory is the peak resident set size (Linux
`VmHWM`) read right after that first reply, not over a whole run.
[Native Image](guides/native-image.md) says how the leg works.

## How much code is this?

The six handler classes are 219 lines of Java, Javadoc included, not counting the license header,
the package line, imports and blank lines. The room data and the native-image hints add 118 more.
The map view's source, TypeScript and CSS, is in
[src/main/frontend](https://github.com/jwcarman/clew/tree/main/examples/everything/everything-core/src/main/frontend).
Read them in
[everything-core](https://github.com/jwcarman/clew/tree/main/examples/everything/everything-core/src/main/java/org/jwcarman/clew/examples/everything).
