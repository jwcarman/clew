# M8 carry-overs

Items left open by M8 (the stdio transport, `clew-stdio`).

## To M9 (native)

- The stdout guard under native-image: check that `StdioOutputGuard` (an `EnvironmentPostProcessor`
  registered in `META-INF/spring.factories`) is found and run in a native binary, that its
  `FileDescriptor.out` capture and `System.setOut` redirect behave as on the JVM, and that no
  build-time initialization captures a stream early.
- `ClewStdioProperties` and `StdioSettings` binding under AOT, and the `ApplicationRunner` that
  closes the context: a native stdio binary must exit 0 when standard input ends.
- Run `clew-stdio-it`'s subprocess tests against the native binary as well as the JVM.

## Behaviour to know

- The startup banner now logs on `ApplicationStartedEvent`, before the application runners, for
  every transport: the stdio runner blocks until standard input ends and then closes the context,
  so `ApplicationReadyEvent` never follows it.
- With both starters on the classpath, stdio wins by default (`spring.main.web-application-type`
  defaults to `none`); set `clew.stdio.enabled=false` to serve HTTP instead. The banner joins the
  descriptions of every transport that contributes one.
- A stdio error for a line that never became a request (-32700, or -32600 for an invalid or
  oversized line) omits `id`, as `JsonRpcCodec` does for HTTP: the MCP schema's `RequestId` is
  never null.
- `StdioTransport.close()` (the bean's destroy method) closes standard input; on a JVM signal the
  process exits through the shutdown hooks even if the reader is still blocked in `read`.
- The autoconfigure module's own tests set `clew.stdio.enabled=false` in
  `src/test/resources/application.properties`, because `clew-stdio` is on that test classpath.
