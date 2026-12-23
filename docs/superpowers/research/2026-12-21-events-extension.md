# MCP Events extension: should clew adopt it?

Research for James, 2026-12-21. Read-only; nothing in the repo was changed. Sources are the spec repo
(cloned, `main` at 537c03d), the SEP page and the extensions pages on modelcontextprotocol.io.

## Recommendation

**Wait; do not commit to 0.4.0 yet.** Revisit when the extension reaches Stable, or when a host James cares
about (Claude, ChatGPT) ships Events support. If James wants something earlier, adopt **poll-only** as a
small, low-risk slice. Reasons in section 5.

## 1. Authoritative sources

| Item | Finding | Source |
|---|---|---|
| Extension page | Id `io.modelcontextprotocol/events`; "SEP-3415 is Final, and the extension is in Beta" | modelcontextprotocol.io/extensions/events |
| SEP | SEP-3415, Extensions Track, **Final**, created 2026-10-05, author and sponsor Peter Alexander; page says it is "preserved as a historical record" | modelcontextprotocol.io/seps/3415-events-extension |
| Spec repo | `modelcontextprotocol/ext-events` ("Incubation space for the MCP Triggers & Events Working Group"). The spec is `specification/beta/events/events.mdx` (854 lines). Schemas in `schema/beta/`. | github.com/modelcontextprotocol/ext-events |
| Release/tag | **No git tags, no GitHub releases.** Only a `beta` directory on `main`. Unlike ext-skills, there is no `v0.1.0` to pin; we would pin a commit. | `git tag`, `gh release list` (both empty) |
| Maintainers | Tasks and Events WG leads: Clare Liguori, Peter Alexander, Luca Chang, Caitie McCaffrey | events.mdx |
| Lifecycle label | Overview table: Events is "Beta, destination not yet stated". Lifecycle is Experimental, then Beta, then Stable; Beta allows breaking changes "expected to be rare". Tasks is "Beta, to Core". Apps is Stable. | modelcontextprotocol.io/extensions/overview |
| Core changelog | The 2026-07-28 changelog does not mention Events (it is not core). | modelcontextprotocol.io/specification/latest/changelog |

Note the mismatch: the SEP is Final, but the extension is **Beta**. The extension's own README still carries an
"Experimental" banner, and the repo's `docs/design-sketch-proposal.md` (1,024 lines) is still in it. This is
weaker than Apps (Stable), which clew shipped. It is about level with Skills (also Beta, ext-skills v0.1.0), which
is already planned for 0.3.0. Clew's rule is "stable/final specs only", and "Final" on the SEP is arguably enough,
but the Beta stage means the wire may still change.

## 2. What it is

**Problem.** Let an MCP client subscribe to things that happen in an upstream system (a Slack message, a GitHub
push, a PagerDuty incident) so an agent can react without the user present. Today clients can only poll tools or
hold SSE open.

**Wire protocol.** Defined for protocol revision 2026-07-28 and later; it relies on per-request client
capabilities, `server/discover` and `subscriptions/listen`.

| Method / notification | Purpose |
|---|---|
| `events/list` | Paged list of event types: `name`, optional `title`, `description`, `delivery` (any non-empty subset of `poll`, `push`, `webhook`), `inputSchema` (subscription arguments), `payloadSchema`, `_meta` |
| `events/poll` | One subscription per request: `{name, arguments, cursor, maxAgeMs?, maxEvents?}`. Result: `{events[], cursor, truncated, hasMore, nextPollMs}`. A `null` cursor means "start from now". Server keeps no protocol-required state. |
| `events/stream` | Long-lived request, one per subscription. Server sends `notifications/events/active`, then `.../event`, `.../heartbeat` (MUST), `.../error`, `.../terminated`. Ends when the client aborts (HTTP) or sends `notifications/cancelled` (stdio). |
| `events/subscribe`, `events/unsubscribe` | Webhook mode only. Client supplies `delivery.url` (https) and a `whsec_` HMAC secret, plus `ttlMs`. Result: `{id, refreshBefore, cursor, truncated, deliveryStatus?}`. Client must refresh before `refreshBefore`. |
| `notifications/events/list_changed` | Only on a `subscriptions/listen` stream, if the client sets the new `eventsListChanged` filter. |

Capability: the server advertises `capabilities.extensions["io.modelcontextprotocol/events"] = {listChanged?}` in
`server/discover`. A client MAY declare an empty object for the same id in its per-request capabilities. A server
that does not offer it answers `-32601`. Five new general-purpose error codes: `NotFound` -32023,
`Forbidden` -32024, `ResourceExhausted` -32025, `Unsupported` -32026, `CallbackEndpointError` -32027.
Streamable HTTP adds a required `Mcp-Name` header (= event name) and optional `x-mcp-header` argument headers
(`Mcp-Param-*`), rejected with `HeaderMismatch` -32020 on mismatch.

