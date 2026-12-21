# clew MCP Apps design

Status: approved 2026-12-21 · Date: 2026-12-20 · Author: James Carman · Target: 0.2.0 (confirmed 2026-12-21) ·
Reviewed: builder check; Fable (2026-12-21)

## 1. Intent and why

MCP Apps (the `io.modelcontextprotocol/ui` extension, SEP-1865, `modelcontextprotocol/ext-apps`)
lets a tool's result render as an interactive HTML view inside the host: Claude, ChatGPT, VS Code
and Gemini render them today. The view is a small single-file web app whose backend is the server's
own tools.

James wants clew to support it at the **state of the art**: everything the spec lets a server do,
so people can build rich experiences on clew, with the common path shorter than any other
framework's. It goes in the engine, as tasks do, not in a bolt-on module: clew is self-contained,
and engine-native support lets clew do what a bolt-on cannot (hide app-only tools from clients
that cannot show them, tell a handler whether its client renders apps, check every link at
startup, version view URIs).

The main design (2026-12-17-clew-design.md §2) lists MCP Apps and A2UI as deferred roadmap items;
this design schedules MCP Apps for 0.2.0. A2UI waits (§9).

**Success:** a developer adds `@ClewApp` to a tool named `weather` and puts `weather.html` (built
however they like) under `src/main/resources/ui/`; an Apps host renders the view when the tool is
called. No resource method, no file path in an annotation, no configuration. The everything image
shows it off with a labyrinth view whose thread unwinds as a durable task runs.

## 2. Goals, non-goals, anti-goals

**Goals**
- Everything the stable spec (2026-01-26) gives a server: tool `_meta.ui` (`resourceUri`,
  `visibility`); `ui://` resources of MIME `text/html;profile=mcp-app` with `_meta.ui` (`csp` with
  its four domain lists, `permissions`, `domain`, `prefersBorder`) on both the `resources/list`
  entry and the `resources/read` content item.
- Zero-ceremony views found from the tools that link them; a resource method for generated or
  secured views.
- A tool result shape that gives the view its data without putting that data in the model's
  context.
- App-only tools and views left out of the listings of clients that cannot show apps, with a
  switch for hosts that do not declare the extension.
- Handlers can tell whether the client renders apps, to give the text fallback the spec asks for.
- Every link and view checked at startup, with clew's usual messages.
- View URIs that change when the view changes, so host caches never serve a stale bundle.
- Works in a native image. A fast development loop. A showcase and a guide.

**Non-goals (0.2.0)**
- Any JavaScript: the ext-apps SDK, the iframe, the `postMessage` bridge, the sandbox proxy all
  belong to the host and the view. clew serves bytes and metadata.
- Building the view. Users build it (Vite single-file, or by hand); clew documents a recipe.
- Draft-only spec features: display modes, tool `entrypoints`, view state, downloads. The view
  metadata record grows when they become stable.
- Per-host `domain` values (§5.4).
- A2UI (`org.a2ui/ui`). See §9.

**Anti-goals** (would make this a failure even if it works)
- A second registration system: a view is a resource and a linked tool is a tool, through the same
  scanner, registry, security, observability and audit as every other handler.
- Server-side locations derived from client input (a `ui://{path}` catch-all), or views appearing
  because a dependency happens to ship an HTML file: no path-traversal or surprise surface.
- Silent failure: a link to a missing view, or a view that is not HTML, must not boot.
- A feature an agent cannot discover: every choice is visible in `tools/list`, `resources/list`
  and `server/discover`.

## 3. Constraints

- `clew-engine` stays Spring-free. Loading files, properties and native hints live in
  `clew-spring-boot-autoconfigure`; the engine receives views as data.
- The model already carries what is needed: `Tool`, `Resource`, `TextResourceContents` and
  `BlobResourceContents` have `_meta`; `ReadResourceResult` has `ttlMs` and `cacheScope`;
  `ServerCapabilities` has `extensions`. Today clew always writes `_meta` as null.
