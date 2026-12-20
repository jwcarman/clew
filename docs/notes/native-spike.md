# Native spike: methodical, Specular and victools in a GraalVM native image

**Superseded by M9** (`docs/superpowers/plans/2026-12-19-clew-native-observability.md`): clew now
builds native images in CI, and the README's "Native image" section is the current guide. This
note is the 2026-12-17 spike, kept as a record.

Date: 2026-12-17. Spike source: `spike/native/` (outside the reactor).

## Question

Do methodical 0.14.0, Specular 0.6.0 and victools jsonschema-generator 5.0.0 work in a
GraalVM native image? Which hints must clew register itself, and which gaps belong to the
libraries?

## Answer

All three work in native with **no hints for library internals**, and with **no upstream
gaps found**. Every hint the spike needed was for the spike's own types: the reflectively
invoked method, and the parameter types bound by Jackson and read by victools. That is
exactly the set the design already assigns to clew's AOT processor.

| Library | Version | Native result | Library-internal hints needed |
|---|---|---|---|
| methodical-core, methodical-jackson3 | 0.14.0 | Works | None |
| Specular | 0.6.0 | Works | None |
| victools jsonschema-generator | 5.0.0 | Works | None |

## Environment

- GraalVM: Liberica NIK, OpenJDK 25.0.5.1 (`native-image` from
  `liberica-nik-openjdk25-25.0.5.1+1`).
- Spring Boot 4.2.1 (`spring-boot-starter-parent`), Spring Framework 7.1.1,
  `native-maven-plugin` 1.1.21, Jackson 3.1.9, classmate 1.8.0.
- Build: `./mvnw -f spike/native/pom.xml -Pnative native:compile` (about 32 s; image
  generation about 28 s; binary 88 MB).

## What the spike does

`spike/native/src/main/java/spike/SpikeApp.java`, a non-web Spring Boot app whose
`CommandLineRunner`:

1. Finds `Greeter.greet(List<Person> people, Box<Person> box)` by scanning
   `getMethods()` (as clew discovers handlers; a constant `getMethod(...)` call is folded by
   native-image and would hide a missing hint), and builds a `MethodInvoker<JsonNode>` with
   `MethodInvoker.builder(method, bean, JsonNode.class).resolver(new Jackson3ParameterResolver(mapper)).build()`.
   The 0.14.0 API matches the plan's call exactly.
2. Invokes it with a JSON object argument; `greet` asserts every list element and the box
   value are real `Person` instances.
3. Resolves type variables with Specular for `PersonTool extends Base<Person>`:
   `TypeRef.parameterType(Base.handle's parameter, PersonTool.class)` gives `Person`, and
   `TypeRef.of(PersonTool.class).supertype(Base.class)` gives `Base<Person>`. It then
   invokes the inherited generic `Base.handle(T)` on a `PersonTool` through methodical, which
   binds `T` as `Person`.
4. Generates the JSON Schema (draft 2020-12, `PLAIN_JSON`) for `Person` with victools and
   asserts it has `name` and `age` properties.
5. Prints `OK`. Each check runs even if an earlier one fails, so one build reports every
   missing hint.

Hints (`SpikeApp.SpikeHints`, a `RuntimeHintsRegistrar` imported with
`@ImportRuntimeHints`), for the spike's own types only:

- `INVOKE` on `Greeter.greet(List, Box)` and on `Base.handle(Object)`.
- `BindingReflectionHintsRegistrar` for `Person` and `Box`.

No temporary workaround hints were needed, so none exist.

## Runs

| Run | Command | Result |
|---|---|---|
| JVM | `./mvnw -f spike/native/pom.xml spring-boot:run` | `OK` (about 3 s) |
| Native | `./mvnw -f spike/native/pom.xml -Pnative native:compile`, then `spike/native/target/native-spike` | `OK`; started in 0.016 s |

Native output:

```
methodical: Hello 2 people and Grace
specular: TypeRef<spike.SpikeApp$Person>, TypeRef<spike.SpikeApp$Base<spike.SpikeApp$Person>>; Handled Linus
victools: {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","properties":{"age":{"type":"integer"},"name":{"type":"string"}}}
OK
```

## Controlled experiments

Each was a scratch copy of the spike, rebuilt natively, to pin down which hint covers what.

### A. No spike hints at all (`@ImportRuntimeHints` removed)

- **methodical (Jackson binding of `Person`)** fails while building the invoker:

  ```
  com.oracle.svm.core.jdk.UnsupportedFeatureError: Record components not available for record
  class spike.SpikeApp$Person. All record component accessor methods of this record class must
  be included in the reflection configuration at image build time, then this method can be called.
      at java.lang.Class.getRecordComponents(DynamicHub.java:2286)
      at tools.jackson.databind.util.RecordUtil.getRecordFieldNames(RecordUtil.java:20)
      ...
      at tools.jackson.databind.ObjectMapper.readerFor(ObjectMapper.java:2184)
      at org.jwcarman.methodical.jackson3.Jackson3ParameterResolver.bind(Jackson3ParameterResolver.java:44)
  ```

  Cause: the user record `Person` has no binding hints. Fixed by binding hints on `Person`.
  Not a library gap. Note that `UnsupportedFeatureError` is an `Error`, not an `Exception`.