**Delivery model.** Event occurrence is `{eventId, name, timestamp, data, cursor}`. Cursors are opaque and
server-defined; replay is optional per event type (`cursor: null` = no replay). `truncated: true` signals a gap.
The spec promises no ordering or exactly-once. It gives **at-least-once** in all three modes only when the
cursor is backed by a durable upstream; "emit-only" event types are at-most-once across server restarts.
Client owns all subscription state; the server has no list-subscriptions method.

**Stateless fit.** Poll is genuinely stateless (a good match). Push is request-scoped state, like
`subscriptions/listen`. Webhook is the stateful one: the server holds subscription state (name, arguments, URL,
secret, derived id) with a TTL, and MUST persist no-expiry grants across restarts. Short TTLs let it keep soft
state in memory (a restart is repaired by client refresh).

**Transports.** Streamable HTTP: push is an SSE response to a POST. stdio: push is JSON-RPC notifications on
stdout correlated by `_meta["io.modelcontextprotocol/subscriptionId"]`. Poll works on both. Webhook is
HTTP-only in practice (server makes outbound POSTs).

## 3. Maturity and ecosystem

- **Spec:** Beta, no tagged release, `main` still moving (recent commits: optional event `title`, schema
  publishing). The SEP lists six open questions (agent-framework exposure, whether resource subscriptions and
  `list_changed` become events, multi-name subscriptions (wire-breaking), task state as events, whether the error
  codes should be `InvalidParams` plus typed data, liveness moving to core keepalive). Several would change the wire.
- **Client matrix** (community-maintained, modelcontextprotocol.io/extensions/client-matrix): Events listed for
  ChatGPT (webhook), Hermes Agent, OpenClaw, Eve (webhook), OpenCode and Docker Agent (push), fast-agent
  (poll+push), mcp-use (poll+webhook). **No official SDK shows an Events entry** and no Claude client does. The
  matrix itself notes most implementations "predate SEP-3415 reaching Final and track the draft". For comparison,
  Apps and Tasks are also thinly marked there, so the matrix is not a strong signal either way.
