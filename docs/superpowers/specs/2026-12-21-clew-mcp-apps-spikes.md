# MCP Apps spikes S0 and S1

Date: 2026-12-21. Design: `2026-12-20-clew-mcp-apps-design.md` (section 7.1). These record spikes
that were run with the project owner against the `mcp-apps` build at `e5e88a46`.

## Harness

- Server: clew `everything-http` (branch `mcp-apps` at `e5e88a46`) on port 8098.
- A capture proxy in front of it logged each JSON-RPC request's
  `params._meta["io.modelcontextprotocol/clientCapabilities"]`.
- Host: `basic-host` from `modelcontextprotocol/ext-apps` at commit
  `28501ce9f6db6f3adf170915ebdbb2dac6915da3`, with PR #858 (head `6ec1084b`, "fix(basic-host):
  negotiate modern MCP versions over HTTP") merged locally. Its sandbox URL was changed to port
  8095 (`src/implementation.ts`). Run with `HOST_PORT=8093 SANDBOX_PORT=8095`.
- Claude: a custom connector reached through a temporary tunnel.

## S0: hosts

| Request from basic-host | Declares `io.modelcontextprotocol/ui`? |
|---|---|
| `server/discover` | no, capabilities `{}` |
| `tools/list` | no, `{}` |
| `resources/list` | no, `{}` |
| `tools/call` `show_map`, `describe_room`, `unwind_thread` | no, `{}` |
| `resources/read` | no, `{}` |

| Behaviour | basic-host |
|---|---|
| Renders the view | yes, though it never declares the extension; the map draws from `structuredContent` |
| Click flow | a room click calls `describe_room`, then the app-only `unwind_thread`; the thread animates |
| Re-fetch | after the view changed and the server restarted, a page reload issued `resources/read` and showed the new view; no stale view |

**CORS.** basic-host is a browser client. clew sends no CORS headers, so it could not connect until
the harness proxy added them. The Origin check passes loopback, but the preflight fails.

**Claude.** Claude's connector backend (python-httpx) opens with the legacy `initialize` handshake
and no `MCP-Protocol-Version` header. clew speaks MCP 2026-07-28 only and answers 400 with
-32020 "MCP-Protocol-Version header is required". Claude cannot connect to a clew server today.
The project owner will not add legacy protocol support. Claude could not connect, so there are no Claude results.

### Defaults decision

Rule: a default must not hide anything from a host that renders views (basic-host renders without
declaring the extension), and versioned URIs are needed only if a host served a stale view (none did).

- `clew.apps.listing` = `all`. A rendering host does not declare the extension, so `filtered`
  would hide app-only tools from it. `filtered` stays available
  for deployments whose hosts all declare it.
- `clew.apps.versioned-uris` = `false`. No host served a stale view; basic-host re-reads on reload.

These equal the defaults the branch already had.

## S1: tasks

basic-host has no tasks support, and its view calls carry `{}` capabilities. A view's call to
`walk_the_labyrinth` (an optional `@ClewTask`) therefore runs synchronously: the view gets nothing
until the end, and never a task ID.

Decision: the project owner skips the walk view for 0.2.0. The guide keeps advising against
`required` task tools called by a view; design spec section 7.1 states that guidance ("Until S1
says otherwise, the guide advises against `required` task tools called by a view").