- Per-request client capabilities arrive in `params._meta` (`RequestMeta.clientCapabilities()`);
  `TasksExtension.declared` is the precedent. `TaskRunner` keeps the creating request's
  capabilities, so a capability check inside a task survives takeover.
- `tools/list` and the other lists are prebuilt at startup and filtered per request by
  `VisibleList`, which filters by identity only today. Results are `CacheScope.PRIVATE`, `ttlMs 0`.
- A returned record becomes `structuredContent` plus the same JSON as text (`ToolResultMapper`).
- Annotation `${...}` placeholders resolve in titles and descriptions only; this design keeps it so.
- No pagination exists; lists are whole.
- Spec facts this design relies on, from the stable spec unless marked:
  - "URI MUST start with `ui://` scheme"; "`mimeType` MUST be `text/html;profile=mcp-app`";
    "Content MUST be valid HTML5 document"; "Resource MUST exist on the server".
  - Negotiation follows the core 2026-07-28 Extensions framework, which lists MCP Apps as a stable
    official extension (modelcontextprotocol.io/extensions). Clients "advertise extension support in
    `_meta["io.modelcontextprotocol/clientCapabilities"]` within each request", the overview's own
    example being `extensions["io.modelcontextprotocol/ui"] = {"mimeTypes":
    ["text/html;profile=mcp-app"]}`; servers advertise extensions in the `server/discover` result
    under `capabilities.extensions` (basic/versioning). The Apps repo's own spec text still says
    "in the initialize request" (written for pre-2026 versions); the core framework supersedes it.
    Whether real hosts send the extension on every request, `tools/list` included, is checked by
    spike S0. The Apps spec defines no settings for the server's entry.
  - `visibility` "defaults to `["model", "app"]` if omitted". Hosts enforce it: they MUST NOT list
    tools without `model` to the model, and MUST reject app calls to tools without `app`.
  - "Servers SHOULD check client capabilities before registering UI-enabled tools"; "Servers MAY
    register different tool variants based on host capabilities".
  - "Servers SHOULD provide text-only fallback behavior for all UI-enabled tools"; "Tools MUST
    return meaningful content array even when UI is available"; `content` is "Text representation
    for model context", `structuredContent` is "not added to model context".
  - "Servers MAY omit UI-only resources from `resources/list`". "Host MAY prefetch and cache UI
    resource content".
  - `domain`: "Servers MUST consult host-specific documentation for the expected domain format".
  - Draft: with `_meta.ui` on both the listing and the content item, the content item wins.
    (2026-12-21: clew implements the stable spec only; the stable basis is that hosts build the
    CSP from the `resources/read` contents, stable `apps.mdx` ~L1729, so the read item is what a
    host enforces. See §5.3.)
  - The deprecated flat key `_meta["ui/resourceUri"]` "will be removed before GA": never written.
  - Several tools may share one view (the spec's example: `get_weather` and the app-only
    `refresh_dashboard` both use `ui://weather-server/dashboard-template`).

## 4. Approaches considered

- **A. In the engine, as tasks are** (chosen by James, 2026-12-20). Vocabulary in `clew-api`;
  negotiation, filtering, validation, versioning and `_meta` in the engine; Spring-specific loading
  in autoconfigure. Cost: no "leave the module out" switch; an app with no views emits nothing
  extra, so it costs nothing.
- **B. A separate `clew-apps` module, as mocapi did.** Smaller engine, but it needs extension seams
  that exist for one feature, and cannot filter listings, answer `supportsApps` or version URIs
  without them. Rejected: a bolt-on, against clew's self-contained design.
- **C. A general "UI representation" abstraction covering MCP Apps and A2UI.** Rejected for now:
  one real example is too few to abstract from, and A2UI's shape differs. Names stay MCP Apps
  specific (`@ClewApp`) so A2UI can arrive beside them.

Prior art: mocapi's `mocapi-apps` (read, not copied). Its best idea, serving a view with no
resource method, becomes clew's convention (§5.2). Its `_meta.ui.sandbox` came from the draft era
and is not in the stable spec; clew does not write it.

## 5. Design

### 5.1 Linking a tool: `@ClewApp`