- **Conformance:** `@modelcontextprotocol/conformance` 0.2.0 is the version clew pins (`run-conformance.sh`),
  and it is the npm `latest` (an `alpha` tag, 0.2.0-alpha.12, also exists). I unpacked the 0.2.0 tarball and found
  **no reference to `events/poll`, `events/stream`, `events/subscribe` or the events id**. There is no
  conformance coverage for Events, so clew would have to be tested against its own TCK and the spec's published
  JSON schemas (`schema/beta`, validated against the spec examples in the repo's CI).

## 4. Fit with clew

What clew has today (checked in source):

- `ResponseSink` already models "notifications, then one response" per request; `HttpResponseSink` switches to
  `text/event-stream` on the first notification. This is the right shape for `events/stream`, except that a stream
  is long-lived. The engine's note that a request-thread sink is single-threaded and bound to the request thread
  would need a careful look for a producer thread feeding events to it.
- `DiscoverHandler` takes a caller-supplied map of extensions; Tasks and Apps use the same hook, so the
  capability advertisement is trivial. `TasksExtension` shows the per-request declaration check pattern.
- There is **no `subscriptions/listen`** in clew (grep finds only a doc comment in `DiscoverHandler`).
  `notifications/events/list_changed` would depend on adding it. That is optional (`listChanged` defaults false),
  so skip it.
- Tasks give the template for multi-node: `TaskStore` SPI with in-memory, Redis and JDBC stores, a TCK
  (`clew-task-tck`) and a multi-node test module (`clew-task-multinode`). Events would need the same shape for
  cursors and, in webhook mode, subscriptions.

Per mode:

| Mode | What clew must add | Spring mechanism that helps | Cost / risk |
|---|---|---|---|
| Poll | `events/list`, `events/poll`, event registry, cursor scheme, `Mcp-Name` header validation (`HeaderValidator`, `ParamHeaders` exist) | `ApplicationEvent` / `@EventListener` as the source; an `EventLog` SPI (in-memory ring buffer, Redis stream, JDBC table) | Low. Stateless on the wire. Cursor semantics decide everything. |
| Push | `events/stream` long-lived SSE, heartbeat scheduler, cancel on disconnect (HTTP) and `notifications/cancelled` (stdio, which clew currently ignores except for tasks), exemption from request timeout and concurrency caps, fan-out from publisher threads | Servlet async / existing `DeferredResult` sink; Spring `ApplicationEventPublisher`; no new Spring primitive for per-stream fan-out | Medium-high. Collides with `clew.http.request-timeout`, the request-thread-bound sink, and the "cancel is tasks-only" decision (see questions). stdio push needs `subscriptionId` correlation. |
| Webhook | `events/subscribe` / `unsubscribe`, durable subscription store with TTL, outbound HTTP sender with retry/backoff, HMAC (Standard Webhooks), SSRF guard with delivery-time IP check and no redirects, endpoint verification handshake, suspension and `deliveryStatus`, watermark cursor bookkeeping | Spring `RestClient`; Spring Security for the principal | High. This is a security surface (SSRF, flooding, secrets). It runs against clew's "no defensive bloat; every defence names its attacker" rule, because here the attackers are named by the spec and are real. Needs authentication. |

**User API sketch.** Spring-native, annotation first, as with tools:

```java
@ClewEvents                                     // class marker
class IncidentEvents {
  @ClewEvent(name = "incident.created", delivery = {POLL, PUSH})
  EventSource<IncidentFilter, Incident> created() { ... }   // or a record payload type, schema derived from it
}
// producer side: inject ClewEventPublisher, or just publish an ApplicationEvent
publisher.emit("incident.created", incident /* eventId optional */);
```

`inputSchema` and `payloadSchema` come from the same schema generation clew already uses for tools. A
`@EventListener` bridge (`ClewEvent`-annotated Spring events are forwarded automatically) is the most Spring-native
route and needs no new clew API beyond the annotation. Emit-only types need only an `EventLog` bean. Durable-upstream
types (a user supplies "events since cursor X") would implement a small `EventSource` SPI.

**Multi-node.** Emit-only events on node A are invisible to a poll hitting node B unless the log is shared. So
a multi-node deployment needs a shared `EventLog` (Redis streams or a JDBC table), the same trio of
implementations as tasks, plus a TCK and multinode IT. Push needs cross-node wake-up (Redis pub/sub or polling
the log). The spec itself says the in-memory design "is sufficient for a single-process server" and horizontal
scaling "needs shared state" (SEP Appendix B, via summary; I did not read this appendix verbatim).

**Native image.** Poll and push add nothing exotic (schema generation from records is already handled for tools).
Webhook adds outbound HTTP with delivery-time IP pinning, which means custom connection code that must be proven
under native. A new `clew-event-*` store module pair would each need `RuntimeHints` like the JDBC script hints.
Per clew's native rules, this stays in the M9 pass and is not a blocker.

## 5. Recommendation and open questions

**Wait.** Reasons:

1. **Maturity.** Beta, no tags, no conformance scenarios, no official-SDK support, no Claude host. Clew's rule
   is stable/final specs only. Apps went out when stable; Skills is Beta but small and shares the host ecosystem.
2. **No demand signal.** The only consumers listed are non-Claude agent hosts. A framework nobody on James's
   target path can exercise cannot be validated end-to-end, only against clew's own tests.
3. **Cost.** Full adoption is large (below) and webhook adds a real security surface.
4. **Cheap to defer.** The extension is purely additive (clients and servers fall back with `-32601`), so
   waiting costs nothing in compatibility.

**What to do instead in 0.4.0:** nothing for Events; consider adding `subscriptions/listen` only if a separate
reason appears (it is core and is a prerequisite for `list_changed` on every list, not only events).

**If James wants it anyway**, slice it:

| Slice | Scope | Size vs Skills (~600-line plan, 18 tasks) |
|---|---|---|
| A. Poll only | `events/list` + `events/poll`, annotation + `ClewEventPublisher`, in-memory log, header validation, docs, example | roughly 0.6x: ~10-12 tasks |
| B. + shared log | Redis and JDBC `EventLog` stores, TCK, multinode IT, autoconfigure | ~+8 tasks (mirrors the tasks stores) |
| C. + push | `events/stream`, heartbeat, stdio correlation, cancel/timeout handling | ~+8 tasks; touches `clew-http`, `clew-stdio`, engine sink threading |
| D. + webhook | store, sender, HMAC, SSRF, verification, suspension | ~+12 tasks plus a security review; I would not do it before the spec is Stable |

Full A-D is roughly 2 to 2.5 times the Skills effort.

**Open questions for James:**

1. Is "SEP Final, extension Beta" enough under the stable/final rule, as with Skills, or should Events wait for
   Stable?
2. Poll-only first slice, or all three modes? Is webhook in scope at all, given the SSRF and flooding
   obligations?
3. Cancel policy: the "cancel is tasks-only" decision conflicts with stdio push, which requires honoring
   `notifications/cancelled` for `events/stream`. Does an exemption for events fit?
4. Is a shared multi-node `EventLog` (Redis/JDBC) required for the first release, or may it be documented as
   single-node?
5. Should `subscriptions/listen` be built (core, also needed for `list_changed`), or kept out?
6. Producer API: annotation plus `ClewEventPublisher`, `@EventListener` bridge for Spring events, or both?
7. Pin policy for a spec with no tags: pin an `ext-events` commit in `clew-conformance` and docs, or wait
   for a tagged release?

## Unverified

- SEP Appendix A/B contents are from a summarizing fetch, not verbatim (the SEP page is 141k characters). The
  normative wire facts above are from `events.mdx` read directly.
- Client-matrix check marks did not render in the fetched markdown; per-client mode lists come from the fetch
  summary of the matrix.
- Size estimates are judgment, not derived from a written plan.
