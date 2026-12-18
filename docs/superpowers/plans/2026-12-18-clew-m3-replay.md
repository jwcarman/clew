# clew milestone 3: journaled replay — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A clew handler can call `ctx.step(...)` and `ctx.elicit(...)`. On a plain `tools/call`,
`prompts/get` or `resources/read`, an unanswered elicitation ends the round with an
`InputRequiredResult` that carries an encrypted `requestState`. The client's retry replays the
handler from its journal. Every `input-required-result-*` draft scenario that uses elicitation
passes, and it is checked in CI.

**Architecture:**
- **The journal is independent of its carrier.** `engine.replay.Round` runs one round over a
  journal and the client's `inputResponses`, and knows nothing about tokens. `Replay` connects a
  round to the `requestState` carrier: it decodes and checks the token, starts the round, and
  issues the next token. In M4 a task-store carrier reuses `Round` and `Journal` unchanged
  (design §9.3).
- **The handler context does the work.** `HandlerContext` (M2) already implements `ClewContext`,
  is bound to its thread and is created per request. It gains a `Round` and passes
  `step`/`elicit` to it. The handler classes for tools, prompts and resources start a round
  before they invoke the handler. After the invocation, they ask `Replay.settle` for the outcome
  first: the handler diverged, the round stopped for input, or the handler completed. Only then
  do they map the handler's value or exception.
- **The token is clew's own wire.** clew's protocol mapper writes the token envelope. Journal
  values (step results and elicitation answers) are user-typed, so they are already JSON trees,
  written and read by the application (binding) mapper (carry-over 5).

**Tech Stack:** unchanged from M2: Java 25, Spring Boot 4.2.1 (BOM), Jackson 3 (`tools.jackson`),
oss-parent 1.2.0, methodical 0.14.0, Specular 0.6.0, victools 5.0.0, networknt
json-schema-validator 3.0.9 (tests), `@modelcontextprotocol/conformance` 0.2.0-alpha.10. The
crypto is the JDK's own (`javax.crypto`, `AES/GCM/NoPadding`, `SecureRandom`, `MessageDigest`).
No new dependency.

