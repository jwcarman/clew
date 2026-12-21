# Building an MCP App with clew: a walkthrough of the 0.2.0 design

This walks through building one MCP App end to end, written as the future **Guides → Apps** page
would be, against the approved design
([2026-12-20-clew-mcp-apps-design.md](2026-12-20-clew-mcp-apps-design.md)). None of it is built
yet. Names the design leaves to the builder (`ToolResult`, the versioned-URI form) are marked
*(name may change)*.

The example is a weather app: the model asks for a forecast, and the host shows an interactive card
with a "refresh" button and a unit toggle. The model gets one sentence; the card gets the data.

## What you need

- clew 0.2.0 (`clew-bom`) and a clew starter (Streamable HTTP for real hosts).
- Node 22 or later, only on the machine that builds the view. The server and CI don't need it if
  you commit the built view.
- A host that renders MCP Apps (Claude, or the ext-apps `basic-host` with PR #858 applied), and
  any CLI client (Claude Code) to check the text fallback.

## The shape of it

```
src/main/java/.../WeatherTools.java          the tools
src/main/frontend/                           the view's source (Vite project)
src/main/resources/ui/weather.html           the built view: one self-contained file
src/main/resources/application.yml           view metadata, only if you need any
```

Three pieces, and clew connects them by convention:

| You write | clew does |
|---|---|
| `@ClewApp` on a tool named `weather` | links it to `ui://weather` and writes `_meta.ui.resourceUri` on the tool |
| `ui/weather.html` on the classpath | serves it as the resource `ui://weather`, MIME `text/html;profile=mcp-app` |
| nothing | checks the link at startup, advertises the extension in `server/discover`, and hides app-only tools from clients that can't show apps |

## Step 1: the tool

```java
@Component
class WeatherTools {

  private final ForecastService forecasts;

  WeatherTools(ForecastService forecasts) {
    this.forecasts = forecasts;
  }

  record Forecast(String city, double tempC, String sky, List<Hour> hours) {}

  record Hour(String time, double tempC, String sky) {}

  @ClewTool(description = "The weather forecast for a city")
  @ClewApp // view ui://weather, file ui/weather.html
  ToolResult<Forecast> weather(String city, ClewContext ctx) {
    Forecast forecast = forecasts.forecast(city);
    String summary = "%s: %.0f°C and %s.".formatted(city, forecast.tempC(), forecast.sky());
    return ToolResult.of(forecast).withText(ctx.supportsApps() ? summary : textReport(forecast));
  }
}
```

What each part does:

- **`@ClewApp` with no value** links the tool to `ui://<tool name>`, here `ui://weather`, and
  so to the file `ui/weather.html`. Give a value to share one view between tools:
  `@ClewApp("ui://weather/card")` uses `ui/weather/card.html`.
- **`ToolResult<Forecast>`** *(name may change)*: `Forecast` becomes `structuredContent` (the data
  the view renders, which the model never sees) and the tool's output schema, as a returned record
  does today. `withText` sets the `content` text, which is what the model reads. Without
  `ToolResult`, a returned record still works, but its whole JSON goes into the model's context too.
- **`ctx.supportsApps()`** is true when the calling client declared the Apps extension. Use it to
  give a text-only client (Claude Code, say) a fuller answer: the spec asks every UI tool to work
  without its UI.

On the wire, `tools/list` now carries:

```json
{
  "name": "weather",
  "description": "The weather forecast for a city",
  "inputSchema": { "...": "..." },
  "outputSchema": { "...": "..." },
  "_meta": { "ui": { "resourceUri": "ui://weather" } }
}
```

## Step 2: a tool only the view calls

The refresh button needs a tool the model never sees:

```java
  @ClewTool(description = "Refresh the forecast shown in the weather card")
  @ClewApp(value = "ui://weather", visibility = AppVisibility.APP)
  Forecast refreshWeather(String city, String units) {
    return forecasts.forecast(city, units);
  }
```

- `visibility = APP` writes `_meta.ui.visibility: ["app"]`. Hosts keep the tool out of the model's
  tool list and let only the view call it.
- With `clew.apps.listing=filtered`, clew also leaves the tool out of `tools/list` for clients
  that don't declare the Apps extension. (The default of that setting waits on spike S0.)
  *(Note 2026-12-21: S0 set it to `all`; see 2026-12-21-clew-mcp-apps-spikes.md.)*
- clew never refuses the call itself on capability grounds. Method security still applies, so
  secure it as you would any tool.
- An app-only tool returns a plain record here: no model reads its result, so text doesn't matter.

To link every tool of a bean to one view, put `@ClewApp("ui://weather")` on the class instead, and
override it per method where needed.

## Step 3: the view

The view is a single HTML file that the host loads in a sandboxed iframe. It talks to the host
through the ext-apps SDK; clew never sees that traffic, only the tool calls the host forwards.

Create the Vite project in `src/main/frontend`:

```bash
cd src/main/frontend
npm init -y
npm install @modelcontextprotocol/ext-apps
npm install -D vite vite-plugin-singlefile typescript
```

`vite.config.ts` inlines all JavaScript and CSS into one file and writes it where clew looks:

```ts
import { defineConfig } from "vite";
import { viteSingleFile } from "vite-plugin-singlefile";

export default defineConfig({
  plugins: [viteSingleFile()],
  build: {
    outDir: process.env.CLEW_UI_OUT ?? "../resources/ui",
    emptyOutDir: false,
    rollupOptions: { input: "weather.html" },
  },
});
```

`weather.html` (keep the `<!doctype html>`: clew warns without it):

```html
<!doctype html>
<html lang="en">
  <head><meta charset="utf-8"><title>Weather</title></head>
  <body>
    <main id="card">Loading…</main>
    <button id="refresh">Refresh</button>
    <button id="units">°F</button>
    <script type="module" src="./weather.ts"></script>
  </body>
</html>
```

`weather.ts`:

```ts
import { App } from "@modelcontextprotocol/ext-apps";

type Forecast = { city: string; tempC: number; sky: string; hours: { time: string; tempC: number; sky: string }[] };

const app = new App({ name: "weather", version: "1.0.0" });
let current: Forecast | undefined;
let units = "C";

app.ontoolresult = (result) => {
  current = result.structuredContent as Forecast; // what ToolResult.of(...) carried
  render();
};

document.getElementById("refresh")!.onclick = async () => {
  if (!current) return;
  const result = await app.callServerTool({
    name: "refresh_weather",
    arguments: { city: current.city, units },
  });
  current = result.structuredContent as Forecast;
  render();
};

document.getElementById("units")!.onclick = () => {
  units = units === "C" ? "F" : "C";
  render();
};

function render() {
  if (!current) return;
  const t = (c: number) => (units === "C" ? c : c * 9 / 5 + 32).toFixed(0) + "°" + units;
  document.getElementById("card")!.innerHTML =
    `<h1>${current.city}</h1><p>${t(current.tempC)}, ${current.sky}</p>` +
    current.hours.map((h) => `<div>${h.time} ${t(h.tempC)} ${h.sky}</div>`).join("");
}

await app.connect();
```

Check the SDK calls against the ext-apps version you pin; the pattern (`new App`, `ontoolresult`,
`callServerTool`, `connect`) is the one in its README.

Build it:

```bash
npx vite build
```

That writes `src/main/resources/ui/weather.html`. Commit it: the server build then needs no Node.

## Step 4: view metadata (only if you need it)

A single-file view that only calls its server's tools needs no metadata: the host's restrictive
defaults are right. You need metadata when the view loads something from elsewhere, asks for a
device permission, or wants the host to draw a border:

```yaml
clew:
  apps:
    views:
      "[weather]":
        csp:
          connect-domains: ["https://api.weather.example"]
          resource-domains: ["https://tiles.weather.example"]
        prefers-border: true
        title: Weather card
        description: An interactive forecast card
    defaults:
      permissions: [clipboard-write]
```

- The key is the view's path in brackets (`ui://weather` → `[weather]`, `ui://weather/card` →
  `[weather/card]`).