- **victools fails silently**: no exception, but the schema for `Person` comes out as
  `{"$schema":"…/draft/2020-12/schema","type":"object"}` with no `properties`, because
  native-image hides unregistered fields. Fixed by the same binding hints on `Person`.
- **Specular**: `parameterType` and `supertype` resolved correctly even with no hints at all
  (generic signatures of classes in the image are available without registration on this
  GraalVM).

### B. Binding hints only, no `INVOKE` hints

- **methodical** builds the invoker fine, then fails on the call:

  ```
  org.graalvm.nativeimage.MissingReflectionRegistrationError: Cannot reflectively invoke method
  'public java.lang.String spike.SpikeApp$Greeter.greet(java.util.List,spike.SpikeApp$Box)'.
  To allow this operation, add the following to the 'reflection' section of
  'reachability-metadata.json' and rebuild the native image: ...
      at org.jwcarman.methodical.DefaultMethodInvoker.invokeMethod(DefaultMethodInvoker.java:76)
  ```

  Cause: no `INVOKE` hint on the user's method. Not a library gap.
- **Base.handle is invisible**: `Base.class.getMethods()` does not return `handle` at all
  when it is unregistered. Discovery by scanning only sees registered methods, so clew's AOT
  processor must do the scan at build time and register what it finds.

### C. GraalVM reachability metadata repository disabled

`native-maven-plugin` by default pulls community metadata from the GraalVM reachability
metadata repository; this build matched entries for `jsonschema-generator` (4.38.0
entries), `classmate` (1.5.1), `jackson-databind` (3.1.2) and the Spring and logging jars.
With `<metadataRepository><enabled>false</enabled></metadataRepository>` the spike still
prints `OK`. So none of the three libraries depends on community metadata to pass this
spike; victools 5.0.0 also works without it. The only difference is a harmless logback
warning ("Versions of logback-classic and ? are different or unknown").

## What clew must register (its own and user types)

These match the design; the spike confirms them and adds the reasons:

1. **`INVOKE` on every discovered handler method.** Without it methodical's reflective call
   throws `MissingReflectionRegistrationError`. For a method inherited from a generic base
   (`Base<T>.handle(T)`), the hint goes on the declaring class's method (`Base.handle(Object)`),
   which is the `Method` methodical invokes.
2. **Binding hints for every parameter and return type, recursively** (records such as
   `Person` and generic wrappers such as `Box<T>`). Without them Jackson fails on records.
3. **Binding hints on every type a tool schema is generated from.** If the schema is
   generated at runtime, a missing hint does not throw: victools returns a schema with no
   properties. Generating schemas at build time (§7, §13) avoids this; otherwise the hint
   test must cover schema types, because the failure is silent.
4. **Scanning must happen at build time.** Unregistered methods do not appear in
   `getMethods()` at runtime, so runtime discovery can't find a handler the AOT processor
   missed.
5. Model types and token and journal payloads, as §13 already says.

Nothing for methodical, Specular or victools internals.

## Upstream

**No native-image gaps were found in any library.** Gap count: methodical 0, Specular 0,
victools 0. Nothing needs relaying as a native fix.

One optional documentation note for methodical. It is not a native gap and needs no code
change:

> **methodical 0.14.0: `docs/native-image-hints.md` is out of date.**
> The page describes a capture against methodical 0.3.0–0.5.0-SNAPSHOT and names types that
> no longer exist (`MethodInvokerFactory`, `DefaultMethodInvokerFactory`,
> `methodical-autoconfigure`, `Jackson3AutoConfiguration`). Its conclusion still holds for
> 0.14.0: a native-image spike (Spring Boot 4.2.1, GraalVM Liberica NIK 25.0.5.1, Jackson
> 3.1.9) built `MethodInvoker.builder(method, bean, JsonNode.class).resolver(new
> Jackson3ParameterResolver(mapper)).build()` and invoked it natively, including a generic
> inherited method resolved via `TypeRef.parameterType(parameter, targetClass)`, with **no**
> methodical metadata and with the GraalVM reachability metadata repository disabled. The
> consumer must register (a) `ExecutableMode.INVOKE` on the target `Method`, otherwise
> `DefaultMethodInvoker.invokeMethod` throws `MissingReflectionRegistrationError`, and (b)
> binding hints on parameter types, otherwise Jackson throws `UnsupportedFeatureError:
> Record components not available` for records when `Jackson3ParameterResolver.bind` calls
> `readerFor`. Suggested fix: refresh the page to the 0.14.0 API (`MethodInvoker.builder`,
> `ParameterResolver`), state "verified with 0.14.0, no library metadata needed", and list
> the two consumer obligations above.

## Not covered by this spike

- Specular's anonymous-subclass capture (`new TypeRef<List<Person>>() {}`) in native.
- methodical interceptors and `methodical-jakarta-validation` (Hibernate Validator brings its
  own native story).
- Return-value serialization and `@Argument`-style resolvers.
- victools modules beyond the core (Jackson or Jakarta-validation modules), and option
  presets other than `PLAIN_JSON`.
