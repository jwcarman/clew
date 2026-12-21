# Focused examples for Apps and Skills

Status: approved 2026-12-21 · Date: 2026-12-21 · Author: James Carman · Target: 0.3.0, with the
Skills extension (`2026-12-21-clew-skills-design.md`)

## Intent and why

Every major clew feature has a small example of its own beside `everything`: `http`, `stdio`,
`secured`, `tasks`, `observability`. Each is in the Trailhead family, teaches one thing, and has a
standalone `pom.xml` so a reader can copy it and start a project. MCP Apps (0.2.0) is shown only in
`everything`, mixed with every other feature, and the Apps guide's weather card isn't runnable.
Skills (0.3.0) is planned only as a `labyrinth-guide` skill in `everything`. Two focused examples
close that gap.

## Goals, non-goals, anti-goals

- **Goals:** `examples/apps` and `examples/skills`, each the smallest real starting point for its
  extension, in the same shape as the other Trailhead examples (README, standalone pom, HTTP tests).
- **Non-goals:** replacing the `everything` showcases. `everything` keeps the labyrinth map view and
  gains the `labyrinth-guide` skill in 0.3.0, as the Skills design says.
- **Anti-goals:** an example that needs the other one, or that teaches more than its extension. The
  skill does not mention the view.

## Approaches

- **Two separate examples** (chosen by James, 2026-12-21): each copyable on its own and teaching
  one extension, matching the family. Skills needs no Node.
- **One Trailhead server with both:** more realistic (a skill explaining when to show the view), but
  it breaks one-feature-per-example and makes every copier take the Node build.

## Design

### `examples/apps`: Trailhead trail cards

- `show_trail(name)` returns `ToolResult<TrailCard>`: a short text summary for the model and
  text-only hosts; the card's data as `structuredContent` for the view.
- The view draws the trail's elevation profile as SVG, with distance, climb and difficulty.
- App-only `compare_trails(a, b)` (`visibility = APP`): the view overlays a second trail the user
  picks. It returns drawing data the model has no use for, the same role as `unwind_thread`.
- The frontend follows the Apps guide's recipe exactly: Vite single-file build with
  `frontend-maven-plugin`, `@modelcontextprotocol/ext-apps`, no UI framework. The built
  `ui/trail.html` is committed and the build check fails on a diff, as in `everything`.
- Third-party license notices in the bundle, as in `everything`.
- Tests: HTTP tests (the tool's `_meta.ui`, the view resource and MIME type, the app-only tool
  hidden under `filtered`, the text fallback), and a Playwright test in basic-host reusing
  `everything-e2e`'s pinned host build.
- README: run it, see it in basic-host, and the standalone pom with the frontend plugin.

### `examples/skills`: Trailhead trip planning

- A `trip-planning` skill: how to pick a trail with `find_trails`, how to read difficulty, and when
  to ask the user about permits; with `reference/permits.md` as a supporting file.
- The server's `instructions` point at the skill.
- No frontend and no Node: the skill is files on the classpath, so this is the minimal "add a skill"
  starting point.
- Tests over HTTP: the skill is listed, its `SKILL.md` and supporting file read back,
  the frontmatter passes the startup checks, and conformance's Skills scenarios where the pinned
  suite has them.
- README: run it, the skill's layout, and the standalone pom.

## Left to the builder

The trail data (reuse the Trailhead catalog), the profile's look, ports in line with the other
examples, and which shared test support to reuse. Both are built as part of the 0.3.0 plan.