- A per-view value replaces the default for that field. Lists aren't merged.
- Different domains per environment: put `${...}` in the value
  (`connect-domains: ["${WEATHER_API}"]`), since an environment variable can't express the bracket
  key.
- `domain` (a dedicated origin for the view) depends on the host: Claude and OpenAI expect
  different formats, so one value suits one host.
- A misspelled view key or an unknown permission fails startup.

clew writes this as `_meta.ui` on both the `resources/list` entry and the `resources/read` content.

## Step 5: run it

Start the app. The banner shows the view:

```
clew 0.2.0 · MCP 2026-07-28 · Streamable HTTP at /mcp
  tools      2  weather, refresh_weather
  apps       1  weather
```

If something is wrong, startup fails and names the fix. For example:
- `@ClewApp` links `ui://weather/card` but there's no `ui/weather/card.html` (or `@ClewResource`
  serving it).
- `@ClewApp` sits on a method that isn't a `@ClewTool`.
- A view URI has a path outside lowercase `[a-z0-9._-]` segments.

## Step 6: try it in a host

*(Note 2026-12-21: Claude's connectors could not connect to clew (legacy `initialize`); see
2026-12-21-clew-mcp-apps-spikes.md and the Apps guide's Hosts section.)*

- **Claude:** expose the server over HTTPS (a tunnel such as `cloudflared` works for trying it),
  add it as a custom connector, and ask "what's the weather in Columbus?". The card renders; the
  refresh button calls `refresh_weather`.
- **basic-host** (ext-apps): run it with PR #858 applied (stock `basic-host` can't reach a
  2026-07-28-only server yet), point it at `http://localhost:8080/mcp`.