A new annotation in `clew-api`, on a `@ClewTool` method or on the bean's class:

```java
@ClewTool(description = "The weather where you are")
@ClewApp                                        // view ui://weather, file ui/weather.html
Forecast weather(String city) { ... }

@ClewApp("ui://labyrinth/map")                  // every tool of this bean links the map
class LabyrinthTools {
  @ClewTool Room describeRoom(String room) { ... }
  @ClewTool MapView showMap() { ... }

  @ClewTool @ClewApp(value = "ui://labyrinth/map", visibility = AppVisibility.APP)
  Room enterRoom(String room) { ... }           // the view calls it; the model never sees it
}
```

- `value`: the view's `ui://` URI. Default empty, meaning `ui://<tool name>`, the shortest path for
  one view per tool. On a class, a value is required, and a method's own `@ClewApp` wins over it.
- `visibility`: `AppVisibility[]` (`MODEL`, `APP`), default both; empty fails startup. Written to
  `_meta.ui.visibility` only when not the default.
- The engine writes `_meta.ui = {resourceUri, visibility?}` on the tool; `resourceUri` is the
  view's versioned URI when versioning is on (§5.6).
- An app-only helper that several views call links to any one of them: the host uses `resourceUri`
  only to render that tool's own results, which an app-only helper's never are. (A view-less
  `@ClewApp` was considered and dropped: one more rule for no visible gain.)
- A separate annotation rather than an attribute of `@ClewTool`, so `@ClewTool` stays small and an
  A2UI annotation can sit beside it. With `@ClewTask`, see §7.1's spike S1 before relying on it.

### 5.2 Declaring a view

A **view** is a registered resource whose URI starts with `ui://`. Both ways end in the same
`ResourceRegistry`.

**By convention (the common case).** For each URI some `@ClewApp` links to and no method view
declares, autoconfigure loads exactly `classpath:ui/<path>.html`, where `<path>` is the URI after
`ui://` (`ui://labyrinth/map` is `ui/labyrinth/map.html`), the way prompt templates are loaded by
exact path. Nothing is scanned: a file no tool links to is not a view, and a dependency's HTML never
becomes one. A missing file fails startup naming the expected path. The view's name is its path;
title and description come from configuration (§5.4) or are absent. The content is the file, read
as UTF-8, served as `text` with MIME `text/html;profile=mcp-app`. A convention view is open to
every caller (the guide says so, and that a secured view under a visible tool fails only in the
host).

**By method (generated, secured or unlinked views).** Any `@ClewResource` whose `uri` starts with
`ui://` is a view. Its `mimeType` defaults to `text/html;profile=mcp-app`; any other fails startup.
It returns what a resource returns today; the engine forces each returned content item's `uri` and
`mimeType` to the view's (the MIME MUST is on the content item). Method security, observability
and audit apply as to any resource. A `ui://` `@ClewResourceTemplate` fails startup.

URI paths are limited to lowercase `[a-z0-9._-]` segments separated by `/` (the authority is
case-insensitive, and the path is a file path for convention views).

### 5.3 What the engine writes

- **Tool:** `_meta.ui` as in §5.1, for every client (a deviation from "Servers MAY register
  different tool variants": it keeps one prebuilt list, and `_meta.ui` is ignored by clients that
  do not know it).
