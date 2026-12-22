# Apps

MCP Apps (the `io.modelcontextprotocol/ui` extension) lets a host show a tool's result as an
interactive HTML view instead of text. The view is a small web app in one HTML file, and its
backend is the server's own tools. clew serves the view and its metadata, links tools to it, and
checks every link at startup; the view's JavaScript, the iframe it runs in and the messages
between them belong to the host and the view.

The running example is a weather card: the model asks for a forecast, and the host shows a card
with a refresh button. The model reads one sentence; the card gets the data.

```text
src/main/java/.../WeatherTools.java       the tools
src/main/frontend/                        the view's source (a Vite project), optional
src/main/resources/ui/weather.html        the built view: one self-contained file
src/main/resources/application.yml        the view's metadata, only if it needs any
```

| You write | clew does |
|---|---|
| `@ClewApp` on a tool named `weather` | Links it to the view `ui://weather` and writes `_meta.ui.resourceUri` on the tool |
| `ui/weather.html` on the classpath | Serves it as the resource `ui://weather`, MIME `text/html;profile=mcp-app` |
| Nothing | Checks the link at startup and advertises the extension in `server/discover` |

## The convention

A view is a resource whose URI starts with `ui://`. For each view a tool links to and no method
declares, clew loads exactly `classpath:ui/<path>.html`, where `<path>` is the URI after `ui://`:
`ui://weather` is `ui/weather.html`, and `ui://labyrinth/map` is `ui/labyrinth/map.html`. Nothing
is scanned, so a file no tool links to is not a view, and an HTML file a dependency ships never
becomes one.

- The path is segments of lowercase letters, digits, `.`, `_` and `-`, separated by `/`, and no
  segment is `.` or `..`. A URI whose scheme is `ui` in any case must follow the rule, or startup
  fails.
- The file is read once at startup, as UTF-8, and served as it is, a byte order mark and line
  endings included. A missing or empty file, or one that is not valid UTF-8, fails startup naming
  the path:

    ```text
    View 'ui://weather' (linked by tool 'weather'): classpath:ui/weather.html was not found; add the file, or declare a @ClewResource with uri "ui://weather"
    ```

- A file that does not start with `<!doctype html>` logs a warning: hosts expect an HTML5
  document.
