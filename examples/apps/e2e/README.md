# clew apps: the trail card in a real host

There is no TCK for MCP Apps, so this tests the trail card view the way the ext-apps project tests
its own examples: Playwright drives basic-host, the MCP Apps reference host, against clew apps over
HTTP. It is a Node project, not a Maven module, and is not part of `mvn verify`; the examples
workflow runs it in its `map-view` job, after the labyrinth map view's tests.

The tests (`tests/trail-card.spec.ts`) call `show_trail` for `cinder-ridge` from basic-host's form
and check that the card shows its name, 11 miles, 3,040 ft of climb and its difficulty, with an
elevation profile of 12 points; that choosing Heron Marsh in the compare select calls the app-only
`compare_trails` and overlays a second profile; and that the select is reached with Tab and picked
from the keyboard.

## Run it

From the root of the repository, with a JDK 25 and Node:

```shell
./mvnw -pl examples/apps -am package -DskipTests
cd examples/apps/e2e
npm ci --ignore-scripts
npm run install-browser
npm test
```

`npm test` first builds basic-host (`npm run build-host`), then starts clew apps on 8094 with
`--trailhead.cors.allowed-origins=http://localhost:8093`, basic-host on 8093 and its sandbox on
8095, runs the tests in Chromium, and stops both servers. The ports must be free.

It reuses the basic-host build of [the map view's e2e](../../everything/everything-e2e/README.md)
(`everything-e2e/ext-apps`, made by its `scripts/build-basic-host.sh`, which `build-host` runs):
there is one copy, not two.