- **Claude Code** (no Apps support): the same question gets `textReport(...)`, and with
  `clew.apps.listing=filtered` it never sees `refresh_weather`.

## Step 7: a fast development loop

In a `dev` profile:

```yaml
clew:
  apps:
    reload: true # re-read the view on every resources/read; no caching, no versioned URIs
```

and build the view straight into the running app's classpath:

```bash
CLEW_UI_OUT=../../../target/classes/ui npx vite build --watch
```

Edit `weather.ts`, reopen the card in the host, and it's the new version: no restart. Hosts cache
views too, so if one shows a stale card, reopen the conversation. Never turn `reload` on in
production.

## Step 8: shipping

- **Caching:** convention views are served with `cacheScope: public` and a TTL from
  `clew.apps.ttl` (1 hour by default).
- **Versioned URIs:** with `clew.apps.versioned-uris=true`, the tools advertise
  `ui://weather?v=<hash>` *(form may change)*, so a new build never meets a stale cached view.
- **Native:** nothing to do. clew registers a native hint for every linked view's exact path.
- **Rebuilding the view in CI** is optional. The design's pattern is a `frontend` Maven profile
  (`frontend-maven-plugin`, pinned Node) that rebuilds it, and a check that fails when the
  committed file is out of date.

## Going further

- **A generated or secured view:** declare it with a method instead of a file. Any
  `@ClewResource` with a `ui://` URI is a view, and method security, observability and audit apply
  as for any resource:

  ```java
  @ClewResource(uri = "ui://weather/admin")
  @PreAuthorize("hasRole('ADMIN')")
  String adminView() {
    return renderAdminHtml();
  }
  ```

  Remember that a view secured more tightly than the tool that links it fails only inside the host.
- **Typed metadata from a method view:** return
  `TextResourceContents.of(uri, html).withUi(new AppViewMeta(...))`. That replaces the configured
  metadata for that content.
- **Durable tasks:** a `@ClewTask` tool can carry `@ClewApp`, but what hosts give a view during a
  task is still unverified (spike S1). Until then, don't make a view-called tool `required` as a
  task. *(Note 2026-12-21: S1 found basic-host runs a view's task call synchronously; the walk
  view was dropped. See 2026-12-21-clew-mcp-apps-spikes.md.)*
- **Convention views are open to every caller.** Put anything sensitive in the tools' results,
  which method security guards, not in the HTML.