- The view's name in `resources/list` is its path. Its title and description come from
  [configuration](#metadata) or are left out.
- `server/discover` advertises the extension under `capabilities.extensions` once any view is
  registered: `"io.modelcontextprotocol/ui": {"mimeTypes": ["text/html;profile=mcp-app"]}`.
- The banner gains an `apps` row naming the views by path:

    ```text
      resources   0
      templates   0
      apps        1  weather
      completions 0
    ```

A view a method serves (see [Secured and generated views](#secured-and-generated-views)) counts in
both the `resources` and `apps` rows; a file view only in `apps`.

## Linking a tool: `@ClewApp`

```java
@Component
public class WeatherTools {

  public record Forecast(String city, double tempC, String sky, List<Hour> hours) {}

  public record Hour(String time, double tempC, String sky) {}

  private final ForecastService forecasts;

  public WeatherTools(ForecastService forecasts) {
    this.forecasts = forecasts;
  }

  @ClewTool(description = "The weather forecast for a city", readOnly = Hint.TRUE)
  @ClewApp // the view ui://weather, from ui/weather.html
  public ToolResult<Forecast> weather(
      @Schema(description = "The city, such as Columbus") String city) {
    Forecast forecast = forecasts.forecast(city);
    return ToolResult.of(forecast).withText(summary(forecast));
  }

  private static String summary(Forecast forecast) {
    return "%s: %.0f°C and %s.".formatted(forecast.city(), forecast.tempC(), forecast.sky());
  }
}
```

`tools/list` then carries the link:

```json
{
  "name": "weather",
  "description": "The weather forecast for a city",
  "inputSchema": { "...": "..." },
  "outputSchema": { "...": "..." },
  "_meta": { "ui": { "resourceUri": "ui://weather" } }
}
```

- **Bare**, `@ClewApp` links to `ui://<tool name>`. The tool name must then be a valid view path:
  a default snake_case name such as `refresh_weather` is, but `@ClewTool(name = "Get Weather")`
  fails startup, asking you to give `@ClewApp` a value.
- **Named**, `@ClewApp("ui://weather/card")` links to that view, here `ui/weather/card.html`.
- **On the class**, `@ClewApp("ui://weather")` links every tool of the bean to one view, and a
  method's own `@ClewApp` wins over it. A value is required there, and a class-level `@ClewApp` on a
  bean with no `@ClewTool` method fails startup. `@ClewApp` is not inherited: put it on the bean's
  own class.
- **Several tools, one view.** Any number of tools may link one view; it is loaded and registered
  once. An app-only helper that several views call links to any one of them: the host uses
  `resourceUri` only to show that tool's own results, which an app-only helper's never are.
- `@ClewApp` on a method without `@ClewTool` fails startup.

## Visibility and app-only tools

The refresh button needs a tool the view calls and the model never sees:

```java
  @ClewTool(description = "Refreshes the forecast in the weather card", readOnly = Hint.TRUE)
  @ClewApp(value = "ui://weather", visibility = AppVisibility.APP)
  public ToolResult<Forecast> refreshWeather(
      @Schema(description = "The city, such as Columbus") String city) {
    Forecast forecast = forecasts.forecast(city);
    return ToolResult.of(forecast).withText(summary(forecast));
  }
```

`visibility` lists who may call the tool: `AppVisibility.MODEL`, `AppVisibility.APP`, or both, the
default. It is written to `_meta.ui.visibility` only when it is not the default, here
`"visibility": ["app"]`, and an empty array fails startup. The spec obliges hosts to keep a tool
without `model` from the model, and to refuse a view's call to a tool without `app`.

clew never refuses a call because of visibility or the client's capabilities: a host may forward a
view's call without declaring anything. An app-only tool is an ordinary tool to clew, so validate
its arguments and secure it as you would any other. Which clients see it in `tools/list` is the
[listing](#listing) setting.

## Results for every client

The Apps model is graceful degradation: one tool serves every client. Its `content` is what the
model reads, and what a host that shows no views displays, so it must make sense on its own. Its
`structuredContent` is the view's data, which the model never sees. A
[`ToolResult`](tools.md#text-for-the-model-data-for-a-view) gives the two different values:
`ToolResult.of(forecast)` is the view's data, and `withText(...)` the model's sentence. A tool that
returns the bare record still works, but its whole JSON reaches the model's context too.

The spec requires a meaningful `content` array even when a view shows the result, so a `@ClewApp`
tool the model can call fails startup if it returns `void`; an app-only tool, whose result reaches
only the view, may. A returned `CallToolResult` is sent as it is, empty `content` included: that is
yours to fill.

The everything example's map view works this way: `show_map` sends the model a text map of every
room and the view the rooms to draw, and the same result goes to every client.

For the rare tool that must behave differently when the client renders views, `ClewToolContext` has
`supportsApps()`. It is true when the request's client capabilities declare
`extensions["io.modelcontextprotocol/ui"]` as an object whose `mimeTypes` holds
`text/html;profile=mcp-app`; any other shape counts as false. Inside a [task](tasks.md) it answers
for the request that created the task, even after another node took it over. Do not lean on it: a
host that renders views need not declare the extension. basic-host, the reference host, declares
nothing on any request, so `supportsApps()` is false there while it draws the view.

## Metadata

A single-file view that only calls its own server's tools needs no metadata: the host's
restrictive defaults are right. A view that loads something from elsewhere, asks for a device
permission, or wants a border gets metadata from configuration:

```yaml
clew:
  apps:
    views:
      "[weather]":
        title: Weather card
        description: An interactive forecast card
        csp:
          connect-domains: ["https://api.weather.example"]
          resource-domains: ["https://tiles.weather.example"]
        prefers-border: true
    defaults:
      permissions: [clipboard-write]
```

- The key is the view's path in brackets: `ui://weather` is `[weather]`, `ui://weather/card` is
  `[weather/card]`. YAML needs the quotes and brackets; in a `.properties` file it is
  `clew.apps.views.[weather].title`. A key that names no view fails startup, listing the views.
- `csp` takes `connect-domains`, `resource-domains`, `frame-domains` and `base-uri-domains`.
  `permissions` takes `camera`, `microphone`, `geolocation` and `clipboard-write`; an unknown name
  fails startup.
- `clew.apps.defaults` holds the same fields but `title` and `description`, for every view. A
  view's own value replaces the default for that field, and lists are not merged.
- An environment variable cannot express the bracketed key. For values that differ per
  environment, put a placeholder in the value: `connect-domains: ["${WEATHER_API_ORIGIN}"]`.
- `domain`, the origin the host runs the view on, is host-specific: each host documents its own
  format, so one value suits one host. clew does not tell a handler which host is calling, so it
  cannot choose a value per host.

clew writes the result as `_meta.ui` on the view's `resources/list` entry and on its
`resources/read` content; unset fields are left out. `title` and `description` apply to file views
only, and the rest to method views too (see below).

## Listing

`clew.apps.listing` decides who sees app-only tools in `tools/list`, and views in
`resources/list`:

- `all`, the default, lists them to every client.
- `filtered` lists them only to a client that declares the extension on the request.

The default is `all` because a host that renders views need not declare the extension: basic-host
renders the view without declaring it on any request, so `filtered` would hide the view's own
app-only tools from the host that shows it. Use `filtered` when every host your server serves
declares the extension; it keeps app-only tools away from clients that know nothing of views. A
client that does not know the extension ignores `_meta.ui`, so under `all` it may list an app-only
tool to its model.

`all` departs from the spec's SHOULD ("Servers SHOULD check client capabilities before
registering UI-enabled tools") on purpose: under MCP 2026-07-28 capabilities arrive per request,
with no connection to register tools against, and hosts that render views, like basic-host, need
not declare the extension. `filtered` is the closer reading: it hides app-only tools and views from
clients that do not declare the extension. Model-visible linked tools are listed in both modes.

In either mode a `tools/call` of an app-only tool and a `resources/read` of a view work for any
caller that method security lets through.

## Versioned URIs

A host may fetch and cache a view by its URI, so a new build under the same URI could be shown
stale. With `clew.apps.versioned-uris=true`, each file view is served under its URI plus
`?v=` and the first 12 hex digits of the SHA-256 of the file, such as `ui://weather?v=3f2a9c1e0b7d`:
the linked tools' `resourceUri` and the `resources/list` entry name that URI, and the plain one no
longer reads. `@ClewApp` and the configuration keys keep the plain URI.

It is off by default: when its page was reloaded after the view changed and the server restarted,
basic-host read the view again and showed no stale copy. Method views are never versioned, since
their content is made per request, and versioning is off while
[reloading](#the-development-loop).

## The development loop

`clew.apps.reload=true` reads the file again on every `resources/read`, serves it with a time to
live of zero, and turns versioning off. Turn it on in a `dev` profile only:

```yaml
# application-dev.yml
clew:
  apps:
    reload: true
```

Build the view straight into the running application's classes, and reopen it in the host:

```bash
cd src/main/frontend
npx vite build --watch --outDir ../../../target/classes/ui
```

Hosts cache views too: if one shows a stale view, reload the host's page or start a new
conversation.

## Secured and generated views

**A file view is open to every caller.** It has no handler, so method security never applies to
it: anyone who can reach the endpoint can read it (with [`clew-oauth2`](security.md), anyone with
a valid token). Keep anything sensitive out of the HTML and in the tools' results, which method
security guards.

**A method view** is any `@ClewResource` whose `uri` starts with `ui://`. Use one for a view that
is secured, generated per request, or linked by no tool. A tool that links its URI reads it from
the method, and no file is loaded:

```java
@ClewResource(uri = "ui://weather/admin", description = "The weather admin card")
@PreAuthorize("hasRole('ADMIN')")
public String adminView() {
  return renderAdminHtml();
}
```

- Its `mimeType` defaults to `text/html;profile=mcp-app`; any other fails startup. Every content
  item it returns is sent at the view's URI with that MIME type.
- It must return a complete HTML5 document, starting `<!doctype html>`, as the spec requires. clew
  does not check it (a file view's doctype is only warned about), so the host is the first to
  complain.
- Method security, observability and audit apply as to any [resource](resources.md). A hidden view
  reads as "Resource not found", so a view secured more tightly than a tool that links it fails
  only inside the host. Secure the view no tighter than its tools.
- The configured metadata (all but `title` and `description`, which come from the annotation) is
  added to each content item that has no `_meta.ui` of its own. To set it in code, return
  `TextResourceContents.of(uri, html).withUi(new AppViewMeta(csp, permissions, domain,
  prefersBorder))`: an item's own `_meta.ui` replaces the configured metadata whole.
- A `ui://` `@ClewResourceTemplate` fails startup: declare one `@ClewResource` per view.

A file view's read result has `cacheScope` `public` and a time to live of `clew.apps.ttl`; a method
view's has what the method returns (`private` and zero for a `String`).

## Assets

The host runs the view in a sandboxed iframe whose default content security policy allows no
other origin, and clew serves one document per view, so a relative `<script src>` has nothing to
load. Either:

- **inline everything** into the one file, as the [Vite recipe](#building-the-view) does; or
- **load from a CDN**, listing its origins in `csp.resource-domains` (and an API the view calls
  in `csp.connect-domains`).

## Size

A view travels whole, as a JSON string inside the `resources/read` answer, and the host does not
compress it. Over HTTP, turn on Spring Boot's response compression: a plain `resources/read`
answer is `application/json`, which Spring Boot compresses by default once compression is on.

```yaml
server:
  compression:
    enabled: true
```

- **Cache it.** A file view is sent with `cacheScope` `public` and a time to live of
  `clew.apps.ttl` (one hour by default), and [versioned URIs](#versioned-uris) let a host keep it
  until it changes.
- **Keep it small.** Leave images, fonts and heavy libraries out of the bundle; load them from a
  CDN listed in `csp.resource-domains`. The labyrinth map view, ext-apps SDK included, is about
  230 KiB, and about 61 KiB with gzip.
- A file view larger than `clew.apps.size-warning` (1MB by default; `0` turns it off) logs a
  warning at startup that points here.

## Hosts

- **basic-host**, the reference host from
  [ext-apps](https://github.com/modelcontextprotocol/ext-apps), renders clew's views. It needs
  [pull request #858](https://github.com/modelcontextprotocol/ext-apps/pull/858) applied to speak
  MCP 2026-07-28, until a release includes it.
- **A browser host** calls the server from a page on another origin, so the server must answer
  CORS, and an origin that is not loopback must be in `clew.http.allowed-origins`. See
  [Browser hosts](transports.md#browser-hosts).
- **Claude's custom connectors** (claude.ai, Claude Desktop) cannot connect to a clew server today:
  they open with the older `initialize` handshake, and clew speaks MCP 2026-07-28 only. Claude Code
  does connect (checked with Claude Code 2.1.352 in December 2026), but shows no views, so it reads
  each tool's text.
- **Testing a view in a real host:** the everything example's
  [everything-e2e](https://github.com/jwcarman/clew/tree/main/examples/everything/everything-e2e)
  drives basic-host with Playwright against clew everything, calling the tools and clicking the
  view.
- **Tasks:** basic-host forwards a view's calls without the tasks extension, so a
  [task tool](tasks.md) a view calls runs synchronously, and the view gets nothing until it ends.
  Do not make a tool a view calls `@ClewTask(required = true)`: that call gets -32021.

## Building the view

clew does not build the view; any single HTML file works. The everything example builds its view
with [Vite](https://vite.dev) and `vite-plugin-singlefile`, which inline every script and style
into one file, and talks to the host with the ext-apps SDK. In `src/main/frontend`:

```bash
npm init -y
npm install @modelcontextprotocol/ext-apps
npm install -D vite vite-plugin-singlefile typescript
```

`vite.config.ts` writes the one file where clew looks for it:

```ts
import { defineConfig } from "vite";
import { viteSingleFile } from "vite-plugin-singlefile";

export default defineConfig({
  plugins: [viteSingleFile()],
  build: {
    outDir: "../resources/ui",
    emptyOutDir: false,
    // One file has no chunks to preload.
    modulePreload: { polyfill: false },
    rolldownOptions: { input: "weather.html" },
  },
});
```

`weather.html`, with the `<!doctype html>` clew checks for:

```html
<!doctype html>
<html lang="en">
  <head><meta charset="utf-8" /><title>Weather</title></head>
  <body>
    <main id="card">Loading…</main>
    <button id="refresh">Refresh</button>
    <script type="module" src="./src/main.ts"></script>
  </body>
</html>
```

`src/main.ts` reads the result's `structuredContent` and calls the app-only tool:

```ts
import { App } from "@modelcontextprotocol/ext-apps";

type Forecast = { city: string; tempC: number; sky: string };
type Result = { isError?: boolean; structuredContent?: unknown };

const app = new App({ name: "weather", version: "1.0.0" });
const card = document.getElementById("card") as HTMLElement;
let current: Forecast | undefined;

function show(result: Result): void {
  if (result.isError || !result.structuredContent) {
    return;
  }
  current = result.structuredContent as Forecast; // what ToolResult.of(...) carried
  card.textContent = `${current.city}: ${current.tempC.toFixed(0)}°C, ${current.sky}`;
}

(document.getElementById("refresh") as HTMLElement).onclick = async () => {
  if (current) {
    show(await app.callServerTool({ name: "refresh_weather", arguments: { city: current.city } }));
  }
};

// Listen before connecting, so no result sent during the handshake is missed.
app.addEventListener("toolresult", (result) => show(result));
await app.connect();
```

`npx vite build` writes `src/main/resources/ui/weather.html`. Commit it, so the server's build
needs no Node. To rebuild it from Maven, add a profile that runs `frontend-maven-plugin` with a
pinned Node, off by default so no other build needs Node:

```xml
<profile>
  <id>frontend</id>
  <build>
    <plugins>
      <plugin>
        <groupId>com.github.eirslett</groupId>
        <artifactId>frontend-maven-plugin</artifactId>
        <version>2.0.2</version>
        <configuration>
          <workingDirectory>src/main/frontend</workingDirectory>
          <installDirectory>${project.build.directory}/node</installDirectory>
        </configuration>
        <executions>
          <execution>
            <id>install-node</id>
            <goals><goal>install-node-and-npm</goal></goals>
            <configuration><nodeVersion>v26.15.1</nodeVersion></configuration>
          </execution>
          <execution>
            <id>npm-ci</id>
            <goals><goal>npm</goal></goals>
            <configuration><arguments>ci</arguments></configuration>
          </execution>
          <execution>
            <id>build-view</id>
            <goals><goal>npm</goal></goals>
            <configuration><arguments>run build</arguments></configuration>
          </execution>
        </executions>
      </plugin>
    </plugins>
  </build>
</profile>
```

with `"build": "vite build"` under `scripts` in `package.json`. Commit `package-lock.json`:
`npm ci` needs it.
`./mvnw -Pfrontend generate-resources` rebuilds the view (the plugin's goals run in that phase); a
CI job that runs it and then `git diff --exit-code` fails when the committed file is out of date,
as the everything example's workflow does. In a native image nothing more is needed: clew
registers a resource hint for each linked view's exact file.