**Spec:** [`docs/superpowers/specs/2026-12-17-clew-design.md`](../specs/2026-12-17-clew-design.md).
Read §8 in full, plus §2, §3, §5, §6, §7, §10 and §15. Read §9 only to see what M4 reuses.
**Roadmap:** [`2026-12-17-clew-roadmap.md`](2026-12-17-clew-roadmap.md) (row 3).
**Binding inputs:** [`2026-12-18-clew-m3-carryovers.md`](2026-12-18-clew-m3-carryovers.md). Every
item maps to a task or to "not in M3"; see the carry-over map.
**Protocol authority:** `clew-model/src/test/resources/mcp/schema.json` (MCP 2026-07-28, at the
tag commit in `SOURCE.md`). The same tag's `schema.ts` carries the `@deprecated` tags, which
`schema.json` drops. Also the scenario texts of conformance suite 0.2.0-alpha.10 (`npx
@modelcontextprotocol/conformance@0.2.0-alpha.10 list --server --spec-version 2026-07-28`, with
the descriptions in the package's `dist/index.js`).

## Spec findings that shape this plan

Read these before the Decisions. They are where the spec or the suite disagrees with the design
or with the brief.

1. **Sampling and roots are deprecated, yet four scenarios need them.** `schema.ts` at the tag
   marks `CreateMessageRequest`, `ListRootsRequest`, `Root` and the `sampling`/`roots` client
   capabilities "Deprecated as of protocol version 2026-07-28 (SEP-2577)". Design §2 lists them
   as anti-goals. Four scenarios cannot pass without them:
   - `input-required-result-basic-sampling` ("Implement a tool named
     `test_input_required_result_sampling`… `"method": "sampling/createMessage"`");
   - `basic-list-roots` (`"method": "roots/list"`);
   - `multiple-input-requests` ("Expected at least 3 inputRequests" covering elicitation,
     sampling and roots/list);
   - `capability-check`: the client declares only `sampling`, and "Server returned complete
     result; expected InputRequiredResult with sampling-only inputRequests".

   M3 keeps the anti-goal (Decision 1). These four stay expected draft failures, and James
   decides.
2. **The elicitation key is not ours to generate.** `basic-elicitation` fails with
   "inputRequests missing expected key \"user_name\"". Design §8.1 gives an elicit "a generated
   key", so the API needs a named form (Decision 3).
3. **`InputRequiredResult` is not tool-only.** `input-required-result-unsupported-methods` says:
   "Servers MUST NOT send InputRequiredResult responses on any client requests other than the
   supported ones (prompts/get, resources/read, tools/call, tasks/result)". `non-tool-request`
   requires it on `prompts/get` (Decision 2).
4. **Answers without `requestState`.** `ignore-extra-params` retries with `inputResponses` and
   **no** `requestState`, and expects a complete result ("Servers SHOULD ignore information they
   do not recognize"). `missing-input-response` sends a wrong key and no state: the server
   "SHOULD respond with a new `InputRequiredResult` re-requesting the missing information (NOT a
   JSON-RPC error)". Both are WARNING-level checks. Decision 13 honours both.
5. **A missing capability has its own error.** `MissingRequiredClientCapabilityError` is -32021,
   with `data.requiredCapabilities` a `ClientCapabilities` object, and "For HTTP, the response
   status code MUST be `400 Bad Request`". M2's `ErrorStatus` maps -32021 to 200 (Decision 22).
6. **`schema.json` has no `ElicitResult` conflict, but `clew-api` does.** The model's
   client-sent `ElicitResult` and the design's `clew-api` `ElicitResult<T>` share a name. M3 adds
   no model `ElicitResult` (Decision 23).

## Decisions (ruled by the controller under James's delegation, 2026-12-18)

The design leaves the choices below to the builder. The controller accepted every recommendation as
written on 2026-12-18; the tasks are built to them. **Decision 1 touches a design anti-goal:** it is
ruled provisionally (sampling and roots stay out of M3) and is flagged to James, who may reverse it.

1. **Sampling and roots inputs (owner: James).** *Recommendation:* not in M3. The anti-goal
   stands, because `schema.ts` deprecates both (SEP-2577).
   - `basic-sampling`, `basic-list-roots`, `multiple-input-requests` and `capability-check` stay
     in the draft baseline as "deprecated (SEP-2577): James decides".
   - If James wants them, add one task after Task 10: `ctx.sample(...)`, `ctx.listRoots()` and a
     batch call that sends several inputs in one round (the journal model already allows it).
   - *Reason:* the design forbids exactly this, and the spec deprecated it in the version clew
     targets.
2. **Where elicitation is allowed.**
   - `tools/call`, `prompts/get` and `resources/read` may return `InputRequiredResult`.
   - In `completion/complete`, `ctx.elicit` throws `IllegalStateException` ("Elicitation is not
     available in completion/complete"). The client gets -32603 and the server logs a WARN, which
     is M2's failure policy.
   - `ctx.step` works everywhere. Outside a carrier a step just runs and is never journaled.
   - *Reason:* the scenario text names exactly these methods. `tasks/result` comes in M4.
3. **The `ClewContext` API** (in `clew-api`; carry-over 2):
   ```java
   <T> T step(String name, Class<T> type, Supplier<T> work);
   <T> T step(String name, Class<T> type, Function<StepKey, T> work);
   <T> T step(String name, TypeRef<T> type, Supplier<T> work);
   <T> ElicitResult<T> elicit(String message, Class<T> type);
   <T> ElicitResult<T> elicit(String name, String message, Class<T> type);
   <T> T elicitOrThrow(String message, Class<T> type);
   <T> T elicitOrThrow(String name, String message, Class<T> type);
   ```
   - A name (for a step or an elicit) must match `[A-Za-z0-9_.-]{1,64}`, or the call throws
     `IllegalArgumentException`. This also catches a swapped name and message.
   - An unnamed elicit gets the key `elicit-<position>`.
   - Every argument is required (null → `NullPointerException`).
   - Overloads are resolved by lambda arity (`() ->` vs `key ->`). The Javadoc says to cast a
     method reference that is ambiguous.
   - *Reason:* these are the design's §8.3 signatures plus a named form, because the suite
     requires the key `user_name`.
4. **`TypeRef<T>` is Specular's** (James, 2026-12-18, replacing "clew-api's own"):
   `ClewContext.step(name, org.jwcarman.specular.TypeRef<T>, work)`. clew-api takes a public
   dependency on Specular; the engine resolves `typeRef.type()` with the binding mapper's
   `TypeFactory`. *Reason:* Specular is James's library and already on every clew app's
   classpath; one TypeRef concept, with Specular's factories (`listOf`, `mapOf`, ...). Task 2's
   clew TypeRef is removed in Task 8.
5. **`ElicitResult<T>` and the declined exception.**
   - `public sealed interface ElicitResult<T>` with nested records `Accepted<T>(T value)`,
     `Declined<T>()` and `Cancelled<T>()`.
   - `ClewElicitationDeclinedException extends ClewToolException` carries `boolean cancelled()`:
     - declined: `ToolError.of("The user declined the request").withCode("ELICITATION_DECLINED")`;
     - cancelled: `ToolError.of("The user cancelled the request").withCode("ELICITATION_CANCELLED")`.
   - In a tool it is a tool error (`isError: true`) through M1's existing path.
   - In a prompt or resource, `HandlerFailures` maps it to -32603 "Internal error", logged at
     DEBUG instead of WARN: a user's decline is not a server fault.
   - *Reason:* design §8.3 ("maps to a tool error"). Outside tools there is no spec code for it,
     and clew never invents one.
6. **`StepKey`:** `public record StepKey(String executionId, String name, int position)`.
   `value()` and `toString()` return `executionId + "/" + position + "/" + name`. *Reason:* one
   stable printable form that users pass downstream as an idempotency key (design §8.4).
7. **Execution ID:** 16 bytes from one static `SecureRandom`, base64url with no padding
   (22 characters). Created on a round that has no token, then carried in every token. *Reason:*
   128 bits unguessable, the same rule design §9.3 sets for task IDs.
8. **Where the journal lives during a round:**
   - It lives in the `Round` that the request's `HandlerContext` owns. It is confined to the
     handler's thread, as progress is: a call from another thread throws
     `IllegalStateException`.
   - `JournalEntry(int position, Kind kind, String name, String fingerprint, JsonNode value)`.
     `value == null` only for the one pending elicit, the last entry.
   - On the wire the entries are a JSON array, and the index is the position:
     `{"k":"step"|"elicit","n":name,"f":fingerprint,"v":value}`, with `v` omitted while pending.
   - *Reason:* there is no shared state, and the same journal fits a task record in M4.
9. **Fingerprint:** SHA-256, base64url with no padding.
   - Input: each field as a 4-byte big-endian length plus UTF-8 bytes, in the order
     `"clew-journal-1"`, kind, name, then the kind's own fields:
     - step: the result type's canonical form (`JavaType.toCanonical()` from the binding
       mapper);
     - elicit: the message, then the requested schema written with properties sorted (for
       example Jackson 3 `JsonNodeFeature.WRITE_PROPERTIES_SORTED` on a dedicated writer; confirm
       the name in Jackson 3.x).
   - *Reason:* a length prefix makes the encoding unambiguous, and sorted keys make it
     independent of map order (design §8.1).
10. **Step values:**
    - The work's result is written by the binding mapper (`valueToTree`) and recorded. Then it is
      read back (`treeToValue` into the `JavaType`), and the copy is returned, so the first round
      and every replay see identical values.
    - A value that will not round-trip fails on the first round as a handler failure (design
      §8.5 rule 3). `null` is recorded as JSON null.
    - If the work throws, nothing is recorded and the exception propagates (rule 4).
    - A `step` or `elicit` called inside a step's work throws `IllegalStateException` ("steps
      cannot nest").
    - *Reason:* if the first round handed out the live object, it could differ from what a
      replay sees.
11. **How a round stops:**
    - An unanswered elicit marks the round *suspended* and throws the internal
      `InputRequiredSignal`, a `RuntimeException` with no stack trace.
    - A fingerprint mismatch marks the round *diverged* and throws the -32602 `InvalidParams`.
    - Each handler class asks `Replay.settle(...)` **before** it maps the value or the
      exception, so a handler that catches and swallows either one still gets the right
      outcome. Divergence wins over suspension.
    - Once a round is suspended or diverged, every later `step` or `elicit` throws again.
    - *Reason:* user `catch (RuntimeException e)` blocks are common.
12. **Divergence** gives -32602 with the message `Replay diverged at journal entry <n>: expected
    <kind> '<name>', reached <kind> '<name>'` (the names come from code, not the client). That
    covers three cases:
    - the kind, name or fingerprint at a position differs;
    - a step is reached where the pending elicit was recorded;
    - a handler that returns normally leaves recorded entries unreached.

    *Reason:* design §8.2. Explicit failures, never silent ones.
13. **`inputResponses`:**
    - **Shape.** If present, it must be a JSON object, or the request gets -32602
      `inputResponses must be an object` (null included).
    - **The value for the key being elicited:** an object whose `action` is `accept`, `decline`
      or `cancel`.
      - `accept` needs a `content` object that satisfies the requested schema and binds to `T`.
      - Anything else gets -32602 `Invalid input response '<key>'` (key through
        `LogSafe.clientString`). That is the scenario's "JSON-RPC error" option.
    - **Other keys.** Keys for other requests are ignored. A missing key re-issues the same
      request: a new `InputRequiredResult` with the same journal and a fresh token.
    - **No `requestState`.** Answers are accepted without one too: a round with no token starts a
      fresh execution and still consumes `inputResponses` by key. The answer comes from the
      client either way, so a token-less answer gains the client nothing (finding 4).
    - *Reason:* the SEP-2322 SHOULDs the suite checks.
14. **The flat-schema rule for `elicit` types:**
    - `T` must be a record whose components are:
      - `String` → `{"type":"string"}`;
      - `boolean`/`Boolean` → `boolean`;
      - `int`, `long`, `short`, `byte`, their wrappers and `BigInteger` → `integer`;
      - `double`, `float`, their wrappers and `BigDecimal` → `number`;
      - an enum → `{"type":"string","enum":[…]}`, the values as the binding mapper writes each
        constant;
      - `List<E>` or `Set<E>` of an enum → `{"type":"array","items":{"type":"string","enum":[…]}}`;
      - `Optional` of any of these.
    - The property names are the component names. Every non-`Optional` component is in
      `required`.
    - The schema has exactly `type`, `properties` and `required`, and `required` is omitted when
      empty.
    - An accepted answer is checked against `required` and the JSON types. Then each value is
      read by the binding mapper into its component's type, and the record is built through its
      canonical constructor.
    - Shapes are computed once per class and cached. Types are not visible at startup, so a bad
      type fails the call: `IllegalArgumentException` from `ctx.elicit` naming the type and the
      component. That is a handler failure with a WARN.
    - *Reason:* one model drives both the schema and the binding, which is the design §7 lesson.
      The spec allows only top-level primitive properties.
15. **Token wire format (version 1):** `base64url-nopad(0x01 ‖ keyId[8] ‖ nonce[12] ‖
    ciphertext‖tag[16])`.
    - AES-256-GCM, a fresh random 96-bit nonce per token, and AAD = `0x01 ‖ keyId`.
    - `keyId` is the first 8 bytes of SHA-256(key).
    - The plaintext is UTF-8 JSON written by the **wire** mapper: `{"m":method, "t":target,
      "a":arguments, "p":principal (omitted when anonymous), "i":issuedAt epoch millis,
      "x":executionId, "j":journal}`.
    - No compression: compressing attacker-influenced data before encryption leaks its length.
    - *Reason:* the first byte versions the format (M6 bumps it for issuer and subject), and the
      key ID picks the key without trial decryption.
16. **Key configuration:**
    - `clew.replay.active-key` is standard base64 that must decode to exactly 32 bytes;
      `clew.replay.previous-keys` is a list in the same format.
    - Startup fails when a key is not valid base64, is not 32 bytes, is a duplicate (the active
      key repeated as a previous one, for instance), when two keys share a key ID, or when
      previous keys are set without an active key.
    - The message names the property and index (`clew.replay.previous-keys[1]`). It never echoes
      a value.
    - The docs say: generate a key with `openssl rand -base64 32`.
    - *Reason:* design §8.6 (one active key plus previous keys, from configuration). Fail fast at
      startup.
17. **No key configured: an ephemeral key made at startup** (James, 2026-12-18, replacing the
    original recommendation, -32603 at first use; startup is friendlier and gets the most
    attention).
    - If `clew.replay.active-key` is unset, the engine auto-configuration generates a random
      32-byte key when the context starts. `ReplayKeys` always has an active key at runtime.
    - It logs ONE WARN at startup, only when some registered handler takes a `ClewContext` (only
      those can elicit; a pure tools/prompts/resources app boots quietly): `No
      clew.replay.active-key is configured; using an ephemeral key. Requests waiting for input
      will not survive a restart or work across nodes. Set clew.replay.active-key (generate one
      with openssl rand -base64 32).`
    - The key ID is in the token's cleartext header, so a token whose key ID this node does not
      hold (another node's key, or an ephemeral key lost to a restart) is told apart from garbage
      without decrypting. The client still gets the same opaque -32602 `Invalid requestState` (no
      oracle). The server logs a WARN once per unknown key ID per node: `requestState was issued
      under a key this node does not have; nodes may hold different keys, or this node restarted
      with an ephemeral key; configure clew.replay.active-key.`
    - Tests and the conformance app configure a real key, so the build stays free of WARN lines.
      One autoconfigure test (WARN captured) proves the ephemeral key and its single WARN; one
      proves no WARN when no handler takes a `ClewContext`.
    - Where it lands: Task 11 (startup generation and the startup WARN; `clew.replay.active-key`
      Javadoc names the fallback), Task 7 (the unknown-key WARN), Task 13 (the conformance app
      sets a key), Task 14 (README/llms.txt: configure a key for more than one node or for
      restarts). `RequestStateCodec` (Task 4) reports "unknown key ID" as a distinct internal
      reason; its public failure stays opaque.
18. **Token errors** (all -32602):
    - **Before authentication succeeds:** any failure gets `Invalid requestState`. That covers a
      value that is not a string, is not base64url, is too short, has an unknown version or key
      ID, fails the GCM tag, or holds unparseable JSON. The reason is logged at DEBUG; the token
      is never logged, only its length. This leaves no oracle.
    - **After authentication:**
      - `requestState has expired` when `now > issuedAt + clew.replay.token-ttl` (default 10
        minutes);
      - `requestState does not match this request` when the method, target, arguments or
        principal differ.
    - GCM checks the tag itself, so clew does no constant-time comparison of its own.
    - *Reason:* an authenticated token gives away nothing new, so a distinct expiry message helps
      clients without leaking anything.
19. **Principal binding:** the token stores `RequestContext.principal()`, which is null when
    anonymous, and a retry must carry an equal principal. An anonymous token works only for an
    anonymous retry. An anonymous token is a bearer capability, and the docs say so. M6 replaces
    the name with issuer plus subject (token version 2). *Reason:* design §9.3 "Plain-call
    retries".
20. **Request binding:**
    - The token stores the method, the target (tool or prompt name, resource URI) and the
      arguments object (absent means `{}`; a resource has none).
    - The retry must carry equal values (`JsonNode.equals`), and the handler runs with them.
    - *Reason:* design §8.6 ("must match the retried request's method, target and principal").
      Equal arguments keep the replay deterministic, and a changed argument fails explicitly.
21. **The journal size cap:** `clew.replay.max-journal-size` (a `DataSize`, default `64KB`, which
    is 65,536 bytes) caps the journal's JSON in UTF-8. It is checked on every append.
    - A step over the cap: the client gets -32603, and the server logs a WARN: `The journal of
      <label> is <n> bytes, over clew.replay.max-journal-size (<cap>); make it a task or record
      smaller step results`.
    - An elicitation answer over the cap is the client's doing: -32602 `Input response '<key>'
      is too large`.
    - *Reason:* design §8.6. Internals stay off the wire.
22. **A missing elicitation capability:**
    - An elicit that must reach the client checks this request's `clientCapabilities`:
      - no `elicitation` at all → -32021 `Missing required client capability` with data
        `{"requiredCapabilities":{"elicitation":{}}}`;
      - `elicitation` with `url` but no `form` → the same, with data
        `{"requiredCapabilities":{"elicitation":{"form":{}}}}`.
    - An `elicitation: {}` with neither mode counts as form support.
    - `ErrorStatus` maps -32021 to HTTP 400.
    - A recorded answer replays without any capability check.
    - *Reason:* the schema's `MissingRequiredClientCapabilityError` and "Servers MUST NOT infer
      capabilities from prior requests".
23. **Model types:** add `InputRequiredResult(meta, resultType, inputRequests, requestState)`,
    `ElicitRequest(method, params)`, `ElicitRequestFormParams(meta, mode, message,
    requestedSchema)` and `ResultType.INPUT_REQUIRED`.
    - `mode` is omitted (`null`), as the scenario's expected JSON omits it.
    - No model `ElicitResult`. The client sends it, and the engine reads it from JSON in one
      class (`InputResponses`), so the name never clashes with `clew-api`'s `ElicitResult<T>`.
    - *Reason:* write only the direction clew sends.
24. **The clock seam:** `Replay` takes a `java.time.Clock` constructor parameter. Autoconfigure
    passes `Clock.systemUTC()`, and it is **not** a bean. Tests pass a fixed or mutable clock.
    *Reason:* expiry tests need it, and users don't.
25. **No `ClewTokenCodec` seam:** `RequestStateCodec` is an internal final class with no
    `@ConditionalOnMissingBean`. *Reason:* no real user yet (design §2 anti-goal: no seams before
    a feature needs them). A KMS-backed codec would add the seam later.
26. **Draft scenarios in CI:**
    - `run-conformance.sh` runs a second pass, `--suite draft --expected-failures
      clew-conformance/expected-failures-draft.yaml`, after the active pass. Both must pass, so
      draft regressions fail CI too.
    - The conformance app's key comes from `CLEW_REPLAY_ACTIVE_KEY` if that is set; otherwise
      the script generates one per run with `openssl rand -base64 32`. No key is committed.
    - *Reason:* the runner supports both a suite filter and a baseline, and a committed key would
      trip secret scanners.
27. **LogSafe** (carry-over 6): every client string echoed in an error or a log passes through
    `LogSafe.clientString`: an input response key, an action value, a target. A `requestState`
    value is never logged or echoed, and neither is a principal. *Reason:* M2 final review.

## Global Constraints

Carried from M2 (verbatim where possible):
- **Clean authorship (design §15).** Never open any file under `~/IdeaProjects/mocapi` or
  `~/IdeaProjects/ripcurl`, or their GitHub repos. Inputs: the MCP 2026-07-28 spec, the
  conformance suite, the design doc and this plan.
- **Protocol:** `2026-07-28` only. Implement nothing deprecated (Roots, Sampling, Logging: SEP-2577),
  handle no sessions.
- **Build:** groupId `org.jwcarman.clew`; license header owner `James Carman`, Apache 2.0; parent
  `org.jwcarman:oss-parent:1.2.0`, `java.release` 25; `spring-boot-dependencies` 4.2.1 imported.
- **Every task ends with `./mvnw -Pci clean verify` passing**, run in a **detached worktree**
  (carry-over 7: the IDE recompiles stale classes into `target/`): for example
  `git worktree add --detach ../clew-gate HEAD && (cd ../clew-gate && ./mvnw -Pci clean verify)`,
  then `git worktree remove ../clew-gate`. Expect `-Xlint:all -Werror`, Spotless, license
  headers, and `dependency:analyze` with no warnings. No new `dependency:analyze` ignore.
- **Never suppress a warning. No star imports. No fully-qualified class names in code.** Zero
  SonarCloud issues. No bean and no constructor takes more than 7 parameters.
- **Tests:** snake_case names, `@DisplayNameGeneration(ReplaceUnderscores.class)`, `@Nested`
  groups; JUnit 5 and AssertJ; no mocking frameworks; a lambda passed to `assertThatThrownBy`
  makes exactly one throwing call. Integration tests run serially (carry-over 4).
- **Pristine test output:** no WARN, ERROR or stack trace unless captured with a logback
  `ListAppender` and asserted; restore logger levels.
- **TDD:** a failing test first for every behaviour.
- **Commits:** end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never push
  unless James or the milestone authorization says so.
- **Public API (design §2):** `clew-api` and `clew-model` are the semver contract, and every other
  package says "Internal" in its `package-info.java`. A factory is `of(required fields)` plus
  copy-returning `withX(...)` withers. No two adjacent parameters of the same type where one is
  optional.
- **Seams:** `@ConditionalOnMissingBean` only on `ToolRegistry`, `ExceptionTranslators`,
  `StringConverter` and `ClewHttpSettings`. M3 adds none (Decision 25).
- **Two mappers** (carry-over 5): clew's wire mapper writes the JSON-RPC envelope, the
  `clew-model` records and the token envelope. The binding (application) mapper writes and reads
  every journal value (step results, elicitation content) and enum values in elicitation
  schemas.
- **Lean, fast:** no reflection on the request path except the first use of an elicitation type
  (cached afterwards); no locks on the request path (`ConcurrentHashMap.computeIfAbsent` for the
  shape cache is the only shared write).
- **Statelessness:** nothing outside the token carries state between rounds.
- **Spec-defined values:** every wire name and code comes from `schema.json` or the scenario
  text. Never invent one.

## Review Focus

These are the inputs a user will hit that no feature test naturally covers. Each line's test is
added to the task that owns it.

1. **A handler that catches everything around `ctx.elicit`.** Example: `try { ctx.elicit(...) }
   catch (RuntimeException e) { throw new ClewToolException("x"); }`. The response must still be
   the `InputRequiredResult`, not a tool error. *Tasks 6 and 9.*
2. **A client that resends an old token.** It resends round 1's `requestState` after round 2 has
   already run a step. The step runs again with the **same** `StepKey`, and the result is
   correct. *Tasks 6 and 12.*
3. **A step result that does not round-trip**, such as a class with a getter but no way to set
   it back. The first round fails visibly (a tool error or -32603 with a WARN). It is not an
   error that appears only when the call is replayed. *Task 6.*
4. **Key rotation.** A token issued under a key that later moves to `previous-keys` still works.
   A token whose key was removed gets `Invalid requestState`, and a garbled token gets the same
   message. *Tasks 4 and 12.*
5. **A client without elicitation support.** It gets -32021 with HTTP 400 when input is needed.
   The same client replaying a token whose answers are already recorded completes normally.
   *Tasks 7 and 9.*

## Carry-over map

| Carry-over (m3-carryovers.md) | Where |
|---|---|
| 1 Draft-suite gaps: the 10 `input-required-result-*` scenarios | Task 13. Six turn green: basic-elicitation, request-state, multi-round, non-tool-request, result-type, tampered-state. The four already passing keep passing. basic-sampling, basic-list-roots, multiple-input-requests and capability-check are **not in M3**: deprecated Sampling/Roots, James decides (Decision 1) |
| 1 `server-stateless` diagnostic tools | `test_streaming_elicitation` → Task 13 (M3). `test_missing_capability` (it needs the `sampling` capability): **not in M3**, deprecated, James decides. `test_logging_tool`: **no milestone owns it**, logging is deprecated (SEP-2577), **James decides**. Note for James: clew never sends `notifications/message`, so a no-op tool of that name would pass its check |
| 2 `ClewContext` grows `step` and `elicit` (a parameter, not a ScopedValue) | Task 8 (Decision 3); progress and cancellation unchanged |
| 3 SSE-switch latch strength | Task 9, step 6 (M3 touches `clew-http`: release on the first body write too) |
| 4 Static `SWITCHED_TO_SSE` latch | Task 9, step 6: keep integration tests serial and say so in the `TestEngines` Javadoc |
| 5 Two mappers | Decisions 10, 15; Tasks 3, 4, 6 |
| 6 `LogSafe.clientString` | Decision 27; Tasks 5, 7 |
| 7 Every gate in a detached worktree | Global Constraints; every task's verify step |
| 8 `conformance` as a required check; clew-model-tests jar deploy; GitHub Pages | **Not in M3** (James; M8; James) |

---

## File structure

This lists new and changed files only. Paths are under `src/main/java/org/jwcarman/clew/` unless
noted.

```
clew-model/      model/InputRequiredResult, ElicitRequest, ElicitRequestFormParams        (new)
                     ResultType (+INPUT_REQUIRED)                                       (changed)
clew-api/        api/ElicitResult, StepKey, TypeRef, ClewElicitationDeclinedException     (new)
                     ClewContext (+step, elicit, elicitOrThrow)                          (changed)
clew-engine/     engine/replay/  ExecutionIds, Fingerprint, JournalEntry, Journal,
                                 ReplayKeys, ReplaySettings, TokenPayload,
                                 RequestStateCodec, InvalidRequestState,
                                 ElicitationShape, ElicitationShapes, InputResponses,
                                 InputRequiredSignal, Round, Replay, ReplayRequest,
                                 package-info                                            (new)
                 engine/handler/internal/HandlerContext (+Round)                         (changed)
                 engine/handler/HandlerFailures (declined → DEBUG)                       (changed)
                 engine/tool/ToolHandlers, prompt/PromptHandlers,
                 resource/ResourceHandlers, completion/CompletionHandlers               (changed)
clew-http/       http/ErrorStatus (-32021 → 400)                                         (changed)
                 src/test/.../TestEngines, ResponseThreadingIT                           (changed)
clew-spring-boot-autoconfigure/
                 autoconfigure/ClewProperties (+Replay), ClewEngineAutoConfiguration,
                      ClewHandlerScanner (HandlerServices +Replay)                       (changed)
                 resources/META-INF/spring-configuration-metadata.json                   (changed)
                 src/test/.../ReplayIT                                                    (new)
clew-conformance/ ConformanceElicitation (new); run-conformance.sh, README.md,
                 expected-failures-draft.yaml (new)
.github/workflows/conformance.yml (openssl available; env only if needed)
README.md, llms.txt, CHANGELOG.md, docs/index.md                                         (changed)
```

---

### Task 1: Model types for `input_required`

**Files:**
- Create: `clew-model/.../model/InputRequiredResult.java`, `ElicitRequest.java`,
  `ElicitRequestFormParams.java`.
- Modify: `clew-model/.../model/ResultType.java` (add `INPUT_REQUIRED = "input_required"`).
- Test: `clew-model/src/test/java/org/jwcarman/clew/model/SchemaConformanceTest.java`,
  `FactoriesTest.java`.

**Interfaces:**
- Produces:
  - `@JsonInclude(NON_NULL) record ElicitRequestFormParams(@JsonProperty("_meta") Map<String,Object> meta, String mode, String message, Map<String,Object> requestedSchema)`
    with `static of(String message, Map<String,Object> requestedSchema)` and `withMeta(...)`.
  - `@JsonInclude(NON_NULL) record ElicitRequest(String method, ElicitRequestFormParams params)`
    with `static ElicitRequest of(ElicitRequestFormParams params)`, which sets method
    `"elicitation/create"`.
  - `@JsonInclude(NON_NULL) record InputRequiredResult(@JsonProperty("_meta") Map<String,Object> meta, String resultType, Map<String, ElicitRequest> inputRequests, String requestState)`.
    It has `static of(Map<String, ElicitRequest> inputRequests, String requestState)`, which sets
    `resultType` to `ResultType.INPUT_REQUIRED` and copies the map preserving order
    (`LinkedHashMap` → unmodifiable), plus `withMeta(...)`. Its compact constructor rejects both
    `inputRequests` and `requestState` being null (schema: "At least one … MUST be present").
    The value type is `ElicitRequest` only (Decision 1); the Javadoc says sampling and roots are
    deprecated.

- [ ] **Step 1:** Add to `SchemaConformanceTest`:
  - `input_required_result_validates_against_InputRequiredResult`: the scenario's
    `user_name` request (message `What is your name?`, schema `{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}`)
    plus `requestState` `"abc"`, validated with `SpecSchema.definition("InputRequiredResult")`
    and with each value against `ElicitRequest`;
  - `serialized_input_required_result_has_result_type_input_required` (JSON
    `resultType == "input_required"`, no `mode` key).
- [ ] **Step 2:** Add to `FactoriesTest`: `input_required_result_rejects_neither_requests_nor_state`,
  `input_required_result_keeps_request_order`, `elicit_request_of_sets_the_method`.
- [ ] **Step 3:** Run `./mvnw -pl clew-model test`. Expected: FAIL (types missing).
- [ ] **Step 4:** Implement the records and the constant.
- [ ] **Step 5:** Run `./mvnw -pl clew-model test`, then the gate in a detached worktree.
  Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `feat(model): InputRequiredResult and the elicitation request types`.

### Task 2: API value types: `ElicitResult`, `StepKey`, `TypeRef`, the declined exception

`ClewContext` itself is not touched yet (Task 8), so every module keeps compiling.

**Files:**
- Create: `clew-api/.../api/ElicitResult.java`, `StepKey.java`, `TypeRef.java`,
  `ClewElicitationDeclinedException.java`.
- Test: `clew-api/src/test/java/org/jwcarman/clew/api/ElicitResultTest.java`,
  `StepKeyTest.java`, `TypeRefTest.java`, `ClewElicitationDeclinedExceptionTest.java`.

**Interfaces:**
- Produces (Decisions 4, 5, 6):
  - `public sealed interface ElicitResult<T> permits ElicitResult.Accepted, ElicitResult.Declined, ElicitResult.Cancelled`,
    with `record Accepted<T>(T value)` (value required), `record Declined<T>()` and
    `record Cancelled<T>()`.
  - `public record StepKey(String executionId, String name, int position)`: non-null strings
    and `position >= 0`; `String value()`; `toString()` returns `value()`.
  - `public abstract class TypeRef<T>`: `protected TypeRef()` reads
    `getClass().getGenericSuperclass()`. If that is not a `ParameterizedType` whose raw type is
    `TypeRef`, it throws `IllegalStateException("TypeRef must be created with a type argument, as in new TypeRef<List<String>>() {}")`.
    It has `public final Type type()`.
  - `public class ClewElicitationDeclinedException extends ClewToolException`:
    `static ClewElicitationDeclinedException declined()`, `static ... cancelled()` and
    `boolean cancelled()`. The messages and codes are exactly those of Decision 5.

- [ ] **Step 1:** Write the tests:
  - `accepted_requires_a_value`;
  - `a_switch_over_the_three_results_compiles_without_default` (pattern-match all three);
  - `step_key_value_is_execution_position_name` (`new StepKey("abc", "charge", 2).value()` is
    `"abc/2/charge"`);
  - `step_key_rejects_negative_position`;
  - `type_ref_captures_list_of_string`;
  - `raw_type_ref_subclass_fails` (an anonymous raw subclass);
  - `declined_is_a_tool_error_with_code_ELICITATION_DECLINED`;
  - `cancelled_has_code_ELICITATION_CANCELLED`.
- [ ] **Step 2:** Run `./mvnw -pl clew-api test`. Expected: FAIL.
- [ ] **Step 3:** Implement. Each new type's Javadoc names its design section (§8.3, §8.4).
- [ ] **Step 4:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 5:** Commit `feat(api): ElicitResult, StepKey, TypeRef and ClewElicitationDeclinedException`.

### Task 3: Journal, fingerprints and execution IDs

**Files:**
- Create in `clew-engine/.../engine/replay/`: `package-info.java` (internal wording),
  `ExecutionIds.java`, `Fingerprint.java`, `JournalEntry.java`, `Journal.java`.
- Test: `clew-engine/src/test/java/org/jwcarman/clew/engine/replay/FingerprintTest.java`,
  `JournalTest.java`, `ExecutionIdsTest.java`.

**Interfaces:**
- Produces:
  - `final class ExecutionIds { static String newId(); }` (Decision 7).
  - `final class Fingerprint`:
    - `static String step(String name, String canonicalType)`;
    - `static String elicit(String name, String message, JsonNode requestedSchema)`;
    - Decision 9 encoding. The class holds one sorted-properties `ObjectWriter` made from a
      private plain `JsonMapper`. That is a canonical encoding, not a user value.
  - `record JournalEntry(int position, Kind kind, String name, String fingerprint, JsonNode value)`
    with `enum Kind { STEP, ELICIT }`. The wire names are `"step"` and `"elicit"`.
    `boolean pending()` is true for an ELICIT with a null value. `JournalEntry withValue(JsonNode)`.
  - `final class Journal` (an immutable list):
    - `static Journal empty()`;
    - `Journal append(JournalEntry)`, which requires `position == size()` and no pending entry
      before it;
    - `Journal answer(JsonNode value)`, which fills the pending last entry;
    - `Optional<JournalEntry> at(int position)`, `int size()`,
      `Optional<JournalEntry> pending()`;
    - `ArrayNode toJson(ObjectMapper wire)`;
    - `static Journal fromJson(JsonNode node)`, which throws `IllegalArgumentException` for any
      malformed entry: unknown kind, missing `n` or `f`, `v` missing on a non-final entry, or a
      pending entry that is not last;
    - `int encodedSize(ObjectMapper wire)`, the UTF-8 byte count.

- [ ] **Step 1:** Write `FingerprintTest`:
  - `same_inputs_same_fingerprint`;
  - `name_and_message_boundaries_are_unambiguous`: the pairs `("ab","c")` and `("a","bc")`
    differ;
  - `schema_key_order_does_not_matter`;
  - `step_and_elicit_with_the_same_name_differ`;
  - `result_is_43_base64url_characters`.
- [ ] **Step 2:** Write `JournalTest`:
  - `round_trips_through_json`;
  - `position_is_the_array_index`;
  - `pending_entry_omits_v`;
  - `append_after_pending_fails`;
  - `from_json_rejects_unknown_kind`;
  - `from_json_rejects_pending_not_last`;
  - `encoded_size_counts_utf8_bytes` (a value with `é` counts 2 bytes).

  And `ExecutionIdsTest`: `ids_are_22_url_safe_chars_and_differ`.
- [ ] **Step 3:** Run `./mvnw -pl clew-engine -am test -Dtest='FingerprintTest,JournalTest,ExecutionIdsTest' -Dsurefire.failIfNoSpecifiedTests=false`.
  Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `feat(engine): journal entries, fingerprints and execution ids`.

### Task 4: Keys, settings and the `requestState` codec

**Files:**
- Create in `engine/replay/`: `ReplayKeys.java`, `ReplaySettings.java`, `TokenPayload.java`,
  `RequestStateCodec.java`, `InvalidRequestState.java`.
- Test: `ReplayKeysTest.java`, `RequestStateCodecTest.java`.

**Interfaces:**
- Consumes: `Journal` (Task 3).
- Produces:
  - `final class ReplayKeys`:
    - `static ReplayKeys of(String activeBase64, List<String> previousBase64)` validates
      Decision 16 and throws `IllegalArgumentException` whose message starts with the property
      name (`clew.replay.active-key: …`, `clew.replay.previous-keys[i]: …`) and never contains
      the value;
    - `static ReplayKeys none()`, `boolean configured()`.
  - `record ReplaySettings(Duration tokenTtl, int maxJournalBytes)` requires both positive, and
    has `static final ReplaySettings DEFAULTS` = `(Duration.ofMinutes(10), 65_536)`.
  - `record TokenPayload(String method, String target, JsonNode arguments, String principal, Instant issuedAt, String executionId, Journal journal)`,
    where `principal` may be null.
  - `final class RequestStateCodec`:
    - constructor `RequestStateCodec(ReplayKeys keys, ObjectMapper wire)`;
    - `boolean canIssue()`;
    - `String encode(TokenPayload)`, which throws `IllegalStateException` when there is no key;
    - `TokenPayload decode(String token)`, which throws `InvalidRequestState` (internal,
      `RuntimeException`, with a `reason()` for the DEBUG log) for every Decision 18
      "before authentication" case.

    A `Cipher` is made per call (it is not thread-safe). The `SecureRandom` for nonces is shared
    (it is thread-safe).

- [ ] **Step 1:** Write `ReplayKeysTest`, one test per Decision 16 failure. Each asserts that
  the message starts with the property path and does not contain the key text. Add
  `accepts_32_byte_keys` and `previous_keys_without_active_fails`.
- [ ] **Step 2:** Write `RequestStateCodecTest` (`@Nested`):
  - `round_trips_a_payload` (journal, null principal, arguments);
  - `two_encodings_differ` (a fresh nonce);
  - `token_is_base64url_without_padding`;
  - `appending_text_is_rejected` (`token + "-TAMPERED"`, the scenario's exact tamper);
  - `flipping_any_byte_is_rejected` (loop over the positions);
  - `unknown_version_is_rejected`;
  - `token_from_a_previous_key_decodes`;
  - `token_from_a_removed_key_is_rejected` (Review Focus 4);
  - `empty_and_short_tokens_are_rejected`;
  - `decode_without_keys_is_rejected`;
  - `encode_without_keys_throws`.

  All rejections are the same exception type.
- [ ] **Step 3:** Run the engine tests. Expected: FAIL.
- [ ] **Step 4:** Implement (Decision 15 layout, exactly).
- [ ] **Step 5:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `feat(engine): AES-256-GCM requestState codec with key rotation`.

### Task 5: Elicitation shapes and input responses

**Files:**
- Create in `engine/replay/`: `ElicitationShape.java`, `ElicitationShapes.java`,
  `InputResponses.java`.
- Test: `ElicitationShapeTest.java`, `InputResponsesTest.java`.

**Interfaces:**
- Produces:
  - `final class ElicitationShape`:
    - `static ElicitationShape of(Class<?> type, ObjectMapper binding)` throws
      `IllegalArgumentException("<type> cannot be elicited: <component> is <type>; …")` for a
      non-record, or a component outside Decision 14;
    - `ObjectNode requestedSchema()` (do not mutate it);
    - `Object read(JsonNode content)` throws `IllegalArgumentException` when the content is not
      an object, a required property is missing, or a JSON type is wrong; a binding failure is
      wrapped. It builds the record through the canonical constructor, looked up once as a
      `MethodHandle`.
  - `final class ElicitationShapes`: `ElicitationShapes(ObjectMapper binding)`,
    `ElicitationShape shape(Class<?> type)`, cached in a `ConcurrentHashMap`.
  - `final class InputResponses`:
    - `static InputResponses parse(JsonNode params)`: absent → `none()`; present but not an
      object (null included) → `JsonRpcException.InvalidParams("inputResponses must be an object")`;
    - `static InputResponses none()`;
    - `Optional<JsonNode> get(String key)`;
    - `static Answer answer(String key, JsonNode response)` with
      `record Answer(String action, JsonNode content)`. A bad response throws
      `InvalidParams("Invalid input response '<LogSafe key>'")`: not an object, `action` not one
      of `accept`/`decline`/`cancel`, or `accept` without an object `content`.

- [ ] **Step 1:** Write `ElicitationShapeTest`:
  - `record_with_one_string_gives_the_scenario_schema`: `record Name(String name)` gives exactly
    `{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}`;
  - `boolean_component`: `record Confirm(boolean ok)` gives
    `{"type":"object","properties":{"ok":{"type":"boolean"}},"required":["ok"]}`;
  - `optional_component_is_not_required`;
  - `enum_values_come_from_the_binding_mapper` (an enum with `@JsonValue` lower-case values);
  - `enum_set_is_a_multi_select_array`;
  - `nested_record_is_rejected_naming_the_component`;
  - `list_of_string_is_rejected`;
  - `non_record_is_rejected`;
  - `read_binds_content`;
  - `read_rejects_missing_required`;
  - `read_rejects_wrong_json_type` (`{"name": 12345}`);
  - `schema_validates_against_the_spec`: each generated schema validated against
    `ElicitRequestFormParams`'s `requestedSchema` via `SpecSchema`.
- [ ] **Step 2:** Write `InputResponsesTest`:
  - `null_input_responses_is_invalid_params` (the `validate-input` scenario sends
    `inputResponses: null`);
  - `number_response_is_invalid` (`{"user_name": 12345}`);
  - `unknown_action_is_invalid`;
  - `accept_without_content_is_invalid`;
  - `decline_needs_no_content`;
  - `key_is_log_safe_in_the_message` (a key containing a newline).
- [ ] **Step 3:** Run the engine tests. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `feat(engine): flat elicitation schemas and input response parsing`.

### Task 5a: Remove in-flight request tracking (James, 2026-12-18)

James: "Just not in flights. It's not required and I think it's stupid." The base protocol lets a
receiver ignore `notifications/cancelled`, and the 2026-07-28 transport cancels a plain call when
its stream closes. That disconnect path (`RequestLifecycle` in clew-http) is per request and needs
no registry. Task cancellation (`tasks/cancel`, M4) is unaffected and stays.

**Files:**
- Delete: `clew-engine/src/main/java/org/jwcarman/clew/engine/internal/InFlightRequests.java` and
  `InFlightRequestsTest.java`.
- Modify: `ClewEngine` (no registry, no cancel lookup; `notifications/cancelled` is an accepted
  notification like any other and does nothing), `HandlerContext` (`isCancelled()` is backed by the
  request's own cancellation, the disconnect/timeout interrupt, not a registry),
  `ClewHttpController` and its tests, `ClewEngineTest`, `ClewHttpCancelIT` (keep the disconnect and
  timeout cases; replace the notification-cancels case with "a `notifications/cancelled` gets 202
  and the running call completes normally"), `CHANGELOG.md`, `llms.txt`, Javadoc that mentions the
  registry, principal-scoped cancel or M2 Decision 8.

- [ ] **Step 1:** Write the replacement tests first (red): a `notifications/cancelled` for a running
  request is answered 202 and changes nothing; disconnect still interrupts the handler and sets
  `ctx.isCancelled()`; the request timeout still does.
- [ ] **Step 2:** Remove the registry and every path that feeds or reads it. No dead code, no
  unused parameters left behind (Sonar S1172).
- [ ] **Step 3:** CHANGELOG `[Unreleased]` describes the current state only (nothing is released, so
  nothing "changes"): rewrite the cancellation bullet to say a plain call is cancelled by closing
  its stream or by `clew.http.request-timeout`, and `notifications/cancelled` is accepted and
  ignored; delete the lines about principal-scoped cancellation. No "Changed"/"Removed" entries.
  Also fold the existing `### Changed` section into `### Added` as plain statements of current
  behaviour (drop "now", "instead of", "no longer"), and drop bullets about internal test setup
  (the `without-http` surefire run), which are not user-facing. Every later task follows the same
  rule.
- [ ] **Step 4:** Gate in a detached worktree: `./mvnw -Pci clean verify` pristine;
  `clew-conformance/run-conformance.sh` exit 0, 22 passed.
- [ ] **Step 5:** Commit `refactor: drop in-flight request tracking; cancel plain calls by disconnect`.

---

### Task 6: `Round`: replay semantics

The core of design §8.2. It needs no token, transport or Spring.

**Files:**
- Create in `engine/replay/`: `Round.java`, `InputRequiredSignal.java`.
- Test: `RoundTest.java`.

**Interfaces:**
- Consumes: Tasks 2, 3 and 5.
- Produces:
  - `final class InputRequiredSignal extends RuntimeException`: `super(null, null, false, false)`
    (no stack trace, not suppressible).
  - `final class Round`:
    - `record Services(ElicitationShapes shapes, ObjectMapper binding, ObjectMapper wire, ReplaySettings settings)`;
    - `Round(Services services, String executionId, Journal recorded, InputResponses responses, ObjectNode clientCapabilities)`,
      where `clientCapabilities` is null for an ephemeral round;
    - `static Round ephemeral(Services services, String method)`, whose elicit throws
      `IllegalStateException("Elicitation is not available in " + method)` (Decision 2);
    - `String executionId()`;
    - `<T> T step(String name, Type type, Function<StepKey, T> work)`;
    - `<T> ElicitResult<T> elicit(String name, String message, Class<T> type)`, where a null
      `name` means `elicit-<position>`;
    - `boolean suspended()`, `Optional<JsonRpcException> divergence()`, `Journal journal()`;
    - `Optional<PendingInput> pendingInput()`, with
      `record PendingInput(String key, ElicitRequest request)`;
    - `void requireFullyReplayed()`, which throws the divergence for unreached entries
      (Decision 12);
    - `Optional<JsonRpcException> overCap()`, set when a step crossed the cap (Decision 21).
  - Rules (Decisions 8–14, 21, 22), checked in this order at each call:
    1. If the round is already suspended or diverged, rethrow that signal or exception.
    2. Validate the name.
    3. Check nesting (a call inside a step's work throws `IllegalStateException`).
    4. Compare with the recorded entry at this position: kind, name and fingerprint must match,
       or the round diverges.
    5. A recorded step returns `treeToValue`.
    6. A recorded answered elicit returns its `ElicitResult`.
    7. The pending entry, or a fresh elicit, looks up `responses.get(key)`:
       - present: parse, bind, record and return;
       - absent: check the capability (-32021, Decision 22), set the pending input, suspend and
         throw the signal.
    8. A fresh step runs the work with `new StepKey(executionId, name, position)`, then records
       and round-trips the value (Decision 10), then checks the cap.

- [ ] **Step 1:** Write `RoundTest` (`@Nested` per area):
  - **Steps:**
    - `fresh_step_runs_and_records`;
    - `recorded_step_does_not_run` (the work throws if called);
    - `step_returns_round_tripped_copy` (an identity-different but equal record);
    - `throwing_step_records_nothing`;
    - `unserializable_step_result_fails_on_first_round` (Review Focus 3);
    - `null_step_result_replays_as_null`;
    - `step_key_is_stable_across_rounds` (two rounds with the same execution ID and journal give
      equal `StepKey`s; Review Focus 2);
    - `nested_step_throws`.
  - **Elicit:**
    - `fresh_elicit_without_response_suspends` (`pendingInput()` has the key `user_name` and
      the schema of Task 5's `Name`);
    - `fresh_elicit_with_response_completes` (no token, finding 4);
    - `pending_elicit_answered_by_response_records_accept`;
    - `decline_and_cancel_are_recorded_and_replayed`;
    - `missing_key_suspends_again_with_same_request`;
    - `extra_keys_are_ignored`;
    - `invalid_answer_is_invalid_params`;
    - `unnamed_elicit_key_is_elicit_dash_position`;
    - `ephemeral_round_elicit_throws`;
    - `elicit_inside_step_throws`.
  - **Capability:**
    - `no_elicitation_capability_is_32021_with_required_capabilities`;
    - `url_only_requires_form`;
    - `empty_elicitation_object_means_form`;
    - `recorded_answer_replays_without_capability` (Review Focus 5).
  - **Divergence:**
    - `different_step_name_diverges` (the message names the entry and both names);
    - `different_result_type_diverges`;
    - `different_elicit_message_diverges`;
    - `unreached_entries_diverge_on_require_fully_replayed`.
  - **Swallowing:**
    - `call_after_suspension_rethrows`;
    - `swallowed_signal_still_reports_suspended` (Review Focus 1, round level).
  - **Cap:**
    - `step_over_cap_sets_over_cap` (cap 100 bytes);
    - `answer_over_cap_is_invalid_params_too_large`.
- [ ] **Step 2:** Run `RoundTest`. Expected: FAIL.
- [ ] **Step 3:** Implement `Round` with the rule order above. The logic is the replay
  algorithm, so mutation testing should see every branch killed. Check the PIT report for
  `engine.replay` in step 4.
- [ ] **Step 4:** Run the gate in a detached worktree, plus a PIT run scoped to
  `org.jwcarman.clew.engine.replay.*` (oss-parent's PIT plugin; read `~/CLAUDE-mutation-testing.md`
  for the invocation). Expected: BUILD SUCCESS; no surviving mutant in `Round` without a
  written reason in the task report.
- [ ] **Step 5:** Commit `feat(engine): replay rounds over a journal`.

### Task 7: `Replay`: the `requestState` carrier

**Files:**
- Create in `engine/replay/`: `Replay.java`, `ReplayRequest.java`.
- Test: `ReplayTest.java`.

**Interfaces:**
- Consumes: Tasks 4 and 6.
- Produces:
  - `record ReplayRequest(String method, String target, JsonNode arguments, JsonNode params)`.
    The handler class builds it after its own validation; `arguments` is never null (`{}` when
    absent).
  - `final class Replay`, with `Replay(RequestStateCodec codec, Round.Services services, Clock clock)`
    (the settings come from `services.settings()`):
    - `Round begin(ReplayRequest request, RequestContext ctx)`:
      - parse `requestState` (it must be a string if present, else `Invalid requestState`);
      - decode it and check expiry, then method, target, arguments and principal
        (Decisions 18–20);
      - parse `inputResponses` (Task 5);
      - build the round, with a new execution ID and an empty journal when there is no token.

      Every rejection is `JsonRpcException.InvalidParams` with the exact Decision 18 messages,
      and the reason is logged at DEBUG through `LogSafe`.
    - `Round ephemeral(String method)`.
    - `Optional<JsonNode> settle(Round round, ReplayRequest request, RequestContext ctx, String label)`:
      - divergence present → throw it;
      - over the cap → WARN (Decision 21 text) and throw -32603;
      - suspended → `Optional.of(inputRequired(...))`;
      - otherwise `Optional.empty()`.
    - The private `inputRequired(...)` builds
      `InputRequiredResult.of(Map.of(key, request), token)` and writes it with the wire mapper.
      The token is `TokenPayload(method, target, arguments, principal, clock.instant(),
      executionId, round.journal())`. When `!codec.canIssue()`, it WARNs (Decision 17 text) and
      throws -32603.

- [ ] **Step 1:** Write `ReplayTest` with a mutable test clock:
  - `first_round_without_state_gets_a_fresh_execution`;
  - `suspended_round_returns_input_required_with_request_state`: JSON has
    `resultType: "input_required"`, `inputRequests.user_name.method == "elicitation/create"`,
    and `requestState` is a string;
  - `retry_with_state_and_answer_completes_and_keeps_execution_id`;
  - `second_round_state_differs_from_first` (`multi-round` asserts `requestState !==` the
    previous one);
  - `expired_state_is_rejected` (advance the clock by 10 minutes and 1 ms);
  - `state_at_exactly_ttl_is_accepted`;
  - `different_tool_name_is_rejected`;
  - `different_method_is_rejected`;
  - `different_arguments_are_rejected`;
  - `authenticated_retry_of_anonymous_state_is_rejected`;
  - `other_principal_is_rejected`;
  - `tampered_state_is_invalid_request_state` (the scenario's `-TAMPERED` suffix);
  - `non_string_state_is_invalid_request_state`;
  - `state_without_keys_is_invalid_request_state`;
  - `suspension_without_keys_is_internal_error_with_one_warn` (captured);
  - `over_cap_is_internal_error_with_make_it_a_task_warn` (captured);
  - `no_message_echoes_the_token_or_principal`.
- [ ] **Step 2:** Run `ReplayTest`. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 5:** Commit `feat(engine): requestState carrier with request and principal binding`.

### Task 8: `ClewContext.step` and `elicit`

**Files:**
- Modify: `clew-api/.../api/ClewContext.java` (Decision 3 methods, with Javadoc for the design
  §8.5 rules 1–4 and the token-replay note: "tokens are not single-use; use the StepKey").
- Modify: `clew-engine/.../handler/internal/HandlerContext.java`. The constructor gains a
  final `Round round` parameter (5 parameters).
- Modify: `ToolHandlers`, `PromptHandlers`, `ResourceHandlers` and `CompletionHandlers`. Each
  constructor gains a final `Replay replay` parameter (at most 6), and each passes
  `replay.ephemeral(<its method>)` to `HandlerContext` for now, which Tasks 9 and 10 replace.
  `ClewHandlerScanner` passes a temporary `Replay` built from `ReplayKeys.none()`,
  `ReplaySettings.DEFAULTS`, the wire and binding mappers and `Clock.systemUTC()`; Task 11
  replaces it with the bean.
- Modify: `HandlerFailures.java`: a `ClewElicitationDeclinedException` gives -32603 and is
  logged at DEBUG (Decision 5).
- Test: `HandlerContextTest.java`, `HandlerFailuresTest.java`.

**Interfaces:**
- Consumes: `Round` (Task 6).
- Produces: `HandlerContext` implements every `ClewContext` method:
  - `step(name, Class, Supplier)` → `round.step(name, type, key -> work.get())`;
  - `step(name, TypeRef, Supplier)` passes `typeRef.type()`;
  - `elicitOrThrow` returns `Accepted.value()`, or throws
    `ClewElicitationDeclinedException.declined()`/`.cancelled()`.

  Each method first checks the owner thread, as `progress` does
  (`IllegalStateException("ClewContext.step must be called on the handler's own thread")`).

- [ ] **Step 1:** Add to `HandlerContextTest`:
  - `step_from_another_thread_throws`;
  - `elicit_from_another_thread_throws`;
  - `elicit_or_throw_returns_accepted_value`;
  - `elicit_or_throw_declined_throws_declined`;
  - `elicit_or_throw_cancelled_throws_cancelled`;
  - `type_ref_step_round_trips_a_list_of_records`;
  - `function_step_receives_the_step_key`;
  - `bad_name_is_illegal_argument` (`"has space"`, and 65 characters).

  Add to `HandlerFailuresTest`: `declined_in_a_prompt_is_internal_error_logged_at_debug_not_warn`.
- [ ] **Step 2:** Run the engine tests. Expected: FAIL (compile errors first).
- [ ] **Step 3:** Implement and update the callers.
- [ ] **Step 4:** Run the gate in a detached worktree. Expected: BUILD SUCCESS; the existing
  progress and cancel tests are unchanged.
- [ ] **Step 5:** Commit `feat(api): ClewContext.step and elicit`.

### Task 9: `tools/call` returns `InputRequiredResult`

**Files:**
- Modify: `engine/tool/ToolHandlers.java` (it holds `Replay` since Task 8). `call` builds `ReplayRequest.of("tools/call", name, arguments, params)`, then
  `replay.begin`, and creates `HandlerContext` with the round. `execute` calls `replay.settle`
  first on **both** the normal and the exception path (Decision 11), then
  `round.requireFullyReplayed()` on a normal return.
- Modify: `clew-http/.../ErrorStatus.java`: `MISSING_REQUIRED_CLIENT_CAPABILITY` → 400, with the
  Javadoc updated.
- Modify: `clew-http/src/test/.../TestEngines.java` and `ResponseThreadingIT.java`
  (carry-overs 3, 4). Tests that need a key build their own `Replay`; the scanner keeps Task 8's
  temporary one until Task 11.
- Test: `ToolHandlersTest.java`, `ErrorStatusTest.java`, `ClewHttpControllerTest.java`.

**Interfaces:**
- Consumes: `Replay` (Task 7) and `HandlerContext` (Task 8).
- Produces: the `tools/call` behaviour that Tasks 12 and 13 rely on.

- [ ] **Step 1:** Add to `ToolHandlersTest` (`@Nested Replay`; a `Replay` with a test key and
  clock):
  - `elicit_without_answer_returns_input_required`;
  - `retry_with_state_and_answer_returns_call_tool_result`;
  - `swallowed_signal_still_returns_input_required` (Review Focus 1: the tool catches
    `RuntimeException` and throws `ClewToolException`);
  - `diverged_replay_is_32602_even_if_the_tool_catches_it`;
  - `declined_elicit_or_throw_is_a_tool_error_with_is_error_true`;
  - `progress_then_elicit_ends_with_input_required_as_the_last_event` (the SSE path).
- [ ] **Step 2:** Add to `ErrorStatusTest`: `missing_capability_is_400`. Add to
  `ClewHttpControllerTest`: `elicit_without_capability_is_http_400_with_32021_and_required_capabilities`
  (Review Focus 5).
- [ ] **Step 3:** Run `./mvnw -pl clew-http -am test`. Expected: FAIL.
- [ ] **Step 4:** Implement.
- [ ] **Step 5:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Carry-overs 3 and 4:
  - In `TestEngines`, also release `SWITCHED_TO_SSE` on the first body write (the first
    `emitter.send`), whichever comes first, and keep the header-write release.
  - Add a sentence to the latch's Javadoc: integration tests in `clew-http` run serially
    (failsafe's default; do not enable parallel forks); the latch is static for that reason.
  - Run `./mvnw -pl clew-http -am verify`. Expected: PASS.
- [ ] **Step 7:** Commit `feat(engine): tools/call asks for input with InputRequiredResult`.

### Task 10: Prompts and resources ask for input; completions do not

**Files:**
- Modify:
  - `engine/prompt/PromptHandlers.java`: `ReplayRequest.of("prompts/get", name, arguments, params)`,
    then `replay.begin`, with settle-first.
  - `engine/resource/ResourceHandlers.java`: the same; target = uri, arguments `{}`.
  - `engine/completion/CompletionHandlers.java`: keeps `replay.ephemeral("completion/complete")`
    from Task 8 (tests only).
- Test: `PromptHandlersTest.java`, `ResourceHandlersTest.java`, `CompletionHandlersTest.java`.

**Interfaces:**
- Consumes: Tasks 7 and 8. Uses the same settle-first order as Task 9.

- [ ] **Step 1:** Write the tests:
  - `prompt_elicit_returns_input_required` (key `user_context`, message `What context should
    the prompt use?`, schema `{context: string, required}`; finding 3);
  - `prompt_retry_without_arguments_matches_original_without_arguments`;
  - `prompt_retry_returns_get_prompt_result_with_messages`;
  - `resource_elicit_returns_input_required_and_retry_reads`;
  - `resource_state_for_other_uri_is_rejected`;
  - `completion_elicit_is_internal_error_with_warn` (captured);
  - `completion_step_runs`;
  - `tools_list_and_prompts_list_never_return_input_required` (the `unsupported-methods`
    scenario).
- [ ] **Step 2:** Run the engine tests. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 5:** Commit `feat(engine): prompts and resources ask for input; completions cannot`.

### Task 11: Configuration: keys, TTL, size cap

**Files:**
- Modify: `autoconfigure/ClewProperties.java`. Add `@DefaultValue Replay replay` and
  `record Replay(String activeKey, @DefaultValue List<String> previousKeys, @DefaultValue("10m") Duration tokenTtl, @DefaultValue("64KB") DataSize maxJournalSize)`.
  The compact constructor rejects a non-positive TTL or size, and a size over
  `Integer.MAX_VALUE`, naming the property. Key validation stays in `ReplayKeys` (one rule,
  one source, as in M2 Decision 17).
- Modify: `ClewEngineAutoConfiguration.java`. Add the beans `clewReplayKeys` (`ReplayKeys.of`,
  or `none()` when `activeKey` is unset and `previousKeys` is empty) and `clewReplay`.
  `clewReplay` builds `ReplaySettings`, a `RequestStateCodec` with `WIRE`, and
  `Round.Services(new ElicitationShapes(binding), binding, WIRE, settings)`, then
  `new Replay(codec, services, Clock.systemUTC())`. `ClewHandlerScanner.HandlerServices` gains `Replay replay` (7
  components). No `@ConditionalOnMissingBean`. Update the class Javadoc's mapper paragraph:
  journal values use the binding mapper, and the token envelope uses the wire mapper.
- Modify: `META-INF/spring-configuration-metadata.json` (the four properties, with
  descriptions and defaults).
- Test: `ClewPropertiesTest.java`, `ClewConfigurationMetadataTest.java`, and a new
  `ReplayConfigurationTest.java` (`ApplicationContextRunner`).

**Interfaces:**
- Produces: the properties `clew.replay.active-key`, `clew.replay.previous-keys`,
  `clew.replay.token-ttl` and `clew.replay.max-journal-size`, and a `Replay` bean.

- [ ] **Step 1:** Write `ReplayConfigurationTest`:
  - `no_key_starts_and_steps_work`;
  - `bad_base64_fails_startup_naming_the_property_without_the_value`;
  - `short_key_fails_startup`;
  - `duplicate_key_fails_startup`;
  - `previous_without_active_fails_startup`;
  - `valid_keys_start`;
  - `ttl_and_size_bind` (`token-ttl=2m`, `max-journal-size=32KB` → 32,768).

  Each startup failure's root cause message starts with `clew.replay.`. Extend the metadata
  test for the four keys.
- [ ] **Step 2:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am test`. Expected: FAIL.
- [ ] **Step 3:** Implement. Replace Task 9's temporary `Replay` in the scanner.
- [ ] **Step 4:** Run the gate in a detached worktree (both surefire executions, the
  `without-http` one included). Expected: BUILD SUCCESS.
- [ ] **Step 5:** Commit `feat(autoconfigure): replay keys, token TTL and journal cap`.

### Task 11a: Startup banner (James, 2026-12-18)

A clew server boots silently today (no INFO line in main code). Like mocapi's startup banner, log
a one-shot summary when the application is ready.

**Files:**
- Create: `clew-spring-boot-autoconfigure/src/main/java/org/jwcarman/clew/autoconfigure/ClewStartupBanner.java`
  (an `ApplicationListener<ApplicationReadyEvent>` bean, or `SmartInitializingSingleton` if the
  ready event is unavailable without HTTP), its test, `ClewProperties` (`clew.banner.enabled`,
  default true), `CHANGELOG.md`, `llms.txt`.

- [ ] **Step 1 (tests first):** with a context that registers two tools, a prompt, a resource, a
  template and a completion, the banner is one INFO log event containing: a small ASCII `clew`
  block; the clew version (from the jar manifest, "dev" when absent) and `MCP 2026-07-28`; the
  transport and endpoint path when clew-http is present, and "engine only" without it (the
  `without-http` surefire run covers this); the count of each primitive (zero counts shown as
  0), and for each primitive with 10 or fewer entries its names in registration order, e.g.
  `tools 3 (get-weather, search, convert)`; above 10, the count only; the replay key status: "N keys configured" (count only, never a value or key ID) or
  "ephemeral key". `clew.banner.enabled=false` logs nothing. The banner is a single log call, so
  lines from other threads cannot interleave.
- [ ] **Step 2:** the ephemeral-key WARN of Decision 17 stays its own WARN event (logged by the
  replay configuration, Task 11), not part of the INFO banner, so WARN filters still see it.
- [ ] **Step 3:** each handler registration logs one DEBUG line in the scanner:
  `Registered <kind> '<name>' → <Bean>.<method>` (the M2 `HandlerMethod.describe` subject).
  DEBUG, so large servers stay quiet by default; INFO would flood the log.
- [ ] **Step 4:** later milestones add their lines (task store M4, Redis M5, OAuth2 M6,
  observability M7); give the banner a small internal list of lines so they add one each,
  with no optional-starter class lookups now.
- [ ] **Step 5:** CHANGELOG (current behaviour only), llms.txt; gate in a detached worktree;
  commit `feat(autoconfigure): startup banner`.

---

### Task 12: End-to-end replay over HTTP

The design §14 replay tests, run against the real starter stack.

**Files:**
- Create: `clew-spring-boot-autoconfigure/src/test/java/org/jwcarman/clew/autoconfigure/ReplayIT.java`
  (`@SpringBootTest(webEnvironment = RANDOM_PORT)`, Java `HttpClient`, a test key set through
  `@DynamicPropertySource` from `SecureRandom` bytes, test tools in a nested `@TestConfiguration`).

- [ ] **Step 1:** Write `ReplayIT`. Each test drives full JSON-RPC over HTTP with the required
  headers:
  - `two_round_elicitation_completes`;
  - `three_round_multi_step_completes_with_distinct_states`;
  - `old_token_replay_reuses_the_step_key`: a tool records `StepKey.value()` in a test-scoped
    list; round 1's token is resent after round 2, and both runs of the step saw the same key
    (Review Focus 2);
  - `tampered_token_is_32602_http_200`;
  - `key_rotation_keeps_tokens_valid`: start a second context with the old key moved to
    `previous-keys` and a new active key. The round-1 token from the first context completes on
    the second (Review Focus 4);
  - `journal_over_cap_is_32603` (`max-journal-size=1KB`, a step returning 2 KB);
  - `drift_is_32602` (a tool whose step name depends on a static counter);
  - `no_capability_is_400_32021`.
- [ ] **Step 2:** Run `./mvnw -pl clew-spring-boot-autoconfigure -am verify`. Expected: PASS.
  These tests pin behaviour already built; if one fails, fix the owning task's code, not the
  test.
- [ ] **Step 3:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 4:** Commit `test: end-to-end journaled replay over HTTP`.

### Task 13: Conformance: elicitation scenarios and the draft gate

**Files:**
- Create: `clew-conformance/.../conformance/ConformanceElicitation.java` and
  `clew-conformance/expected-failures-draft.yaml`.
- Modify: `clew-conformance/run-conformance.sh`, `clew-conformance/README.md`,
  `.github/workflows/conformance.yml` (only if openssl is missing on the runner; `ubuntu-latest`
  has it).

**Interfaces:**
- Produces these beans (records nested in the class), each answering per the scenario texts:
  - `test_input_required_result_elicitation`: `elicit("user_name", "What is your name?",
    Name.class)` → `"Hello, <name>!"`. Also used by `missing-input-response`, `result-type`,
    `ignore-extra-params` and `validate-input`.
  - `test_input_required_result_request_state`: `elicit("confirm", "Please confirm",
    Confirm.class)` → text containing `state-ok` ("The text content MUST include the word
    \"state-ok\"").
  - `test_input_required_result_multi_round`: `elicit("step1", "Step 1: What is your name?",
    Name.class)`, then `elicit("step2", "Step 2: What is your favorite color?", Color.class)`
    (`record Color(String color)`) → text.
  - `test_input_required_result_tampered_state`: `elicit("confirm", "Please confirm",
    Confirm.class)` → text.
  - `test_streaming_elicitation` (server-stateless, carry-over 1): `elicit(...)` → text.
  - The prompt `test_input_required_result_prompt`: `elicit("user_context", "What context should
    the prompt use?", Context.class)` → `PromptMessage` text with the context.
  - Not implemented: the sampling and roots tools, `test_input_required_result_capabilities`,
    `test_missing_capability` and `test_logging_tool` (Decision 1, carry-over 1).

- [ ] **Step 1:** `run-conformance.sh`:
  - export `CLEW_REPLAY_ACTIVE_KEY="${CLEW_REPLAY_ACTIVE_KEY:-$(openssl rand -base64 32)}"`
    before starting the app (Spring relaxed binding maps it to `clew.replay.active-key`);
  - after the active pass, run `--suite draft --expected-failures
    clew-conformance/expected-failures-draft.yaml`;
  - exit non-zero if either pass fails, reporting both statuses.
- [ ] **Step 2:** Write `expected-failures-draft.yaml`, with the same header as the active file,
  each entry commented with its owner:
  - `input-required-result-basic-sampling`, `input-required-result-basic-list-roots`,
    `input-required-result-multiple-input-requests`, `input-required-result-capability-check`:
    "deprecated Sampling/Roots (SEP-2577), James decides";
  - `server-stateless`: "test_missing_capability needs sampling (deprecated); test_logging_tool:
    logging deprecated, James decides".

  Run the draft suite once to confirm that this is exactly the failing set. If any other
  scenario fails, fix it, or stop and report it; never list an unexplained failure.
- [ ] **Step 3:** Implement `ConformanceElicitation`. Run `clew-conformance/run-conformance.sh`.
  Expected: exit 0. In the draft output, these pass:
  - `input-required-result-basic-elicitation`, `-request-state`, `-multi-round`,
    `-non-tool-request`, `-result-type` and `-tampered-state`;
  - `-missing-input-response`, `-ignore-extra-params`, `-validate-input` and
    `-unsupported-methods`, with no WARNING;
  - `server-stateless`'s `sep-2575-http-server-no-independent-requests-on-stream`.
- [ ] **Step 4:** README: update "Known draft-suite gaps" to the new baseline and describe the
  draft pass, the key environment variable, and how to run the app standalone
  (`CLEW_REPLAY_ACTIVE_KEY=$(openssl rand -base64 32) java -jar …`).
- [ ] **Step 5:** Run the gate in a detached worktree. Expected: BUILD SUCCESS.
- [ ] **Step 6:** Commit `test(conformance): elicitation through input_required; draft suite gated`.

### Task 14: Milestone gate

**Files:**
- Modify: `CHANGELOG.md`, `llms.txt`, `README.md`, `docs/index.md`, `clew-conformance/README.md`,
  and any Javadoc that still promises M3 work (for example `ClewContext`'s "arrive in M3").

- [ ] **Step 1:** Run `grep -rn -i "milestone 3\|later milestone\|planned for\|still to come" --include='*.java' --include='*.md' --include='*.txt' --include='*.yaml' . | grep -v docs/superpowers | grep -v target`.
  Reword every hit to match what shipped.
- [ ] **Step 2:** CHANGELOG `[Unreleased]`, under Added:
  - the model types;
  - `ctx.step`, `ctx.elicit` and `elicitOrThrow`, `ElicitResult`, `StepKey`, `TypeRef` and
    `ClewElicitationDeclinedException`;
  - `requestState` (AES-256-GCM, key rotation, 10-minute TTL, 64 KiB cap);
  - the four `clew.replay.*` properties.

  Under Changed: -32021 is now HTTP 400.
- [ ] **Step 3:** `llms.txt`: one rule line each for steps (determinism, `StepKey` for side
  effects, JSON-serializable results, nesting not allowed), elicitation (flat records,
  named keys, tools, prompts and resources only, -32021 without the capability), and keys
  (`openssl rand -base64 32`, every node shares them, tokens are not single-use). README and
  `docs/index.md` status lines: elicitation and steps work; durable tasks are still to come.
- [ ] **Step 4:** Run `./mvnw -Pci clean verify` in a detached worktree. Expected: BUILD
  SUCCESS, pristine output.
- [ ] **Step 5:** Run `clew-conformance/run-conformance.sh`. Expected: exit 0 for both passes,
  with the draft baseline exactly Task 13's list.
- [ ] **Step 6:** Commit `docs: milestone 3 journaled replay`. The CI gate is the `Conformance`
  job, green on the branch's pull request.

---

## Out of scope for M3

These come later (see the roadmap). Add no extension points for them now:
- sampling and roots input requests, and several inputs in one round (Decision 1, James);
- `test_logging_tool` and any logging (deprecated, SEP-2577; James);
- tasks, `tasks/result`, the task-store journal carrier, `@ClewTask` (M4);
- issuer and subject identity, `ClewIdentity`, and token version 2 (M6);
- AOT hints for step result and elicitation types, build-time elicitation schemas, Micrometer
  step observations (M7);
- URL-mode elicitation; titles and descriptions in elicitation schemas; a replaceable token
  codec or KMS keys (Decision 25);
- making `conformance` a required check (James), deploying the clew-model-tests jar (M8),
  enabling GitHub Pages (James).
