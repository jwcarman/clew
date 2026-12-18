# Milestone 4 carry-overs (from the M4 reviews)

For milestone 5 (Redis and multi-node):
- `clew.tasks.max-active` cap (total or per principal), checked before `store.create`; today task count and concurrency are unbounded (documented).
- A task orphaned when `runner.start` throws after `create` (runner closed at shutdown) lingers until its ttl in a durable store; settle it failed in a catch.
- An `Error` in the heartbeat ends `scheduleWithFixedDelay` silently; leases stop renewing on that node.
- Throttle status-message store updates from progress for networked stores.
- A `failed` task could carry a diagnostic `statusMessage` (SEP-2663 SHOULD).
- Multi-node tests: takeover at the first unfinished step, cancel seen on the lease holder's heartbeat, exactly-once resume, foreign-principal isolation across nodes.

For milestone 6 (OAuth2): issuer+subject identity replaces the principal name for task ownership; decide whether task handlers get a `ClewIdentity` (design §9.3) — today they see no identity at all.

Deferred minors (cosmetic or test-only):
- GetTaskResult copies maps in its compact constructor; TaskModelTest lambda hoists and null/wrong-status payload tests.
- ReplayTest `over_the_cap_wins_over_a_handoff` → `an_over_cap_round_never_hands_off`; `Journal.node` uses `JsonNodeFactory.instance`.
- ToolHandlersTaskTest: `@AfterEach` no-WARN check; required tool with a declaring client; legacy `task` param with a declaring client; replayed step before the handoff; `workFor` instanceof check.
- Autoconfig tests: heartbeat executor shutdown and thread names; `containsSingleton("clewTaskHeartbeat")` false without task tools; banner assertion on the row prefix; a scanner-level test of the custom-schema flag.
- `@Nested` in InMemoryTaskStoreTest, TaskRequestTest, TaskIdsTest, ClewHandlerScannerTaskTest; TaskConfigurationTest `leasedTo` uses `Instant.now()`.
- Journal append / recorder O(n²) reference copies (fine at 1 MiB).
- Inspector CLI sends legacy `initialize` without a version header (→ -32020); 1.0 hardening.
