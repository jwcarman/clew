# clew everything: the map view in a real host

There is no TCK for MCP Apps, so this tests the labyrinth map view the way the ext-apps project
tests its own examples: Playwright drives basic-host, the MCP Apps reference host, against clew
everything over HTTP. It is a Node project, not a Maven module, and is not part of `mvn verify`;
the examples workflow runs it in its `map-view` job.

The tests (`tests/map-view.spec.ts`) call `show_map` from basic-host's form and check that the
view draws all eight rooms with the Entrance current; that clicking the Minotaur's Den, or
pressing Enter on it, enters it and lays Ariadne's thread along the way there; that
`describe_room` for `bull-court` renders the view with Bull Court current; and that
`unwind_thread`, opened by itself, draws the map and the thread too.

## Run it

From the root of the repository, with a JDK 25 and Node:

```shell
./mvnw -pl examples/everything/everything-http -am package -DskipTests
cd examples/everything/everything-e2e
npm ci --ignore-scripts
npm run install-browser
npm test
```

`npm test` first builds basic-host (`npm run build-host`), then starts clew everything on 8098
with `--everything.cors.allowed-origins=http://localhost:8093`, basic-host on 8093 and its
sandbox on 8095, runs the tests in Chromium, and stops both servers. The ports must be free.
`--ignore-scripts` keeps the test's own dependencies from running install scripts; the
basic-host build runs its own `npm ci` with scripts, since ext-apps needs them. A failed test is
not retried, so a test that passes only on a second try fails the run.

## basic-host

`scripts/build-basic-host.sh` fetches
[ext-apps](https://github.com/modelcontextprotocol/ext-apps) at commit `28501ce9`, merges
pull request #858 (head `6ec1084b`), without which basic-host cannot speak MCP 2026-07-28, and
applies `patches/basic-host-sandbox-port.patch`, which moves the sandbox from its hard-coded
8081 to 8095. It builds into `ext-apps/`, which git ignores, and does nothing when that holds a
build of the same commits and patch. Delete the folder to rebuild from scratch. When #858 is
released, the merge and its pin go.
