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
  `StdioProcessIT` launches `java` from `java.home` with `java.class.path`; give it a launch-command
  seam (a system property naming the binary) first.
- AOT freezes the auto-configuration's conditions at build time (`@ConditionalOnClass`,
  `@ConditionalOnNotWebApplication`, `OnStdioWantedCondition` and `clew.stdio.enabled`), but
  `StdioOutputGuard` reads `clew.stdio.enabled` at runtime. In a native binary,
  `clew.stdio.enabled=false` at runtime would leave the transport running with the guard off, so
  logs would land on the protocol stream. Give the guard the build-time value, or document that
  the property is build-time under AOT.
- The guard's `spring.main.web-application-type=none` default property arrives at runtime, after
  AOT has chosen the context type. Check that a native binary with both modules behaves as on the
  JVM (HTTP only, one INFO line).
- `StdioOutputGuard`'s static `captured` and `LOCK` must not be initialized at build time, or the
  image would hold a build-time `FileDescriptor.out` stream. Check also that the
  `spring.factories` EPP gets constructor hints for its `DeferredLogFactory` constructor.
- The guard constructor takes a `DeferredLogFactory`: check that a native binary instantiates the
  `spring.factories` `EnvironmentPostProcessor` through that constructor.

## Behaviour to know

- The startup banner now logs on `ApplicationStartedEvent`, before the application runners, for
  every transport: the stdio runner blocks until standard input ends and then closes the context,
  so `ApplicationReadyEvent` never follows it.
- With both starters on the classpath the application is a web application: it serves HTTP only,
  and the stdout guard logs one INFO line saying stdio is off. Set
  `spring.main.web-application-type=none` to serve stdio instead. The two never run together.
- Inside a `@SpringBootTest` context the transport and the guard stay off unless
  `clew.stdio.enabled=true`; the key is the marker property Spring Boot 4.2.1's
  `SpringBootTestContextBootstrapper` adds. Test slices with their own bootstrapper (for example
  `@WebMvcTest`) add a different marker, but they are web contexts or load no clew
  auto-configuration, so stdio stays off there too.
- A stdio error for a line that never became a request omits `id` (the MCP schema's `RequestId`
  is never null); an invalid request whose id is a string or an integer gets it back. This
  changes the plan's approved Decision 6 (`id: null`) and needs James's acknowledgment.
- `StdioTransport.close()` (the bean's destroy method) closes standard input; on a JVM signal the
  process exits through the shutdown hooks even if the reader is still blocked in `read`. Closing
  the context in-process (`SpringApplication.exit`, an admin `shutdown`) does not end the
  process: closing `System.in` does not wake a `read` already blocked on fd 0, so the main thread
  waits until the client closes standard input (final review, Minor 12).
- The autoconfigure module's own tests set `clew.stdio.enabled=false` in
  `src/test/resources/application.properties`, because some of its tests start applications
  without Spring Boot's test bootstrapper.

## Final review Minors carried over

- **6. No per-request timeout over stdio.** A `clew.stdio.request-timeout` mirroring
  `clew.http.request-timeout` is new behaviour with its own error and property; it needs a plan
  decision, not a one-line fix. Until then a hung call over stdio runs until standard input ends.
- **8. `notice()` has no catch.** The engine only logs notifications and never throws; a catch
  needs a throwing engine to test and keep coverage. Mirror HTTP's `runNotification` later.
- **10. `LineReader` keeps its largest buffer.** Shrinking after a near-limit line is a small
  memory optimization (at most 4 MiB per process) with its own tests.
- **11. No cap on requests in flight.** Only the client that launched the process can flood it;
  a `clew.stdio.max-in-flight` semaphore is a new property, so it needs a decision.
- **13. Test-rule nits.** Grouping `StdioResponseSinkTest` and `StdioSettingsTest` under `@Nested`
  is a mechanical follow-up (`StdioOutputGuardTest` is now grouped). The joined-banner test is
  moot: the join was removed, since stdio and HTTP can no longer both be active.

Fixed in the fix wave: 7 (runner `@Order(LOWEST_PRECEDENCE)` and README), 9 (exhaustive
`switch`), 12 (noted above), 13 (comment on the JVM-wide handler), 14 (7a sentence dropped),
15 (javadoc on `withParamHeaders`).