- **View listing** and **view content items**: the same `_meta.ui` from the view's metadata (§5.4),
  unset fields omitted. A method's content item that already carries `_meta.ui` keeps it whole: it
  replaces the configured metadata for that item, no merging (the draft's content-item-wins rule).
  (2026-12-21: re-cited to the stable spec, which builds the host's CSP from `_meta.ui` on the
  `resources/read` contents, stable `apps.mdx` ~L1729; the draft rule is no longer the basis.)
- **`server/discover`:** `extensions["io.modelcontextprotocol/ui"] = {"mimeTypes":
  ["text/html;profile=mcp-app"]}` under `capabilities.extensions` when a view is registered, as the
  core framework asks. The Apps spec defines no settings for the server's entry; mirroring the
  client's `mimeTypes` is clew's call, harmless to clients that ignore it.
- **Read results of convention views:** prebuilt once (the result node, as the lists are), with
  `cacheScope PUBLIC` and `ttlMs` from `clew.apps.ttl` (default 1 hour; 0 when reloading).

### 5.4 View metadata

Public API in `clew-model`: `AppViewMeta(csp, permissions, domain, prefersBorder)`, `csp` being
`(connectDomains, resourceDomains, frameDomains, baseUriDomains)`, `permissions` a set of
`camera`, `microphone`, `geolocation`, `clipboardWrite` (each written as `{}`), plus
`withUi(AppViewMeta)` on `TextResourceContents` and `BlobResourceContents` so a method view sets it
with types. It grows when draft fields become stable.

Where it comes from, most specific first:
1. **Per view, from configuration**, keyed by the view's path:
   `clew.apps.views.[labyrinth/map].csp.connect-domains`, `.permissions`, `.prefers-border`,
   `.domain`, `.title`, `.description`. (YAML needs the bracketed key; environment variables cannot
   express it, so per-environment values use `${...}` inside the property value, which Spring
   resolves. The guide shows both.)
2. **Server-wide defaults:** `clew.apps.defaults.*`, same fields but title and description. A
   per-view value replaces the default for that field; lists are not merged.
3. **Nothing:** the field is omitted, and the host applies the spec's restrictive defaults.

Configuration rather than annotation attributes, because CSP domains differ between environments
and properties already handle that. Keys naming no view, and unknown permission names, fail startup.

`domain` is host-specific (a hash for Claude, a URL-derived name for OpenAI), so one static value
serves one host. clew does not expose the client's identity to choose per host; the guide states
the limit.

### 5.5 Clients that cannot show apps

A client "supports apps" when its request's client capabilities declare
`extensions["io.modelcontextprotocol/ui"]` as an object whose `mimeTypes` contains
`text/html;profile=mcp-app`. An `AppsExtension` class beside `TasksExtension` holds the ID and the
check.

`clew.apps.listing` decides the listings: `filtered` leaves app-only tools (`visibility` without
`MODEL`) out of `tools/list`, and views out of `resources/list`, for a client that does not support
apps; `all` lists everything to everyone. **The default is set by spike S0**: `filtered` only if
both target hosts declare the extension on their `tools/list` requests. *(Note 2026-12-21: S0 set
`all`; basic-host declares no extension. See 2026-12-21-clew-mcp-apps-spikes.md.)* A host that hid nothing
from itself must not be denied its own view's tools: if clew hid an app-only tool from such a host,
the host would reject the view's calls to it.

In either mode:
- `tools/call` of an app-only tool is never refused on capabilities (a host may forward a view's
  call without the extension); method security applies to every call as today.
- `resources/read` of a view always works.

Handlers ask with `ClewContext.supportsApps()` (it works inside tasks, from the creating request's
capabilities), to tailor `content` for text-only clients, the spec's SHOULD.

### 5.6 Versioned view URIs

Hosts may prefetch and cache a view by its URI, so a new bundle under the same URI can be stale.
With `clew.apps.versioned-uris=true`, the engine registers each view under its URI plus a content
hash (`ui://labyrinth/map?v=3f2a9c1e`, exact form the builder's call) and writes that URI in every
linked tool's `_meta.ui.resourceUri`. `@ClewApp` and configuration keep naming the plain URI. Only
an in-engine design can do this. **Default set by spike S0** from how the two hosts cache. Off while
reloading (§6.2). *(Note 2026-12-21: S0 set `false`; basic-host re-read the view. The form is
`?v=<12 hex>`. See 2026-12-21-clew-mcp-apps-spikes.md.)*

### 5.7 Tool results for views

The spec wants the view's data in `structuredContent` (not in the model's context) and a short
text in `content` (for the model). Today a returned record puts its JSON in both. A small typed
return in `clew-api`, `ToolResult<T>` (name the builder's call):

```java
@ClewTool @ClewApp("ui://labyrinth/map")
ToolResult<MapView> showMap() {
  return ToolResult.of(labyrinth.view()).withText("The labyrinth has eight rooms.");
}
```

`T` becomes `structuredContent` and the output schema, as a returned record does now; `withText`
replaces the JSON text in `content`; an optional `withMeta(...)` adds view-only `_meta`. Useful
beyond apps, and the fallback pattern in the guide rests on it.

### 5.8 Startup checks

All `IllegalStateException`, in the house style (subject, problem, fix):
- `@ClewApp` on a method without `@ClewTool`; a class-level `@ClewApp` without a value; a URI not
  starting with `ui://` or with a path outside `[a-z0-9._-]` segments; an empty `visibility`.
- A linked URI with neither a method view nor the file `ui/<path>.html` (name the expected path).
- A method view with a non-app `mimeType`; a `ui://` resource template.
- A convention file that is empty or not valid UTF-8. A file without `<!doctype html>` logs a
  WARN (the spec's HTML5 MUST, checked loosely).
- `clew.apps.views.*` naming no view; an unknown permission name.

### 5.9 The startup banner

The banner gains a row for views (`apps 2  labyrinth/map, weather`), like its other registry rows.

## 6. Spring, files and native

### 6.1 Loading convention views

Autoconfigure collects every linked URI after the scan, subtracts method views, loads each file by
exact path with the application's class loader, and hands the engine the URI, name, metadata and
content. Read once at startup by default.

### 6.2 The development loop

`clew.apps.reload=true` re-reads the file on every `resources/read`, uses `ttlMs 0`, and turns
versioning off, so rebuilding the view (Vite writing straight into `target/classes/ui/`) and
reopening it in the host shows the change with no restart. The guide recommends it in a `dev`
profile only and warns that hosts cache views too.

### 6.3 Native images

Native is in scope: since 0.1.0 every feature ships native-ready, and the native acceptance legs
are part of the gate.

- The AOT processor registers a resource hint for each linked view's exact path, as it already does
  for `@ClewTool(inputSchema = ...)`. No blanket pattern and no view index: views come from the
  annotations, not a scan.
- `AppViewMeta` and its nested records get binding hints (`clew-model` is already scanned).
- The native acceptance `everything` leg reads a view and checks its `_meta.ui`.

## 7. Showcase and docs

### 7.1 The everything image

A labyrinth view `ui/labyrinth/map.html`, **committed** under `src/main/resources/ui/labyrinth/`. A
`frontend` Maven profile (off by default) rebuilds it from `src/main/frontend` (Vite with
`vite-plugin-singlefile`, the ext-apps SDK, plain TypeScript or a light framework) with
`frontend-maven-plugin` and a pinned Node version. The default reactor and every workflow (CI,
mutation, conformance, benchmarks, Sonar, native, images) need no Node and no new cache. The
Examples workflow runs the profile and fails when the rebuilt file differs from the committed one.
Sonar excludes the committed bundle.

What it shows:
- `describe_room` and `show_map` render the maze with the room highlighted (one view, two tools,
  class-level `@ClewApp`), using `ToolResult` so the model gets a sentence, not the maze.
- Clicking a room calls the app-only `enter_room`, absent from CLI clients' listings (in `filtered`
  mode).
- `walk_the_labyrinth`, the durable task, draws the thread unwinding corridor by corridor; when a
  node is killed mid-walk, the thread picks up where it stopped on another node.

**Spikes, before the build (design gates):**
- **S0, hosts.** Against the ext-apps `basic-host` and Claude, record: whether each declares
  `io.modelcontextprotocol/ui` on every request (`tools/list`, the `tools/call` and
  `resources/read` it forwards for a view); whether it renders a view from a 2026-07-28 server; and
  how it caches views. S0 sets the defaults of `clew.apps.listing` (§5.5) and
  `clew.apps.versioned-uris` (§5.6). These two hosts are the acceptance targets for "renders the
  view". Stock `basic-host` cannot reach a server that speaks only 2026-07-28 (ext-apps #857, still
  open as of 2026-12-21); run it with the fix from PR #858 applied locally, or from a release that
  includes it, and use Claude alone if neither works. The pinned `basic-host` commit is recorded
  with S0's results.
- **S1, tasks.** The stable Apps spec predates 2026-07-28's tasks extension. Record what each host
  gives the view for a task-augmented call (the task ID, the input only, nothing until the end), and
  whether it forwards the tasks extension on a view's calls (`ToolHandlers.call` decides task or not
  from it, so a dropped extension means a synchronous run, or -32021 for `required` task tools).
  Outcomes: if the view learns the task ID, it polls an app-only `thread_position(task)` tool that
  reads the task's status under the task's access rule; if not, the walk tool returns a walk ID in a
  normal result and starts the task, or the animation replays the finished journal (James picks).
  Until S1 says otherwise, the guide advises against `required` task tools called by a view.

