# Error handling

## Rules

1. Never catch `Error` or `Throwable`, and never write the same thing as a flag and a `finally`.
   An `Error` ends its thread. A `finally` may release what the thread holds (a lock, a slot, a
   map entry); it does not answer, settle or write. One exception: the outer edge of a request,
   over HTTP and stdio, may answer for an `Error`, from a `finally` and never a catch, because
   nothing further out will. Everywhere else an `Error` passes through.
2. `catch (RuntimeException)` appears only at an edge listed below.
3. Where a framework owns the edge, hand it the exception. Spring MVC owns HTTP.
4. Guard against what the MCP client controls: the bytes, headers, arguments, tokens and input
   responses it sends. Code the developer writes (schemas, patterns, expressions, mappers) fails
   at startup or fails the developer's own handler.
5. A third-party bug gets an upstream report and a line in the docs, not a workaround.
6. Anywhere else, catch one named type, only where clew does something with it: answer the
   client, retry, read back, or add the handler's name and rethrow.

## Edges

| Edge | Where | What it does |
|---|---|---|
| HTTP request thread | `ClewHttpController.run` | Hands the failure to Spring, whose `@ExceptionHandler(RequestFailure)` answers -32603 with the request's id; on a started SSE stream, `HttpResponseSink.fail` sends that -32603 as the last event. For an `Error`, a `finally` sends the same -32603 (`HttpResponseSink.end`), and the thread's uncaught exception handler logs it |
| stdio request thread | `StdioTransport.serve` | Logs, then writes the -32603 line from a `finally`. That covers an `Error` too, which the thread's uncaught exception handler logs |
| Heartbeat | Spring's `SimpleAsyncTaskScheduler`, behind the engine's `Heartbeat` | Spring logs whatever a tick throws, an `Error` included, and runs the next tick; clew has no catch of its own |
| Task thread | `TaskRunner.runAndSettle`, `settle` | The work's failure becomes the task's outcome |
| Handler plug-ins | `ToolHandlers`, `PromptHandlers`, `ResourceHandlers`, `CompletionHandlers`, `HandlerFailures.translate`, `MethodSecurityGate.permits` | The handler's failure becomes its tool error or JSON-RPC error |
| Task store plug-in | `StoreRetry.recover` | The one catch for a store failure; each caller says what it does about it |

The servlet thread, the stdio reader and the heartbeat thread have no catch of their own: Spring and
Boot own them.

## When the store throws

A fenced write is retried while the lease lasts. A claim, resume or renewal is read back to learn
whether it applied. A status update is dropped with one WARN, and counts toward the status
interval. Anything still unknown is left to the lease: it lapses, and the next search or read
takes the task over.
