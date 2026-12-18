# Milestone 5 carry-overs

Items the M5 reviews deferred, each with where it belongs.

## Performance (M8 profiling pass)

- `TaskJson` deep-copies every tree on every write to normalise floats. A journal write (up to
  1 MiB) therefore allocates twice. Skip the copy when the tree holds no float nodes.
- `JdbcTaskStore` runs reads (`get`) in a `REQUIRES_NEW` transaction. Every `tasks/get` poll pays
  the extra round trips. Consider read-only or plain autocommit reads.

## Behaviour

- A status report dropped inside `clew.tasks.status-interval` is never written if no later report
  arrives, so a long step can show a stale status. A heartbeat-time flush of the latest unwritten
  report would close it.
- Accepted race: a node reads a task with no lease, then claims it. In that gap another node
  claims it, runs it, and loses its lease. The claim then accepts the expired lease, so a
  FAIL-policy task is replayed once. A full lease duration has to pass inside one read-to-claim
  gap for this to happen.

## Hygiene

- `RedisTaskFields` keeps a `catch (RuntimeException)` wrapper ("Cannot rebuild the task from its
  fields"). JDBC proved the same wrapper unreachable and removed it. Check Redis the same way.
- Add a `TaskJsonTest` for NaN and Infinity before 1.0. Jackson quotes them, so they round-trip as
  strings.
- Note in the JDBC package docs that MySQL's `useAffectedRows=true` would make no-op updates report
  zero rows. No operation issues a no-op update today.