*(Note 2026-12-21: S0 and S1 ran against basic-host only; Claude could not connect (legacy
`initialize`). The walk view and `enter_room` were dropped; the shipped showcase is `show_map`,
`describe_room` and the app-only `unwind_thread`. See 2026-12-21-clew-mcp-apps-spikes.md.)*

The text fallback (`supportsApps()` false) keeps today's behaviour for Claude Code and the other
CLI clients, and the existing ITs.

### 7.2 Docs

- A **Guides → Apps** page: the convention, `@ClewApp` (bare, named, class-level), visibility,
  `ToolResult`, metadata by configuration (including `${...}` per environment and the `domain`
  limit), listing modes, versioned URIs, the dev loop, convention views being open to every caller,
  and the Vite single-file + `frontend-maven-plugin` recipe.
- try-clew: the labyrinth view, with the hosts that render it.
- Reference: the `clew.apps.*` properties; the banner row.
- CHANGELOG `[Unreleased] ### Added`.

## 8. Testing

- Engine unit tests: `_meta.ui` for tools (bare, named, class-level, visibility) and views; listing
  and content metadata, and a method's own `_meta.ui` replacing it; forced `uri` and `mimeType` on
  returned items; capability detection (`mimeTypes` present, missing, wrong type, not an object);
  both listing modes for clients with and without the extension, combined with method-security
  hiding; `tools/call` of an app-only tool never refused on capabilities; versioned URIs (hash
  changes with content, tools and registry agree, off while reloading); `ttlMs` and `cacheScope`;
  `supportsApps()` inside a task after takeover; `ToolResult` mapping and its output schema;
  `server/discover` with and without views.
