# clew MCP Apps Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A tool annotated `@ClewApp` renders as an MCP Apps view (`io.modelcontextprotocol/ui`) in hosts that support it, served from `src/main/resources/ui/<path>.html` with no other ceremony.

**Architecture:** Vocabulary in `clew-api` (`@ClewApp`, `AppVisibility`, `ToolResult<T>`) and `clew-model` (`AppViewMeta`, `AppPermission`). The engine writes `_meta.ui`, filters listings by client capability, serves static resources, forces view content items, and adds the discover entry; it receives views as data. Autoconfigure loads convention views by exact path, binds `clew.apps.*`, versions URIs, and registers native hints.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Jackson 3 (`tools.jackson`), JUnit 5 + AssertJ + Awaitility, GraalVM native; the showcase view uses Vite + `vite-plugin-singlefile` + `@modelcontextprotocol/ext-apps` through `frontend-maven-plugin`.

**Spec:** `docs/superpowers/specs/2026-12-20-clew-mcp-apps-design.md` (read it before Task 1; section numbers below are its own). Companion: `docs/superpowers/specs/2026-12-21-clew-mcp-apps-walkthrough.md` (the user's view of the feature; the guide in Task 11 follows it).

## Global Constraints

- Extension ID `io.modelcontextprotocol/ui`; view MIME `text/html;profile=mcp-app`; views are URIs starting `ui://`.
- The path after `ui://` matches `[a-z0-9._-]+(/[a-z0-9._-]+)*`, with no segment `.` or `..`.
- Never write the deprecated flat key `_meta["ui/resourceUri"]`, nor `_meta.ui.sandbox`.
- `visibility` defaults to `["model","app"]`; written to the tool's `_meta.ui.visibility` only when it is not the default.
- `clew-engine` stays Spring-free: no Spring import in `clew-engine`, `clew-api` or `clew-model`.
- Startup failures are `IllegalStateException` in the house style: subject, problem, fix.
- No star imports; no warning suppression of any kind (no `@SuppressWarnings`, no NOSONAR); no fully qualified names in code.
- Tests: JUnit 5, `@Nested` classes, snake_case method names, AssertJ, no mocking libraries, Awaitility instead of sleeps.
- Never catch `Error` or `Throwable`.
- Jackson 3 (`tools.jackson.*`). The wire mapper writes MCP structures; user values (`ToolResult` values, `withMeta` maps) go through the binding mapper (`UserValues`), as today.
- CHANGELOG lines ≤100 characters, present tense, under `[Unreleased] ### Added`.
- `~/.m2` holds main's clew only: never `install` from the branch. Build sibling changes with `-am`.
- Ports: never 8081 or 8091; ITs and manual runs use 8093–8095.
- Commits: `git commit --only <paths>`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Iterate with targeted tests: `./mvnw -q -pl <module> -am test -Dtest=<Class> -Dsurefire.failIfNoSpecifiedTests=false`; run the module with `-Pci` once per task; the full reactor only at the gate.

## Rulings made while planning

Each is a decision the spec left open or a consequence it did not state; James may overturn any.

1. **Spike defaults are provisional.** S0 needs a running clew that serves views, so it runs in Task 10, after the build. Until then `clew.apps.listing` defaults to `all` and `clew.apps.versioned-uris` to `false`, the two values that can break no host. Task 10 sets the final defaults.
2. **Method views are never versioned.** Their content is produced per request, so no hash exists at startup. Versioning applies to convention views only.
3. **Versioned URI form:** `ui://<path>?v=<12 lowercase hex>`, the first 12 hex digits of the SHA-256 of the file's bytes. Only the versioned URI is registered; the plain one is not readable while versioning is on.
4. **A `UI://` scheme in any case is a view.** A URI whose scheme equals `ui` ignoring case must be written `ui://` and pass the path rule, so no casing slips past the checks.
5. **A class-level `@ClewApp` on a bean with no `@ClewTool` method fails startup**, like `@ClewTask` without `@ClewTool`.
6. **The static-content resource kind is introduced here** (`StaticResource`), the kind the Skills design shares. Apps adds only what Apps needs; Skills adds an unlisted flag later.
7. **Showcase split:** `describe_room`, `show_map` and the new app-only `enter_room` move to a new bean `LabyrinthMapTools` carrying the class-level `@ClewApp("ui://labyrinth/map")`, so `measure_thread` and `pull_the_thread` stay unlinked in `LabyrinthTools`. `show_map` returns `ToolResult<MapView>`; ITs that asserted its image change with it.
8. **Permissions bind as an enum** (`AppPermission`) through Spring's lenient enum binding (`clipboard-write` and `clipboardWrite` both bind); an unknown name fails startup with Spring's binding message, which names the property and value.
9. **`clew.apps.defaults` has no title or description**: a separate `Defaults` record, so setting them there cannot bind.

## Review Focus

1. A bare `@ClewApp` on a tool whose name is not a valid view path (uppercase, `/`, spaces: `@ClewTool(name = "Get Weather")`) should fail at startup telling the user to give `@ClewApp` a value, not produce `ui://Get Weather`. Test in Task 2.
2. A declared view path with `..` or `.` segments, or an encoded form (`ui://a/%2e%2e/b`), must fail startup and never reach the class loader. Test in Task 2.
3. A client whose `_meta` carries the extension with `mimeTypes` as a string, an empty array, or `null`, or the extension as `true`, counts as not supporting apps, and the request still succeeds. Test in Task 2.
4. Two tools linking one view with different `visibility` must each get their own `_meta.ui.visibility`; the view is loaded and registered once. Test in Task 3.
5. A convention file saved with a UTF-8 BOM, or CRLF line endings, is served unchanged and accepted (the BOM is valid UTF-8); a Latin-1 file with bytes invalid in UTF-8 fails with the path named. Test in Task 7.

---

## File Structure

**clew-api** (`clew-api/src/main/java/org/jwcarman/clew/api/`)
- Create `ClewApp.java`: the annotation (method or type; `value`, `visibility`).
- Create `AppVisibility.java`: `MODEL("model")`, `APP("app")`, `wireName()`.
- Create `ToolResult.java`: the typed tool return.
- Modify `ClewContext.java`: add `boolean supportsApps()`.

**clew-model** (`clew-model/src/main/java/org/jwcarman/clew/model/`)
- Create `apps/AppViewMeta.java`, `apps/AppPermission.java`, `apps/package-info.java`.
- Modify `resource/TextResourceContents.java`, `resource/BlobResourceContents.java`: `withUi(AppViewMeta)`.

**clew-engine** (`clew-engine/src/main/java/org/jwcarman/clew/engine/`)
- Create `apps/AppsExtension.java`: ID, MIME, `supports(ObjectNode)`.
- Create `apps/AppLink.java`: a tool's link (URI and visibility), derivation and validation.
- Create `apps/ViewUris.java`: the `ui://` rule shared by links, method views and templates.
- Create `apps/AppListing.java`: `FILTERED`, `ALL`.
- Create `apps/AppViews.java`: the startup view table the handlers read (listing mode, served URIs, view metadata).
- Create `apps/package-info.java`.
- Create `resource/StaticResource.java`: a resource with no handler method.
- Modify `tool/ToolSignature.java` (gains `AppLink app`), `tool/ToolHandlers.java` (`_meta.ui`, filtered listing, `Options.apps`), `tool/ToolResultMapper.java` and `tool/ToolSchemaGenerator.java` (`ToolResult`).
- Modify `handler/VisibleList.java` (entries with an apps-only flag and open entries).
- Modify `resource/ResourceRegistry.java`, `resource/ResourceHandlers.java`, `resource/ResourceSignature.java`, `resource/ResourceTemplateSignature.java`.
- Modify `discover/DiscoverHandler.java` (`capabilitiesFor` takes an extensions map).
- Modify `handler/internal/HandlerContext.java`, `replay/Round.java` (`supportsApps`).

**clew-spring-boot-autoconfigure** (`.../autoconfigure/`)
- Modify `ClewProperties.java`: `Apps` record.
- Create `apps/ConventionViews.java`: loads files and builds `StaticResource`s and `AppViews`.
- Create `apps/package-info.java`.
- Modify `ClewHandlerScanner.java`, `ClewEngineAutoConfiguration.java`, `ClewStartupBanner.java`, `ClewHandlerAotProcessor.java`.

**examples/everything**: `LabyrinthMapTools.java` (new), `LabyrinthTools.java`, `ExpeditionTools.java`, `src/main/frontend/**`, `src/main/resources/ui/labyrinth/map.html`, poms, ITs. **CI**: `.github/workflows/examples.yml`. **Docs**: `docs/guides/apps.md`, `mkdocs.yml`, `docs/configuration.md`, `docs/try-clew.md`, `CHANGELOG.md`, `native-acceptance.sh` (everything leg).

---

### Task 1: The vocabulary

**Files:**
- Create: `clew-api/src/main/java/org/jwcarman/clew/api/ClewApp.java`, `AppVisibility.java`
- Create: `clew-model/src/main/java/org/jwcarman/clew/model/apps/AppViewMeta.java`, `AppPermission.java`, `package-info.java`
- Modify: `clew-model/.../resource/TextResourceContents.java`, `BlobResourceContents.java`
- Test: `clew-model/src/test/java/org/jwcarman/clew/model/apps/AppViewMetaTest.java`, `clew-api/src/test/java/org/jwcarman/clew/api/AppVisibilityTest.java`

**Interfaces:**
- Produces:
  - `@interface ClewApp { String value() default ""; AppVisibility[] visibility() default {AppVisibility.MODEL, AppVisibility.APP}; }`, `@Target({METHOD, TYPE})`, `@Retention(RUNTIME)`, `@Documented`. Javadoc states the §5.1 rules.
  - `enum AppVisibility { MODEL, APP; String wireName(); }` (`"model"`, `"app"`).
  - `@JsonInclude(NON_NULL) record AppViewMeta(Csp csp, Set<AppPermission> permissions, String domain, Boolean prefersBorder)` with `static AppViewMeta empty()`, `boolean isEmpty()`.
  - `@JsonInclude(NON_EMPTY) record AppViewMeta.Csp(List<String> connectDomains, List<String> resourceDomains, List<String> frameDomains, List<String> baseUriDomains)`.
  - `enum AppPermission { CAMERA, MICROPHONE, GEOLOCATION, CLIPBOARD_WRITE; String wireName(); }` (`camera`, `microphone`, `geolocation`, `clipboardWrite`).
  - `TextResourceContents withUi(AppViewMeta ui)` and the same on `BlobResourceContents`: a copy whose `_meta` is the existing `_meta` (if any) plus key `"ui"` set to `ui`; other keys kept.

- [ ] **Step 1: Write the failing tests**

```java
@Nested class Serialization {
  @Test void writes_every_field_in_spec_names() {
    var meta = new AppViewMeta(
        new AppViewMeta.Csp(List.of("https://api.example.com"), List.of("https://cdn.example.com"), List.of(), null),
        Set.of(AppPermission.CLIPBOARD_WRITE), "abc.claudemcpcontent.com", true);
    assertThat(wire.writeValueAsString(meta)).isEqualTo(
        "{\"csp\":{\"connectDomains\":[\"https://api.example.com\"],\"resourceDomains\":[\"https://cdn.example.com\"]},"
        + "\"permissions\":{\"clipboardWrite\":{}},\"domain\":\"abc.claudemcpcontent.com\",\"prefersBorder\":true}");
  }
  @Test void omits_unset_fields() {
    assertThat(wire.writeValueAsString(AppViewMeta.empty())).isEqualTo("{}");
  }
  @Test void with_ui_keeps_existing_meta_keys() {
    var item = TextResourceContents.of("ui://a", "<!doctype html>").withMeta(Map.of("k", "v"))
        .withUi(new AppViewMeta(null, null, null, true));
    assertThat(wire.valueToTree(item).get("_meta").toString())
        .isEqualTo("{\"k\":\"v\",\"ui\":{\"prefersBorder\":true}}");
  }
}
```

`wire` is a plain `JsonMapper.builder().build()`. Add the matching `BlobResourceContents` test and `AppVisibilityTest.wire_names_are_lowercase_spec_names`. Permissions serialize in enum declaration order.

- [ ] **Step 2: Run them to verify they fail**

Run: `./mvnw -q -pl clew-model,clew-api -am test -Dtest='AppViewMetaTest,AppVisibilityTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: compilation failure (types missing).

- [ ] **Step 3: Implement the types above.** Permissions serialize as an object with one empty-object member per permission (`@JsonValue` on a derived map, or a serializer in the record's own file; no Spring).

- [ ] **Step 4: Run the tests**, expect PASS, then `./mvnw -q -pl clew-model,clew-api -am -Pci verify`.

- [ ] **Step 5: Commit** `feat(apps): @ClewApp, AppVisibility and AppViewMeta`.

---

### Task 2: Links, the URI rule and capability detection

**Files:**
- Create: `clew-engine/src/main/java/org/jwcarman/clew/engine/apps/AppsExtension.java`, `AppLink.java`, `ViewUris.java`, `package-info.java`
- Modify: `clew-engine/.../tool/ToolSignature.java`
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/apps/AppsExtensionTest.java`, `AppLinkTest.java`, `ViewUrisTest.java`; extend `tool/ToolSignatureTest.java`

**Interfaces:**
- Consumes: `ClewApp`, `AppVisibility` (Task 1).
- Produces:
  - `AppsExtension.ID = "io.modelcontextprotocol/ui"`, `AppsExtension.MIME_TYPE = "text/html;profile=mcp-app"`, `static boolean supports(ObjectNode clientCapabilities)`: true only when `extensions[ID]` is an object whose `mimeTypes` is an array containing the string `MIME_TYPE`.
  - `ViewUris.isView(String uri)`: scheme equals `ui` ignoring case. `ViewUris.require(String subject, String uri)`: throws `IllegalStateException` unless `uri` is `ui://` + a path matching the Global Constraints rule. `ViewUris.path(String uri)`: the part after `ui://`.
  - `record AppLink(String uri, Set<AppVisibility> visibility)` with `boolean appOnly()` (no `MODEL`), `boolean defaultVisibility()`, and `static Optional<AppLink> of(Method method, Class<?> beanClass, String toolName, String subject)`: method-level `@ClewApp` wins; else the class-level one (`beanClass` is the user class); bare value means `"ui://" + toolName`.
  - `ToolSignature` gains a last component `AppLink app` (null when the tool is unlinked); `ToolSignature.of` fills it with `AppLink.of(...).orElse(null)`.

- [ ] **Step 1: Write the failing tests**

`AppsExtensionTest` (`@Nested Supports`): `declares_the_ui_mime_type` → true for `{"extensions":{"io.modelcontextprotocol/ui":{"mimeTypes":["text/html;profile=mcp-app"]}}}`; false for each of: no `extensions`; the extension `true`; `{}`; `mimeTypes` `"text/html;profile=mcp-app"` (a string); `[]`; `null`; `["text/html"]`; and `null` capabilities.

`ViewUrisTest`:
```java
@ParameterizedTest @ValueSource(strings = {"ui://weather", "ui://labyrinth/map", "ui://a.b-c_d/e1"})
void accepts(String uri) { assertThatCode(() -> ViewUris.require("Tool 'x'", uri)).doesNotThrowAnyException(); }

@ParameterizedTest @ValueSource(strings = {"UI://weather", "ui://Weather", "ui://", "ui:///a", "ui://a//b",
    "ui://a/", "ui://../a", "ui://a/./b", "ui://a/%2e%2e/b", "ui://a b", "ui://a?v=1", "https://a"})
void rejects(String uri) {
  assertThatThrownBy(() -> ViewUris.require("Tool 'x'", uri))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageStartingWith("Tool 'x': ")
      .hasMessageContaining("lowercase letters, digits, '.', '_' and '-'");
}
@Test void any_ui_scheme_casing_is_a_view() { assertThat(ViewUris.isView("Ui://x")).isTrue(); }
```

`AppLinkTest` (fixture beans in the test file): bare `@ClewApp` on tool `weather` → `ui://weather`, default visibility, `appOnly()` false; named value kept; class-level value applies to every method; method-level wins over class-level; `visibility = APP` → `appOnly()` true; `visibility = {}` fails with message containing `visibility is empty`; class-level `@ClewApp` without a value fails with `a class-level @ClewApp needs a value`; bare `@ClewApp` on a tool named `Get Weather` fails with message containing `give @ClewApp a value` (Review Focus 1); no annotation → empty.

`ToolSignatureTest`: `of(...)` on a bare-`@ClewApp` tool carries `AppLink("ui://weather", Set.of(MODEL, APP))`.

- [ ] **Step 2: Run to verify failure**

Run: `./mvnw -q -pl clew-engine -am test -Dtest='AppsExtensionTest,ViewUrisTest,AppLinkTest,ToolSignatureTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: compilation failure.

- [ ] **Step 3: Implement** the types above. `ViewUris.require` checks the literal prefix `ui://` first (so `UI://` fails), then the path with a regex; the message names the URI with control characters replaced, as `ToolSignature.requireHeaders` does. `AppLink.of` validates its URI through `ViewUris.require(subject, ...)`.

- [ ] **Step 4: Run the tests**, expect PASS; `./mvnw -q -pl clew-engine -am -Pci verify`.

- [ ] **Step 5: Commit** `feat(apps): tool links, view URI rule and capability detection`.

---

### Task 3: Tools: `_meta.ui` and the filtered listing

**Files:**
- Create: `clew-engine/.../apps/AppListing.java`, `apps/AppViews.java`
- Modify: `clew-engine/.../handler/VisibleList.java`, `tool/ToolHandlers.java`
- Modify callers of `VisibleList.handler` (prompts, completions, resources) and of `ToolHandlers.Options` (autoconfigure scanner, tests) for the new signatures
- Test: `handler/VisibleListTest.java`, `tool/ToolHandlersAppsTest.java` (new), `apps/AppViewsTest.java`

**Interfaces:**
- Consumes: `AppLink`, `AppsExtension.supports` (Task 2).
- Produces:
  - `enum AppListing { FILTERED, ALL }`.
  - `final class AppViews`: `static AppViews none()`; constructor `AppViews(AppListing listing, Map<String, String> servedUris, Map<String, AppViewMeta> meta)` where `servedUris` maps a plain view URI to the URI it is served under (itself unless versioned) and `meta` maps a plain view URI to its resolved metadata; methods `AppListing listing()`, `String servedUri(String plainUri)` (the plain URI when absent from the map), `Optional<AppViewMeta> meta(String plainUri)`, `boolean isEmpty()`.
  - `VisibleList.Entry(HandlerInvoker invoker, boolean appsOnly)` with `static Entry of(HandlerInvoker invoker)` and `static Entry open(boolean appsOnly)` (no invoker: every caller may see it); `VisibleList.handler(JsonNode prebuilt, String field, List<Entry> entries)`. An entry is visible when its invoker is null or permits the caller, and, if `appsOnly`, the request's client capabilities satisfy `AppsExtension.supports` (a null `ctx.meta()` counts as none). The fast path (return `prebuilt` as is) holds only when no entry is `appsOnly` and every invoker is null or visible to all.
  - `ToolHandlers.Options(Tasks tasks, boolean validateInput, AppViews apps)`.
  - Each linked tool's descriptor carries `_meta = {"ui": {"resourceUri": apps.servedUri(link.uri()), "visibility": [...]?}}`, `visibility` present only when not the default, in `MODEL`, `APP` order. Its list entry is `appsOnly` when `apps.listing() == FILTERED` and `link.appOnly()`.

- [ ] **Step 1: Write the failing tests** (`ToolHandlersAppsTest`, built like `ToolHandlersTest`)

```java
@Nested class Descriptors {
  @Test void a_linked_tool_carries_its_resource_uri() {
    assertThat(listTools(UI_CLIENT).at("/tools/0/_meta").toString())
        .isEqualTo("{\"ui\":{\"resourceUri\":\"ui://weather\"}}");
  }
  @Test void an_app_only_tool_states_its_visibility() {
    assertThat(toolNamed("enter_room", UI_CLIENT).at("/_meta/ui/visibility").toString()).isEqualTo("[\"app\"]");
  }
  @Test void the_served_uri_is_written_when_versioned() {
    // AppViews with servedUris {"ui://weather" -> "ui://weather?v=0123456789ab"}
    assertThat(toolNamed("weather", UI_CLIENT).at("/_meta/ui/resourceUri").asString()).isEqualTo("ui://weather?v=0123456789ab");
  }
  @Test void two_tools_sharing_a_view_keep_their_own_visibility() { ... } // Review Focus 4
  @Test void an_unlinked_tool_has_no_meta() { ... }
  @Test void never_writes_the_deprecated_flat_key_or_sandbox() {
    assertThat(listTools(UI_CLIENT).toString()).doesNotContain("ui/resourceUri").doesNotContain("sandbox");
  }
}
@Nested class Filtered {
  @Test void a_client_without_the_extension_does_not_see_app_only_tools() { ... }
  @Test void a_client_with_the_extension_sees_them() { ... }
  @Test void method_security_hiding_still_applies_to_apps_clients() { ... } // gate permits nobody → hidden for UI_CLIENT too
  @Test void calling_an_app_only_tool_without_the_extension_is_not_refused() {
    assertThat(callTool("enter_room", PLAIN_CLIENT).has("isError")).isFalse();
  }
}
@Nested class All {
  @Test void every_client_sees_app_only_tools() { ... }
}
```

`UI_CLIENT`/`PLAIN_CLIENT` are `RequestContext`s whose `RequestMeta.clientCapabilities()` do and do not declare the extension. Extend `VisibleListTest` for `Entry.open` and `appsOnly` (fast path kept when nothing is apps-only; a cursor is still refused).

- [ ] **Step 2: Run to verify failure** — `./mvnw -q -pl clew-engine -am test -Dtest='ToolHandlersAppsTest,VisibleListTest,AppViewsTest' -Dsurefire.failIfNoSpecifiedTests=false`; expect compilation failure.

- [ ] **Step 3: Implement.** Existing callers pass `VisibleList.Entry.of(invoker)`; scanner and tests pass `AppViews.none()` until Task 7 wires the real one.

- [ ] **Step 4: Run the tests** plus `ToolHandlersTest,VisibleListTest`; expect PASS; `./mvnw -q -pl clew-engine -am -Pci verify`.

- [ ] **Step 5: Commit** `feat(apps): _meta.ui on tools and capability-filtered tools/list`.

---

### Task 4: Views as resources

**Files:**
- Create: `clew-engine/.../resource/StaticResource.java`
- Modify: `resource/ResourceRegistry.java`, `resource/ResourceHandlers.java`, `resource/ResourceSignature.java`, `resource/ResourceTemplateSignature.java`
- Test: `resource/ResourceRegistryTest.java`, `resource/ResourceSignatureTest.java`, `resource/ResourceTemplateSignatureTest.java`, `resource/ResourceHandlersAppsTest.java` (new)

**Interfaces:**
- Consumes: `AppViews`, `AppListing`, `VisibleList.Entry` (Task 3); `ViewUris`, `AppsExtension` (Task 2); `withUi` (Task 1).
- Produces:
  - `record StaticResource(Resource descriptor, Supplier<ReadResourceResult> read, boolean reloads)`: `descriptor.uri()` is the served URI. When `reloads` is false the result is built once, at `registerWith`, into a shared node; otherwise `read` runs per request.
  - `ResourceRegistry.register(StaticResource)`; a URI taken by a resource of either kind fails with the existing duplicate message shape; `List<StaticResource> statics()`; `isEmpty()` counts statics; `resolve` tries statics first.
  - `ResourceHandlers` constructor gains `AppViews apps` as its last parameter.
  - `resources/list`: method resources, then statics, in registration order. A view entry (a static whose URI is a view, or a method resource whose URI is a view) carries `mimeType` `text/html;profile=mcp-app` and `_meta.ui` from `apps.meta(plainUri)` when present; its list entry is `appsOnly` when the listing is `FILTERED`.
  - `resources/read` of a static: the prebuilt node (or `read` per request), no handler, observed under target `resource '<uri>'`; open to every caller.
  - `resources/read` of a method view: each returned content item's `uri` and `mimeType` are forced to the view's; `_meta.ui` from `apps.meta(uri)` is added only to an item whose `_meta` has no `ui` key (an item's own `ui` is kept whole).
  - `ResourceSignature.of`: a view URI must pass `ViewUris.require`; its `mimeType` defaults to `AppsExtension.MIME_TYPE`; any other declared `mimeType` fails. `ResourceTemplateSignature.of`: a template whose scheme is `ui` (any case) fails with `a view cannot be a resource template; declare a @ClewResource per view`.

- [ ] **Step 1: Write the failing tests**

```java
// ResourceHandlersAppsTest
@Nested class StaticViews {
  @Test void read_returns_the_prebuilt_result() {
    // the StaticResource's supplier counts its calls; two reads, one call
    JsonNode result = read("ui://weather", PLAIN_CLIENT);
    assertThat(result.at("/contents/0/mimeType").asString()).isEqualTo("text/html;profile=mcp-app");
    read("ui://weather", PLAIN_CLIENT);
    assertThat(supplierCalls).hasValue(1);
  }
  @Test void a_reloading_view_reads_its_supplier_each_time() { ... } // counter supplier, two reads → 2
  @Test void an_unregistered_ui_uri_is_not_found() { ... }            // ui://other → -32602 "Resource not found"
  @Test void a_view_is_listed_with_its_ui_meta() { ... }
  @Test void filtered_hides_views_from_plain_clients_but_read_still_works() { ... }
}
@Nested class MethodViews {
  @Test void content_items_get_the_views_uri_and_mime_type() { ... } // method returns TextResourceContents.of("x", html)
  @Test void configured_meta_is_added_to_items_without_their_own() { ... }
  @Test void an_items_own_ui_meta_replaces_the_configured_one_whole() { ... }
  @Test void method_security_still_applies() { ... }
}
```

`ResourceSignatureTest`: `a_view_defaults_to_the_app_mime_type`; `a_view_with_another_mime_type_fails` (message names the method, the declared type and `text/html;profile=mcp-app`); `an_uppercase_view_path_fails`. `ResourceTemplateSignatureTest`: `a_ui_template_fails` for `ui://{path}` and `UI://x/{id}`. `ResourceRegistryTest`: `a_static_and_a_method_resource_cannot_share_a_uri`; `statics_resolve_before_templates`.

- [ ] **Step 2: Run to verify failure** — `-Dtest='ResourceHandlersAppsTest,ResourceSignatureTest,ResourceTemplateSignatureTest,ResourceRegistryTest'`; expect compilation failure.

- [ ] **Step 3: Implement** as specified. The forced-content step happens in `render`, after `ResourceResultMapper.map`, for views only.

- [ ] **Step 4: Run** those tests plus `ResourceHandlersTest,ResourceHandlersEdgesTest`; expect PASS; module `-Pci verify`.

- [ ] **Step 5: Commit** `feat(apps): views as static and method resources`.

---

### Task 5: Discovery and `supportsApps()`

**Files:**
- Modify: `clew-engine/.../discover/DiscoverHandler.java`, `handler/internal/HandlerContext.java`, `replay/Round.java`, `clew-api/.../ClewContext.java`
- Modify: every `ClewContext` implementation in tests (`HandlerMethodTest` and any other `implements ClewContext`)
- Test: `discover/DiscoverHandlerTest.java`, `handler/internal/HandlerContextTest.java` (extend or create), `tool/ToolHandlersTaskTest.java`

**Interfaces:**
- Consumes: `AppsExtension` (Task 2).
- Produces:
  - `DiscoverHandler.capabilitiesFor(ToolRegistry, PromptRegistry, ResourceRegistry, CompletionRegistry, Map<String, Map<String, Object>> extensions)`; an empty map writes no `extensions`. The caller builds the map in insertion order: tasks `{}` when any task tool exists; `AppsExtension.ID -> {"mimeTypes": ["text/html;profile=mcp-app"]}` when any view is registered.
  - `ClewContext.boolean supportsApps()`: javadoc says it reads the request's client capabilities, inside a task the creating request's, and that a handler uses it to tailor `content` for text-only clients.
  - `Round.ObjectNode clientCapabilities()` (nullable); `HandlerContext.supportsApps()` returns `AppsExtension.supports(round.clientCapabilities())`. It follows the same thread rule as the other methods: only on the handler's thread, so the `ClewContext` class javadoc's list of exceptions (`isCancelled`, `identity`) stays as it is.

- [ ] **Step 1: Write the failing tests.** `DiscoverHandlerTest`: `apps_entry_is_written_when_views_exist` asserts `result.capabilities.extensions["io.modelcontextprotocol/ui"]` equals `{"mimeTypes":["text/html;profile=mcp-app"]}`; `no_extensions_member_without_tasks_or_views`; `tasks_and_apps_together`. `HandlerContextTest`: `supports_apps_follows_the_request` (true/false). `ToolHandlersTaskTest`: `supports_apps_inside_a_task_after_takeover_reads_the_creating_request` — a task created by a UI client, taken over by a second runner, whose handler records `ctx.supportsApps()`; assert `true` with Awaitility.

- [ ] **Step 2: Run to verify failure**; expect compilation failure.

- [ ] **Step 3: Implement.** Update the scanner's `capabilitiesFor` call with a map holding only the tasks entry for now (Task 7 adds apps).

- [ ] **Step 4: Run** the three tests plus `DiscoverHandlerTest` in full; module `-Pci verify` for `clew-api` and `clew-engine`.

- [ ] **Step 5: Commit** `feat(apps): discover entry and ClewContext.supportsApps()`.

---

### Task 6: `ToolResult<T>`

**Files:**
- Create: `clew-api/src/main/java/org/jwcarman/clew/api/ToolResult.java`
- Modify: `clew-engine/.../tool/ToolResultMapper.java`, `tool/ToolSchemaGenerator.java`
- Test: `tool/ToolResultMapperTest.java`, `tool/ToolSchemaGeneratorTest.java`, `tool/ToolHandlersTest.java`

**Interfaces:**
- Produces: `final class ToolResult<T>` (or record) with `static <T> ToolResult<T> of(T value)` (null rejected with `NullPointerException("value")`), `ToolResult<T> withText(String text)`, `ToolResult<T> withMeta(Map<String, Object> meta)`, accessors `value()`, `text()` (nullable), `meta()` (nullable). Javadoc: `value` becomes `structuredContent` and the output schema; `text` replaces the JSON text in `content`; `meta` becomes the result's `_meta`.
- Mapper: `ToolResult` → `CallToolResult(values.meta(meta), COMPLETE, [TextContent(text ?? json)], tree(value), null)`; validation against the output schema applies as for a returned record.
- Schema: a `ToolResult<T>` return's output schema is `T`'s; a raw `ToolResult` or `ToolResult<?>`/`ToolResult<Object>` has none.

- [ ] **Step 1: Write the failing tests**

```java
@Test void tool_result_splits_text_and_structured_content() {
  CallToolResult result = mapper.map(ToolResult.of(new Room("a", List.of("b"))).withText("Room a."));
  assertThat(result.content()).containsExactly(TextContent.of("Room a."));
  assertThat(result.structuredContent().toString()).isEqualTo("{\"id\":\"a\",\"exits\":[\"b\"]}");
}
@Test void without_text_the_json_is_the_text() { ... }
@Test void meta_is_written_through_the_binding_mapper() { ... }
// ToolSchemaGeneratorTest
@Test void tool_result_output_schema_is_its_type_arguments() { ... } // equals the schema of a method returning Room
@Test void wildcard_tool_result_has_no_output_schema() { ... }
// ToolHandlersTest (validateOutput on)
@Test void a_tool_result_breaking_its_schema_is_an_error() { ... }
```

- [ ] **Step 2: Run to verify failure.**
- [ ] **Step 3: Implement** (`isStructured`/`buildOutputSchema` look through `ToolResult` with `TypeRef.typeArgument(ToolResult.class, 0)`).
- [ ] **Step 4: Run**; module `-Pci verify` for `clew-api,clew-engine`.
- [ ] **Step 5: Commit** `feat(apps): ToolResult splits the model's text from the view's data`.

---

### Task 7: Autoconfigure: properties, convention views, wiring, banner

**Files:**
- Modify: `clew-spring-boot-autoconfigure/.../ClewProperties.java`, `ClewHandlerScanner.java`, `ClewEngineAutoConfiguration.java`, `ClewStartupBanner.java`
- Create: `.../autoconfigure/apps/ConventionViews.java`, `apps/package-info.java`
- Test: `ClewPropertiesTest.java`, `ClewConfigurationMetadataTest.java`, `ClewStartupBannerTest.java`, `apps/ConventionViewsTest.java` (new), `ClewAppsScannerTest.java` (new, `ApplicationContextRunner` like `ClewHandlerScannerEdgeTest`); fixtures under `src/test/resources/ui/`

**Interfaces:**
- Consumes: everything above.
- Produces:
  - `ClewProperties` gains `@DefaultValue Apps apps`:
    `record Apps(@DefaultValue("all") AppListing listing, @DefaultValue("false") boolean versionedUris, @DefaultValue("1h") Duration ttl, @DefaultValue("false") boolean reload, @DefaultValue("1MB") DataSize sizeWarning, @DefaultValue Defaults defaults, Map<String, View> views)`; `sizeWarning` (`clew.apps.size-warning`, Spring `DataSize`, so `1MB` is 1,048,576 bytes) is the size above which a convention view logs the size WARN; `0` turns the WARN off; a negative value fails startup;
    `record View(String title, String description, Csp csp, Set<AppPermission> permissions, String domain, Boolean prefersBorder)`;
    `record Defaults(Csp csp, Set<AppPermission> permissions, String domain, Boolean prefersBorder)`;
    `record Csp(List<String> connectDomains, List<String> resourceDomains, List<String> frameDomains, List<String> baseUriDomains)`. Javadoc on each, as the other records have (the metadata test reads it).
  - `ConventionViews(ClewProperties.Apps apps, ClassLoader loader)` with `AppViews register(ToolRegistry tools, ResourceRegistry resources)`: collects every linked URI (distinct, registration order); subtracts method views (registered `ui://` resources); loads `ui/<path>.html` for each remaining one; registers one `StaticResource` per view; returns the `AppViews` the handlers use. Field precedence per §5.4: a per-view field replaces the default; lists are not merged; unset is omitted. With `reload` on: `reloads` true, `ttlMs` 0, versioning off.
  - Scanner: `requireToolForApp` beside `requireToolForTask` (`Bean '%s': method %s.%s is annotated with @ClewApp but not with @ClewTool. Add @ClewTool, which makes it a tool, or remove @ClewApp.`), a method carrying `@ClewApp` counts as one to catch as `@ClewTask` does; a scanned bean class with a class-level `@ClewApp` and no `@ClewTool` method fails (ruling 5). After `registerResourceTemplates`, `ConventionViews.register` runs; its `AppViews` goes to `ToolHandlers.Options` and `ResourceHandlers`; the discover map gains the apps entry when any view exists.
  - Banner: a counted row `apps` after `templates`, names = view paths (`labyrinth/map, weather`), from statics and `ui://` method resources.

Startup messages (exact text in tests):
- missing file: `View 'ui://weather' (linked by tool 'weather'): classpath:ui/weather.html was not found; add the file, or declare a @ClewResource with uri "ui://weather"`
- empty file: `View 'ui://weather': classpath:ui/weather.html is empty`
- bad UTF-8: `View 'ui://weather': classpath:ui/weather.html is not valid UTF-8; save it as UTF-8`
- no doctype: WARN `View 'ui://weather': classpath:ui/weather.html does not start with <!doctype html>; hosts expect an HTML5 document` (case-insensitive check after an optional BOM and leading whitespace)
- unknown view key: `clew.apps.views.[wether] names no view; the views are: weather, labyrinth/map`
- large file: WARN `View 'ui://weather': classpath:ui/weather.html is 1.4 MiB; hosts fetch it whole, so keep views small (see the Apps guide, Size)` when the file exceeds `clew.apps.size-warning` (default 1MB); the size is written in MiB with one decimal. Logged once at startup, also with reload on.

- [ ] **Step 1: Write the failing tests.** `ConventionViewsTest` covers: nested path loading (`ui://labyrinth/map` → `ui/labyrinth/map.html`); a method view suppresses loading; each message above; Review Focus 5 (BOM and CRLF files served byte-for-byte as text; a Latin-1 fixture fails); the size WARN fires for a file of 1,048,577 bytes and not for one of 1,048,576 with the default (generate both in a temp classpath root rather than committing large fixtures), follows `clew.apps.size-warning=10KB`, is silent with `0`, and a negative value fails startup; a convention view's read result has `cacheScope` `public` and `ttlMs` 3600000 by default and the configured `clew.apps.ttl` otherwise; versioned URI `ui://weather?v=` + 12 hex, and the hash changes when the content changes; reload re-reads (write a temp file under a `URLClassLoader` root, change it, read again) and forces `ttlMs` 0 and plain URIs; per-view replaces defaults field by field; lists not merged; `${...}` in a property value resolves (`ApplicationContextRunner` with `clew.apps.views.[weather].csp.connect-domains=${api.host}`). `ClewAppsScannerTest`: `@ClewApp` without `@ClewTool` fails; class-level without tools fails; a context with a linked tool answers `tools/list`, `resources/list`, `resources/read` and `server/discover` with the expected `_meta` and entry. `ClewStartupBannerTest`: `apps 2  labyrinth/map, weather`. `ClewConfigurationMetadataTest`: every `clew.apps.*` property has a description.

- [ ] **Step 2: Run to verify failure** — `./mvnw -q -pl clew-spring-boot-autoconfigure -am test -Dtest='ConventionViewsTest,ClewAppsScannerTest,ClewStartupBannerTest,ClewPropertiesTest,ClewConfigurationMetadataTest' -Dsurefire.failIfNoSpecifiedTests=false`.

- [ ] **Step 3: Implement.** Read files with `ClassPathResource(path, loader)`; decode with a `CharsetDecoder` set to `REPORT` so invalid UTF-8 fails; the served text is the decoded string unchanged.

- [ ] **Step 4: Run** the tests, then `./mvnw -q -pl clew-spring-boot-autoconfigure -am -Pci verify`.

- [ ] **Step 5: Commit** `feat(apps): convention views, clew.apps properties and the banner row`.

---

### Task 8: Native

**Files:**
- Modify: `clew-spring-boot-autoconfigure/.../ClewHandlerAotProcessor.java`
- Modify: `native-acceptance.sh` only if the everything leg needs a new check hook; the check itself lives in `EverythingHttpRemoteIT` (Task 9)
- Test: `ClewHandlerAotProcessorTest.java`, `aot/ClewRuntimeHintsTest.java` (or the existing hints test)

**Interfaces:**
- Consumes: `AppLink.of` (Task 2), `ToolResult` (Task 6), `AppViewMeta` (Task 1).
- Produces: for each `@ClewTool` method whose `AppLink.of(...)` is present, a resource hint for exactly `ui/<path>.html` (never a pattern over `ui/`); binding hints for a `ToolResult<T>`'s `T`; binding hints for `AppViewMeta`, `AppViewMeta.Csp`, `AppPermission`.

- [ ] **Step 1: Write the failing tests:** `registers_the_exact_view_path_of_a_linked_tool` (`RuntimeHintsPredicates.resource().forResource("ui/labyrinth/map.html")` true; `ui/other.html` false); `bare_app_uses_the_tool_name`; `class_level_app_registers_for_each_tool`; `tool_result_type_argument_gets_binding_hints`; `app_view_meta_is_bindable`.
- [ ] **Step 2: Run to verify failure.**
- [ ] **Step 3: Implement.** Name derivation calls `HandlerNames.nameOrDefault` and `AppLink.of`, so build time and run time agree.
- [ ] **Step 4: Run**; module `-Pci verify`.
- [ ] **Step 5: Commit** `feat(apps): native hints for views and ToolResult`.

The native everything leg itself runs at the gate, on hodor.

---

### Task 9: The everything showcase: the labyrinth map view

**Files:**
- Create: `examples/everything/everything-core/src/main/java/org/jwcarman/clew/examples/everything/LabyrinthMapTools.java`
- Modify: `LabyrinthTools.java` (move `describeRoom`, `showMap` out), `Labyrinth.java` (a `MapView` record and `view()`)
- Create: `examples/everything/everything-core/src/main/frontend/` (`package.json`, `package-lock.json`, `vite.config.ts`, `index.html`, `src/main.ts`, `src/style.css`), `src/main/resources/ui/labyrinth/map.html` (committed build output)
- Modify: `examples/everything/everything-core/pom.xml` (`frontend` profile; `sonar.exclusions` for the bundle), `.github/workflows/examples.yml`
- Modify: `EverythingHttpScenarios.java`, `EverythingHttpTest.java`, `EverythingStdioIT.java`, `EverythingHttpRemoteIT.java`; `examples/example-test-support/.../McpTestClient.java` if it needs a way to declare the extension

**Interfaces:**
- Consumes: `@ClewApp`, `AppVisibility`, `ToolResult`, `ClewContext.supportsApps()`.
- Produces:
  - `@ClewApp("ui://labyrinth/map") class LabyrinthMapTools` with `@ClewTool Room describeRoom(String room)` → `ToolResult<MapView>` highlighting the room, text a one-sentence description; `@ClewTool ToolResult<MapView> showMap()`, text `The labyrinth has <n> rooms.`; `@ClewTool @ClewApp(value = "ui://labyrinth/map", visibility = AppVisibility.APP) ToolResult<MapView> enterRoom(String room)`. When `!ctx.supportsApps()`, `show_map` keeps today's image content so CLI clients still see the map (the text fallback).
  - `record MapView(List<Room> rooms, String current)` in `Labyrinth`.
  - The view: a single-file HTML (ext-apps `App`, `ontoolresult` draws the maze from `structuredContent`, a room click calls `enter_room` with `callServerTool`), plain TypeScript, no framework. Node pinned in the profile (current LTS, exact version); dependencies pinned by `package-lock.json`; `vite-plugin-singlefile`; output written to `src/main/resources/ui/labyrinth/map.html`.
  - Examples workflow: one step `./mvnw -B -pl examples/everything/everything-core -am -Pfrontend generate-resources` then `git diff --exit-code -- examples/everything/everything-core/src/main/resources/ui`.

- [ ] **Step 1: Write the failing IT scenarios** in `EverythingHttpScenarios` (run by both the JVM test and the remote IT): `a_ui_client_sees_the_map_view_and_enter_room` (tools/list has `enter_room` with `_meta.ui.visibility == ["app"]`; resources/list has `ui://labyrinth/map` with MIME `text/html;profile=mcp-app`; resources/read returns HTML starting `<!doctype html>`); `show_map_gives_the_model_a_sentence_and_the_view_the_rooms` (content text `The labyrinth has 8 rooms.`, `structuredContent.rooms` size 8); `a_plain_client_still_gets_the_map_image`. With the provisional `all` listing, also `a_plain_client_lists_enter_room` (Task 10 flips this if S0 picks `filtered`). Discover carries the apps entry. Update existing `describe_room`/`show_map` assertions to the new shapes.
- [ ] **Step 2: Run to verify failure** — `./mvnw -q -pl examples/everything/everything-http -am test -Dtest=EverythingHttpTest -Dsurefire.failIfNoSpecifiedTests=false`.
- [ ] **Step 3: Implement** the tools, the frontend, run the profile once to produce the committed bundle, add the workflow step and the Sonar exclusion.
- [ ] **Step 4: Run** `EverythingHttpTest`, then `./mvnw -q -pl examples/everything -amd -am verify` (stdio IT included); then `-Pfrontend` again and confirm `git diff --exit-code` is clean.
- [ ] **Step 5: Commit** `feat(examples): the labyrinth map view`.

---

### Task 10: Spikes S0 and S1, then the defaults and the walk view

This task needs James: Claude (desktop or web) is one of the two hosts. Stop and ask him when the server is ready to connect; do not guess the results.

**Files:**
- Create: `docs/superpowers/specs/2026-12-21-clew-mcp-apps-spikes.md` (results, the pinned `basic-host` commit and how it was patched with ext-apps PR #858)
- Modify per results: `ClewProperties.Apps` defaults, `ConventionViewsTest`/`ClewPropertiesTest` default assertions, `EverythingHttpScenarios` (`a_plain_client_lists_enter_room` becomes `..._does_not_list_...` under `filtered`), `ExpeditionTools.java` + frontend (the walk)

- [ ] **Step 1: S0.** Run the everything HTTP app on port 8094 with `logging.level.org.jwcarman.clew=DEBUG` and a debug log of each request's client capabilities. Against `basic-host` (with #858) and Claude, record for each host: whether `io.modelcontextprotocol/ui` with the MIME type arrives on `tools/list`, on the `tools/call` and `resources/read` it forwards for a view; whether the map renders; whether it re-fetches a changed view (rebuild, reopen). Write the table in the spikes doc.
- [ ] **Step 2: Set the defaults.** `listing` = `filtered` only if both hosts declared the extension on `tools/list`; else `all`. `versioned-uris` = `true` if either host served a stale view after a change; else `false`. Update the property default, its javadoc, and the tests that pin it; commit `feat(apps): set listing and versioning defaults from spike S0`.
- [ ] **Step 3: S1.** Link `walk_the_labyrinth` to the map view and record what each host gives the view for the task-augmented call (task ID, input only, or nothing until the end) and whether it forwards the tasks extension on the view's calls. Write it in the spikes doc.
- [ ] **Step 4: Build the walk per the S1 outcome** (§7.1): if the view learns the task ID, add app-only `thread_position(String task)` reading the task's status under the task's access rule and have the view poll it; otherwise stop and ask James which of the two fallbacks he wants. ITs: `thread_position` returns positions for the caller's own task and not-found for another caller's.
- [ ] **Step 5: Commit** `feat(examples): the thread unwinds in the map view`.

---

### Task 11: Docs

**Files:**
- Create: `docs/guides/apps.md`
- Modify: `mkdocs.yml` (nav after Resources and Templates; the llms index line), `docs/configuration.md` (the `clew.apps.*` table), `docs/try-clew.md` (the map view and the hosts that render it, from S0), `docs/guides/tools.md` (a `ToolResult` section linking to the Apps guide), `CHANGELOG.md`, `examples/everything/README.md`, `llms.txt` if it lists guides

- [ ] **Step 1: Write the guide** covering, in order, §7.2's list: the convention, `@ClewApp` (bare, named, class-level, several tools on one view), visibility and app-only tools, `ToolResult` and the text fallback with `supportsApps()`, metadata by configuration (YAML bracket keys, `${...}` per environment, the `domain` limit), listing modes and why the default is what S0 found, versioned URIs, the dev loop (`clew.apps.reload` in a `dev` profile; hosts cache too), convention views open to every caller and method views for secured ones, assets (one file: inline with the single-file build, or CDN origins in `csp.resource-domains`), a **Size** section (the view travels as JSON text, never compressed by the host; turn on `server.compression` for HTTP, where a plain `resources/read` answer is `application/json`; caching through `ttl`, `cacheScope public` and versioned URIs; keep images and heavy libraries out of the bundle; the startup WARN and `clew.apps.size-warning`), and the Vite + `frontend-maven-plugin` recipe. Use the walkthrough's weather card as the running example.
- [ ] **Step 2: CHANGELOG** `[Unreleased] ### Added`, one line each (≤100 chars): MCP Apps views from `@ClewApp`; `ToolResult`; `ClewContext.supportsApps()`; `clew.apps.*`; the banner row; the labyrinth map view.
- [ ] **Step 3: Build the site** — `uv run --no-project --with mkdocs-material==<version in .github/workflows/docs.yml> mkdocs build --strict -d <scratchpad>/site`; expect no warnings.
- [ ] **Step 4: Commit** `docs(apps): the Apps guide, properties and changelog`.

---

### Gate

- [ ] `./mvnw -B -Pci verify` over the whole reactor.
- [ ] Mutation for the touched modules per the milestone gate; survivors that show uncovered code or real bugs are killed.
- [ ] SonarCloud: zero new issues on the branch.
- [ ] Native: `./native-acceptance.sh --leg everything --host hodor` passes, the remote IT's view scenarios included.
- [ ] Final whole-branch review on the most capable model, then James's OK to merge.
