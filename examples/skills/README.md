# Example: skills

Trailhead trip planning: one skill, `trip-planning`, served from the app's own classpath. An agent
that connects reads the skill, which tells it how to pick a trail with the `find_trails` tool and
when to ask the user about permits. Nothing here needs Docker or any other service.

## Run it

From the root of a fresh clone, build the clew modules this example needs once, then run it:

```shell
./mvnw install -DskipTests -DskipITs -pl examples/skills -am
cd examples/skills
../../mvnw spring-boot:run
```

The server listens on <http://localhost:8100/mcp>. Run its tests, from this directory, with
`../../mvnw test`.

## The skill

A skill is a folder with a `SKILL.md`, and clew serves every one it finds under `skills/` on the
classpath. This app has one:

```text
src/main/resources/skills/
  trip-planning/
    SKILL.md              the skill: frontmatter, then a body in Markdown
    reference/
      permits.md          a file the body links to
```

The folder name is the skill's path in its URI, `skill://trip-planning/SKILL.md`, and the
frontmatter `name` must match it. The `description` says when to use the skill; a client lists
skills by `name` and `description` and reads the body only when the skill applies. The body links
`reference/permits.md` with a relative link, and the client reads it from
`skill://trip-planning/reference/permits.md` when it needs it.

The default location is `classpath*:skills/`, so this app sets no `clew.skills.locations`. Only the
app's own `skills/` is served from a jar: a dependency's skills are ignored under that name, so a
library cannot add skills to your app by accident. See the Skills guide for serving skills from
another folder or jar.

`application.properties` sets the port, the server name and the instructions clients read from
`server/discover`. The instructions point at `skill://trip-planning/SKILL.md`, which is how a
client that has not listed skills yet learns where to start.

## What the server offers

| Method | What it returns |
|--------|-----------------|
| `server/discover` | The `io.modelcontextprotocol/skills` extension, with `directoryRead: true` |
| `skills/list` | `trip-planning`, its frontmatter, and a manifest of its two files with `sha256` digests and sizes |
| `skills/get` | The same entry for one skill, by the URI of its `SKILL.md` |
| `resources/read` | One file, by URI |
| `resources/directory/read` | The entries of one folder, such as `skill://trip-planning` |

Skill files are not in `resources/list`: a client finds skills through `skills/list`.

## Develop a skill

The files are read when the app starts and cached for `clew.skills.ttl` (five minutes by default,
and a client may keep a result that long). While you write a skill, set `clew.skills.ttl=0` so a
client does not keep an old copy, and run the app with Spring Boot DevTools, which this pom
includes as an optional dependency (the packaged jar leaves it out):

```shell
../../mvnw spring-boot:run -Dspring-boot.run.arguments=--clew.skills.ttl=0
```

DevTools restarts the app when a file under `target/classes` changes, so an edit to
`src/main/resources/skills/` restarts it once it reaches `target/classes/skills/`: your IDE's build
does that, or run `../../mvnw process-resources` in another terminal. A skill in a `file:`
location is not on the classpath, so add its folder to `spring.devtools.restart.additional-paths`
to have a change restart the app.

## Try it

`requests.http` has one request for each method above. The tests are the source of truth: no test
runs `requests.http` itself.

- **IntelliJ IDEA:** open `requests.http`, choose the `dev` environment (`http-client.env.json`
  sets the port to 8100) and run a request.
- **curl:** send the same JSON. Every request needs these headers:

  ```shell
  curl http://localhost:8100/mcp \
    -H 'Content-Type: application/json' \
    -H 'Accept: application/json, text/event-stream' \
    -H 'MCP-Protocol-Version: 2026-07-28' \
    -H 'Mcp-Method: skills/list' \
    -d '{"jsonrpc":"2.0","id":1,"method":"skills/list","params":{
          "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                   "io.modelcontextprotocol/clientCapabilities":{}}}}'
  ```

## Use it outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
use the standalone `pom.xml` in [`examples/http`](../http/README.md#use-it-outside-this-repo): this
app needs the same dependencies, and an app of your own needs nothing extra to serve skills. Put
`skills/<name>/SKILL.md` under `src/main/resources` and the starter serves it.