- Autoconfigure tests: exact-path loading and URI derivation (nested, bare `@ClewApp`); every §5.8
  failure message; properties binding, precedence and `${...}`; `reload=true`.
- Native: the per-path hints (`ClewHandlerAotProcessor` tests) and the native leg.
- everything ITs: a client declaring the extension sees app-only tools and views; in `filtered`
  mode one that does not sees neither, and the linked tools still return text.
- No conformance coverage: the MCP conformance suite does not test Apps.

## 9. Later

- **A2UI** (`org.a2ui/ui`, its v1.0 MCP extension targets 2026-07-28): when a mainstream host renders
  it natively, or users ask. A sibling annotation and extension class; a tool may carry both keys,
  and a host shows one, preferring A2UI. Two of Google's three A2UI + MCP Apps patterns need nothing
  beyond this design.
- Draft-spec features as they become stable: display modes, `entrypoints`, view state.
- Lists now vary by capability as well as identity. They stay correct while list `ttlMs` is 0; if
  clew ever gives lists a TTL, `PRIVATE` (per authorization context) is not enough and the cache
  scope needs rethinking.

## 10. Left to the builder

- `AppViewMeta`'s exact record shape; the `ToolResult` name.
- The exact form of a versioned URI.
- Whether `visibility` is always written or only when not the default.
- The view frontend's framework and its look.
- Internal names (`AppsExtension` and the like), beyond the public names fixed here: `@ClewApp`,
  `AppVisibility`, `ClewContext.supportsApps()`, `ToolResult`, `AppViewMeta`, the `clew.apps.*`
  properties (`views`, `defaults`, `listing`, `versioned-uris`, `ttl`, `reload`) and the `ui/`
  folder.
