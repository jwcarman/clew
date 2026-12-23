# Performance history

Measurements that settled a design question, newest first. Each entry names the benchmark, the
machine and what was decided. To compare two commits, run `benchmark.sh`. GitHub's runners are not
used: on them the same code has differed by a factor of two.

## 2026-12-19: guarded `tools/list` (M9 Task 9, Decision 19)

Question: does a guarded `tools/list` need an encoded-bytes cache (7a Decision 9's deferral)?
clew is sessionless, so every list pays every gate.

`ToolListBenchmark`, JMH average time, 3 forks x 5 iterations of 2 s after 3 warm-ups,
`-Xms1g -Xmx1g`, Liberica JDK 25.0.5.1 on an Apple M5 Max.

| Benchmark | Listed | µs/op |
|---|---|---|
| `toolsListFiftyTools` (50 nested-record tools, no gates) | 50 | 67.4 ± 1.8 |
| `toolsListFiftySimpleOpenTools` (the guarded descriptors, no gates) | 50 | 9.5 ± 0.1 |
| `toolsListTwentyFiveSimpleOpenTools` (open twin of the fifty guarded) | 25 | 5.0 ± 0.1 |
| `toolsListFiftyGuardedTools` (empty holder: each gate rebuilds the caller) | 25 | 25.0 ± 1.1 |
| `toolsListFiftyGuardedToolsLiveCaller` (caller already in the holder) | 25 | 23.5 ± 0.4 |
| `toolsListTwoHundredGuardedTools` (costliest gates, empty holder) | 200 | 141.9 ± 2.9 |

- The fifty guarded tools and their open twin now share their tool descriptors, and the setup
  fails unless the twin answers the same bytes, so 25.0 - 5.0 = 20 µs is the cost of fifty gates
  and their per-request security setup: about 0.4 µs a gate, as 7a measured.
- The two hundred have the costliest gates the smoke app has:
  `@PreAuthorize("hasAuthority('SCOPE_read') and @policy.open()")`, an `@bean` reference, and
  `@RolesAllowed` on every fourth. The caller passes all of them, so all two hundred are listed:
  the upper bound. That is about 0.7 µs a tool, gate and encoding together.
- Decision: no cache. A 200-tool guarded list costs about 0.14 ms, far below the 1 ms threshold
  and below one network round trip. The cache item is closed.

## 2026-12-19: task store write and read paths (M9 Task 9, M5 carry-overs)

No benchmark; both changes remove work rather than tune it.

- `TaskJson.write` no longer deep-copies a tree that holds no double or float node. A journal of
  strings, integers and decimals (up to `clew.tasks.max-journal-size`, 1 MiB by default) was
  allocated twice on every write; now it is scanned once and written as it is.
- `JdbcTaskStore.get` runs outside any transaction the store or the caller begins (the caller's
  is suspended), instead of in a `REQUIRES_NEW` transaction, so on a pool that hands out
  autocommit connections it is plain autocommit. A `tasks/get` poll no longer pays `setAutoCommit(false)`, the
  commit and `setAutoCommit(true)`: one statement instead of up to four round trips.
