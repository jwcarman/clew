# Native Image

A clew application builds as a GraalVM native image, over HTTP and over stdio. CI runs six legs
every week and on demand (Liberica NIK 25), not on pull requests or pushes: the conformance app,
against which the full MCP conformance suite runs; a secured app with OAuth2, method security,
validation, prompts, tasks and Actuator, once on JDBC and once on Redis; a stdio app, driven as a
subprocess; clew everything, whose HTTP and stdio images run the same tests as its JVM build; and
the events example, once on each of its four stores.

Contributors run the same six legs with `./native-acceptance.sh`. It installs Liberica NIK 25 and
Node.js LTS with [mise](https://mise.jdx.dev) (never touching your mise config), builds the images,
runs each against its tests (the redis and events legs start containers, which needs Docker)
and prints a table of results, test counts, build times and binary sizes. On Linux, the
`everything` leg then starts each of its two apps three times on the JVM (`java -jar`) and three
times native, and prints a second table: the median startup (launch to the first
`server/discover` reply over stdio, or the first 200 over HTTP) and the median peak RSS (`VmHWM`),
for each. Elsewhere it skips the measurement and says so. Logs are in
`target/native-acceptance/`. Its options:

| Option | Does |
|---|---|
| `--leg <name>` | Runs only that leg; repeatable. The legs are `conformance`, `jdbc`, `redis`, `stdio`, `everything` and `events`; all six run by default |
| `--host <ssh-host>` | Runs the committed `HEAD` on another machine, over a git bundle and a throwaway clone that is deleted afterwards. The working tree must be clean, and the remote needs git, mise and, for the redis and events legs, Docker |
| `--no-mise` | Uses the `native-image`, Java and `npx` already on the path instead of mise's toolchain, for CI runners that install GraalVM and Node.js themselves (only the conformance leg needs `npx`) |

Set `CLEW_CONFORMANCE_PORT`, `CLEW_SMOKE_PORT`, `CLEW_EVERYTHING_PORT` (default 8098) or
`CLEW_EVENTS_PORT` (default 8101) when the default ports are taken.

**Container images.** clew everything also ships as two native container images,
`ghcr.io/jwcarman/clew-everything` (HTTP, port 8080) and `ghcr.io/jwcarman/clew-everything-stdio`,
built by `./mvnw -Pnative spring-boot:build-image` with Paketo's builder and its tiny run image,
which runs as a non-root user. To build and test both on your own machine:

```bash
examples/everything/test-images.sh
```

It needs a JDK 25 and Docker, not GraalVM: the native image is compiled inside the builder. It
builds both images tagged `local`, runs `EverythingHttpRemoteIT` against the HTTP container on
port 8098 (`CLEW_EVERYTHING_PORT`) and `EverythingStdioIT` against `docker run -i --rm` of the
stdio image, and fails if either runs no tests or leaves a container running. `--tag <tag>` picks
another tag and `--skip-build` tests images already built. On an Apple silicon Mac the builder's
native compile peaks at about 6 GB, so give Docker Desktop 8 GB of memory or more. The release
workflow, `.github/workflows/everything.yml`, runs the same script on linux/amd64 and linux/arm64
before it publishes either image.

Build with Spring Boot's `native` profile. With `spring-boot-starter-parent` as the parent:

```bash
./mvnw -Pnative native:compile
```

Without that parent, run the `spring-boot-maven-plugin`'s `process-aot` goal and the
`native-maven-plugin`'s `compile-no-fork` goal in a profile of your own, as `clew-native-smoke`'s
`pom.xml` does.

Handlers need nothing: at build time clew registers the reflection for every handler method, its
parameter and return types (schemas are still generated at startup, from those hints), every
`@ClewTool(inputSchema)` and `@ClewTool(outputSchema)` file, the exact `ui/<path>.html` file of each
view a tool links to, each skill file under a classpath skill location, clew's own model types,
templates under `prompts/**` and the JDBC schema scripts (so `spring.sql.init` finds them).
Method security works through your `@EnableMethodSecurity` proxies, which Spring AOT builds, and
Spring registers its own hints for `@bean` references in expressions. clew registers each superclass
and interface that declares a handler method, so a method-security annotation (`@PreAuthorize` and
its siblings) on the interface or superclass method a handler implements is found in an image as on
the JVM (on its class and as a meta-annotation, it needs nothing). What remains is yours:

- **Types a handler names only in its body.** AOT sees a handler's signature, not its code.
  Register these with Spring's `@RegisterReflectionForBinding` on any configuration class:
  - elicited types (`ctx.elicit(..., Answer.class)`);
  - step result types, including the element types of a `TypeRef` (`new TypeRef<List<Receipt>>() {}`
    needs `Receipt`);
  - error data you put in a `ClewToolException`, `ClewProtocolException` or `TranslatedError`.

  ```java
  @Configuration(proxyBeanMethods = false)
  @RegisterReflectionForBinding({Answer.class, Receipt.class, Problem.class})
  class NativeBindings {}
  ```

  A record without hints fails with GraalVM's own error, `UnsupportedFeatureError: Record components
  not available for record class <Type>`, which names it. That is an `Error`, which clew does not
  catch: it ends the request's thread, the client gets an internal error (-32603), and the log
  names the class. A plain class (not a record) used as error data fails silently instead: it is
  written as `{}`.
- **Templates outside `prompts/**`, and classpath files that a resource returns.** A native image
  holds only the resources registered at build time. Register other paths yourself (`load` says so
  when a template is missing in an image; a missing file is "Resource not found"):

  ```java
  @Configuration(proxyBeanMethods = false)
  @ImportRuntimeHints(TemplateHints.class)
  class NativeTemplates {}

  class TemplateHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints.resources().registerPattern("templates/mcp/*.txt");
    }
  }
  ```
- **The concrete type on `@Bean` methods that return handler beans.** AOT knows a bean by the
  declared return type of its `@Bean` method; one declared as an interface or a supertype hides the
  handlers of the class behind it, and in an image they are not there at all.

**Fixed at build time.** Spring AOT evaluates conditions when the image is built, so whatever a
condition reads is frozen into the image: `clew.tasks.store`, `clew.events.enabled`,
`clew.events.store`, which store modules are present, `clew-oauth2`, the transport,
`clew.stdio.enabled`, `spring.main.web-application-type`, the profiles active at build time, and
your own `@Profile` and `@ConditionalOnProperty` handler beans. Build one image per configuration
(the smoke app builds one per store, with the store's profile passed to `process-aot`). Setting
`clew.stdio.enabled=false` on a stdio binary turns off only the stdout guard, which reads it at run
time; the transport stays on. Profile-specific configuration files are still read at run time. A
`${...}` placeholder in a property that a condition reads, such as
`spring.security.oauth2.resourceserver.jwt.public-key-location`, needs a value when the image is
built, even if a different one is used at run time.

**Skills.** clew finds the skills under the `classpath:` and `classpath*:` locations of
`clew.skills.locations` when the image is built, with the same rules as at run time (the jar rule
included), and registers a hint for each skill file's exact path. clew adds no other skill files,
so the classpath locations are fixed at build time: listing another at run time cannot add a
skill. A dependency whose own native resource configuration includes its `skills/` files is the
exception: the image holds them and the default location serves them, where the JVM ignores
them. `file:` locations are read when the binary starts, as on the JVM, so skills an operator
mounts work with no rebuild. See [Skills](skills.md#native-images).

**Events.** clew finds the [event](events.md) records when the image is built, and registers the
hints for each record, its `input` and its source's position, and for the access, predicate and
source beans. Declare a `@Bean` method for one of those with the bean's class as its return type,
unless it returns a lambda; startup fails if clew cannot find the bean's methods in the image. A
method called from an expression, such as `isMember` in `@teams.isMember(...)`, needs Spring's
`@Reflective` if nothing else registers it. All five stores work in an image; Kafka and NATS need no
hints or flags of your own, and Redis needs the flags [below](#other-libraries).

**A native stdio binary.** A client runs it as the command itself; the `-Xlog` options in
[Transports](transports.md#serving-over-stdio) are JVM options and do not apply:

```json
{ "mcpServers": { "weather": { "command": "/path/to/weather-server" } } }
```

It answers its first request in tens of milliseconds, against about half a second on the JVM. Do
not build a stdio binary with GraalVM's `-R:MissingRegistrationReportingMode=Warn`: its reports go
to standard output before the guard is in place.

**Spring AOT on the JVM.** With `-Dspring.aot.enabled=true`, the handler scan looks only at the
beans AOT processing marked as holding handlers. A handler bean registered some other way, such
as from an `ApplicationContextInitializer` or at run time, is not scanned.

### Problems in other libraries { #other-libraries }

clew ships no hints or flags for other libraries' internals. Three
gaps showed up in our native runs; this is what our test app does about each:

- **Redis (Lettuce, Netty) on JDK 25.** The image hangs on shutdown in Lettuce's event-loop threads:
  Netty frees direct buffers through a shared arena, which a native image does not support unless
  asked ([netty#17172](https://github.com/netty/netty/issues/17172)). `clew-native-smoke` builds
  with `-H:+UnlockExperimentalVMOptions -H:+SharedArenaSupport` (experimental; it works on Liberica
  NIK 25.0.5.1). Moving Netty's `CleanerJava25` to run-time initialization is refused, since Netty's
  own metadata initializes it at build time.
- **`authentication.name` with JWT callers.** Spring Security registers
  `AbstractAuthenticationToken`'s public methods, but not those of the resource server's
  `JwtAuthenticationToken`, which declares its own `getName()`. In an image, an expression such as
  `#signer == authentication.name` fails with `EL1008E` and the call is refused. Our test app
  registers the type:

  ```java
  @Configuration(proxyBeanMethods = false)
  @ImportRuntimeHints(JwtAuthenticationHints.class)
  class SecurityHints {}

  class JwtAuthenticationHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints.reflection()
          .registerType(JwtAuthenticationToken.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
  }
  ```
- **Actuator's JVM metrics** log one WARN at startup, `GC notifications will not be available`,
  since a native image has no garbage-collector MXBean. It is harmless.
