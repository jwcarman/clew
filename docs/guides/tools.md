# Tools

A tool is a public method annotated `@ClewTool` on a singleton Spring bean. The method's
parameters are the tool's arguments, and clew generates the input schema (JSON Schema draft
2020-12) and, for a structured result, the output schema from the signature.

```java
import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.stereotype.Component;

@Component
public class OrderTools {

  @ClewTool(description = "Looks an order up by id", readOnly = Hint.TRUE)
  public Order getOrder(@Schema(description = "The order id, such as A-1042") String id) {
    return orders.find(id);
  }
}
```

The default tool name is the method name in snake_case: `getOrder` becomes `get_order`. Set
`@ClewTool(name = "...")` to choose another. The name travels in the `Mcp-Name` HTTP header, so
it must be printable ASCII. `@ClewTool(title = "...")` adds a human-readable title.

The method must be public and not `final` on a proxied bean, or startup fails. A prototype or
scoped bean, or a `FactoryBean` product, with tool methods is skipped with a startup warning
naming the bean. A method carries one clew handler annotation: a tool that is also a prompt fails
startup.

## Arguments

Each parameter is an argument, named after the Java parameter (this needs `-parameters`, which
Spring Boot's parent POM sets) or by `@ClewParam(name = "...")`. A `ClewToolContext` parameter is
never an argument: clew passes in the running request (see
[handler contexts](getting-started.md#handler-contexts)).

Two annotations do two different jobs:

- **`@Schema` describes a value.** `@Schema(description = "...")` is required on every
  model-facing parameter and on every component of a record argument; a blank or missing one
  fails startup, naming the parameter or component. `@Schema` also gives a title, examples,
  bounds, a default and the other keywords listed under [Schemas](#schemas). A
  `@Schema(description)` on a record's type does not stand in for the component: each component
  of the record carries its own.
- **`@ClewParam` names a value, or mirrors it into a header.** It has two attributes, `name` and
  `header`. It never describes, titles or requires anything.

```java
@ClewTool(description = "Books a room")
public Booking bookRoom(
    @ClewParam(header = "Region") @Schema(description = "The region to book in") String region,
    @Schema(description = "Nights to stay", minimum = "1", maximum = "30") int nights,
    @Schema(description = "A note for the hotel") Optional<String> note) {
  return bookings.create(region, nights, note.orElse(""));
}
```

### Optional arguments and fields

The Java type alone decides whether a value is optional. A record component or bean property of
an argument or result type is `required`, at every depth and under its wire name, unless it is:

- an `Optional` (or `OptionalInt`, `OptionalLong`, `OptionalDouble`);
- a non-primitive with a known `@Nullable`.

clew knows these `@Nullable` annotations and matches them by type, so another annotation named
`Nullable` is ignored: `org.jspecify.annotations`, `jakarta.annotation`, `javax.annotation`
(JSR-305), `org.springframework.lang`, `org.jetbrains.annotations`,
`org.checkerframework.checker.nullness.qual`, `androidx.annotation` and
`edu.umd.cs.findbugs.annotations`. clew needs none of them as a dependency. The annotation may sit
on the field, getter, setter or creator parameter, or come from a mixin. A `@Nullable` on a
primitive fails startup, naming the member.

```java
public record Address(
    @Schema(description = "Street and number") String street,
    @Schema(description = "City") String city,
    @Schema(description = "Second address line") @Nullable String line2) {}
```

Nothing else decides it. A Swagger `@Schema(requiredMode = ...)`, `nullable` or `required`, and a
`@JsonProperty(isRequired = ...)` or `@JsonProperty(required = true)`, fail startup rather than
being a second way to say "optional" or "required", so a schema never disagrees with the Java
type.

An optional field that is not a primitive may also be `null`: its schema admits `null`
(`"type": ["string", "null"]`, say), in input and output schemas alike. A top-level argument of any
`Optional` kind, or a non-primitive `@Nullable` one, is left out or sent as `null`, and the method
receives the empty `Optional` or `null`. An `Optional` inside a list, array or map, such as
`List<Optional<String>>` or `Map<String, Optional<Integer>>`, admits `null` too, read and written as
the empty `Optional`; any other element may not be `null`. `OptionalInt` and `OptionalLong` are
described as `integer`, `OptionalDouble` as `number`.

A result's schema is stricter about what it promises. A property is `required` there only if the
mapper always writes it: the effective `@JsonInclude` (resolved in Jackson's order) is `ALWAYS`,
or the field is a primitive under `NON_NULL`, `NON_ABSENT` or `NON_EMPTY`. A field the mapper may
leave out is never listed. A bean property with a field initialiser is still required on input.

A record argument must be buildable through its canonical constructor: the application's
`JsonMapper` must supply every component by name, or startup fails naming the tool, the parameter,
the record and the missing components.

## Results

What a tool returns decides what the client gets, and whether the tool advertises an output
schema:

| Return | Sent as | Output schema |
|---|---|---|
| A record, a bean, a `Map`, a collection, an array, a number or a `boolean` | `structuredContent`, plus one text block holding the same JSON | Generated from the type |
| `ToolResult<T>` | `T` as `structuredContent`, and its own text, if it has one, in place of the JSON ([below](#text-for-the-model-data-for-a-view)) | Generated from `T` |
| `String`, or any `CharSequence` | One text block of its `toString()` | None |
| A content block (`TextContent`, `ImageContent`, ...) | One block | None |
| A collection, array or stream of content blocks | The blocks, in order, as `content` | None |
| A `Stream` (an `IntStream`, `LongStream` or `DoubleStream` too) or an `Iterator` | Drained into a list, then sent as that list would be | As for the list |
| `CallToolResult` | As it is (a missing `resultType` becomes `complete`) | None, unless you supply one |
| `Object` or `JsonNode` | As the value returned at run time decides, by the rows above | None, unless you supply one |
| `void`, or `null` where there is no output schema | Empty content | None |

An `Optional`, a `Future` or `CompletionStage`, and a reactive publisher fail startup: return the
value itself, since a handler runs on its own virtual thread and may block.

- **Streams and iterators** are drained after the method returns, and a stream is always closed,
  even when reading an element fails (which is the tool's failure). A stream that needs the
  method's own transaction, such as a JPA query stream, must be collected inside the method. Any
  other `Iterable` that is not a `Collection` is not drained: it is written as the application's
  `JsonMapper` writes it.
- **A tool declared to return `Object`** sends a non-empty collection whose elements are all
  content blocks as `content`. A collection that mixes blocks with other values is structured
  content, where the blocks are written as plain values and lose their `type`.
- **A tool that advertises an output schema** (a generated one, or
  [your own](#your-own-output-schema), on any return type with structured content) owes the client
  structured content matching it, so every value it returns, text and content blocks included, is
  sent as `structuredContent`; only a `CallToolResult` is sent as it is. Output validation is off
  by default, so a schema you supply is your promise: clew checks it only with
  `clew.tools.validate-output` on.

A structured result advertises an `outputSchema`, so it must not return `null`: a `null` is logged
and reported as "Tool execution failed", as is a result holding NaN or an infinity, which JSON
cannot carry, and a collection of content blocks holding a `null`. Build content and results with
the static factories of `clew-model`, not the record constructors, which grow when the spec adds
fields:

```java
CallToolResult.of(TextContent.of("Done"), ImageContent.of(base64, "image/png"));
CallToolResult.of(TextContent.of("Done")).withStructuredContent(summary);
CallToolResult.error(TextContent.of("The order is locked"));
```

The model types live in packages by spec area: `org.jwcarman.clew.model.tool` (`CallToolResult`,
`Tool`), `.content` (`TextContent`, `ImageContent`, `AudioContent`, `ResourceLink`,
`EmbeddedResource`), `.prompt`, `.resource`, `.completion`, `.elicitation`, `.task`, `.server`
and `.apps`.
A factory takes only the required fields; each optional field has a `with` method that returns a
copy.

### Text for the model, data for a view

A returned record puts its JSON in both `structuredContent` and the text block, so the model reads
all of it. Return a `ToolResult` to send the model something else:

```java
@ClewTool(description = "The weather forecast for a city")
public ToolResult<Forecast> weather(
    @Schema(description = "The city, such as Columbus") String city) {
  Forecast forecast = forecasts.forecast(city);
  return ToolResult.of(forecast)
      .withText("%s: %.0f°C and %s.".formatted(city, forecast.tempC(), forecast.sky()));
}
```

- `ToolResult.of(value)` makes `value` the `structuredContent`, and the output schema is `T`'s,
  exactly as if the method returned `T`. `T` may be any structured value, a `String` included
  (sent as a JSON string). A `T` of `Void`, a `CallToolResult`, content blocks or another
  `ToolResult` fails startup. `ToolResult<Object>` and `ToolResult<JsonNode>` have no output
  schema, as `Object` has none.
- `withText(text)` replaces the JSON text block with `text`. The specification says a structured
  result SHOULD also carry its JSON as text; clew leaves it out on purpose here, so the model reads
  your text and a view reads the data. Without `withText` the JSON is sent as usual.
- `withMeta(map)` sets the result's `_meta`, written by the application's `JsonMapper` in the
  map's own order; a `null` key or value is refused.

It is how a tool feeds an [MCP Apps view](apps.md) without filling the model's context with the
view's data, and it is useful for any tool whose data is too large or too raw to show a model.

## Errors

Failures are safe by default. An exception a tool throws reaches the model only as "Tool execution
failed", with the details logged, unless:

- the tool throws `ClewToolException`, whose message the model sees:
  `throw new ClewToolException("The order is locked")`;
- or it carries a code and details, through a `ToolError`:
  `throw new ClewToolException(ToolError.of("Not found").withCode("NOT_FOUND").withDetails(info))`;
- or a `ClewExceptionTranslator` bean maps the exception to a `ToolError`.

```java
@Bean
ClewExceptionTranslator<OrderLockedException> orderLocked() {
  return ClewExceptionTranslator.of(
      OrderLockedException.class, e -> ToolError.of("Order " + e.id() + " is locked"));
}
```

Declare the exception type explicitly (a lambda loses its generic type). The translator for the
nearest superclass of the thrown exception wins, and translators for one type are ordered by
Spring `@Order`.

A `ToolError`'s message and details reach the model as written, so put nothing secret in them.

To fail the request itself with a JSON-RPC error instead of an error result, throw
`ClewProtocolException(ProtocolError.invalidParams("Unknown city"))`, or have a translator return
a `ProtocolError`. The codes clew owns (-32700, -32600, -32601, -32603, -32020, -32021, -32022) are
rejected. Never throw clew-engine's internal `JsonRpcException` from a tool.

A bad or missing argument is an `isError` result naming the argument. An elicitation the user
declines is a tool error too (see [Elicitation](elicitation.md)).

## Tool hints

`@ClewTool` states what a tool does to its environment, for clients that decide whether to ask the
user first. Each hint is a `Hint`: `DEFAULT` (not stated), `TRUE` or `FALSE`.

```java
@ClewTool(description = "Deletes an order",
    readOnly = Hint.FALSE, destructive = Hint.TRUE, idempotent = Hint.TRUE)
```

The attributes are `readOnly`, `destructive`, `idempotent` and `openWorld`; `destructive` and
`idempotent` are meaningful only when the tool is not read-only. Only stated hints are sent, as
`annotations` on the tool in `tools/list`; with none stated, `annotations` is left out. Hints are
advisory, and clew sends contradictory ones as written.

## Schemas

Jakarta Validation and Swagger annotations on an argument, or on a record component or bean
property of an argument or result type, add the keywords the signature cannot carry:

```java
public record Stay(
    @Schema(description = "Guest name") @Size(min = 1, max = 40) String guest,
    @Schema(description = "Arrival airport code") @Pattern(regexp = "[A-Z]{3}") String airport,
    @Schema(description = "Nights to stay", minimum = "1", maximum = "30") int nights) {}

@ClewTool(description = "Books a room")
public Booking book(
    @Schema(description = "Where to send the receipt") @Email String email,
    @Schema(description = "How many rooms") @Positive int rooms,
    @Schema(description = "The stay") Stay stay) {
  return bookings.create(email, rooms, stay);
}
```

`@Size`, `@Min`, `@Max`, `@DecimalMin`, `@DecimalMax`, `@Positive`, `@PositiveOrZero`, `@Negative`,
`@NegativeOrZero`, `@Digits`, `@NotBlank`, `@NotEmpty`, `@Email`, `@Pattern`, `@AssertTrue` and
`@AssertFalse` become schema keywords such as `maxLength`, `minItems`, `minimum`, `format` and
`pattern`, and so do constraints composed of these, such as your own `@Sku` that carries a
`@Pattern`. `@Schema` gives `title`, `description`, `examples`, inclusive and
exclusive bounds, `multipleOf`, `minLength`, `maxLength`, `format`, `pattern`, allowable values
and `default`, and `@ArraySchema` gives `minItems`, `maxItems` and `uniqueItems`. A parameter and a
record component get the same keywords from the same annotations. Swagger's `@Schema` comes with
clew; Jakarta Validation does not: add `jakarta.validation:jakarta.validation-api` (Spring Boot
manages its version) if you use its annotations.

- A constraint on a type argument applies to the value there, at any depth:
  `Optional<@Positive BigDecimal>` means the same as `@Positive Optional<BigDecimal>`,
  `List<@Size(max = 4) String>` limits each element (under `items`), and
  `Map<@Size(max = 4) String, @Positive Integer>` limits each key (`propertyNames`) and each value
  (`additionalProperties`).
- The schema is what enforces a constraint, so one it can't enforce fails startup, naming the
  argument or property: `@Past`, `@Future` or one with a validator of your own; one that doesn't
  fit the value, such as `@Pattern` on an `int`; and one with no place in the schema, such as on the
  type argument of your own generic type, a wildcard (`List<? extends @Size(max = 4) String>`), a
  map key that is not a `String`, or the elements of an array (use a `List`). A constraint composed
  with `@OverridesAttribute`, as Hibernate's `@Range` is, is refused too, and so is its `@Length`:
  use `@Min` and `@Max`, or `@Size`. Check the others in the method instead.
- Put a constraint on the property's field, its getter, or the parameter of the setter or
  constructor that reads it. On the setter method itself it is not looked at. A private field needs
  its property's name: `@Size(max = 3) private String n`, set by `setName`, fails startup, and so
  does a constraint on the map behind a `@JsonAnySetter`. Mark a constrained field that has nothing
  to do with the JSON `@JsonIgnore`.
- `@Size` and `@NotEmpty` on a `byte[]` count bytes, but the schema limits its base64 string, whose
  characters come in fours: `@Size(max = 5) byte[]` is `"maxLength": 8`, which also admits 6 bytes.
  Use a maximum that is a multiple of three for an exact limit. On a `char[]` they count characters.
- `@Pattern` keeps its Jakarta meaning, a match of the whole value: `@Pattern(regexp = "[A-Z]{3}")`
  is written `"pattern": "^[A-Z]{3}$"`, so `"xxABCxx"` and `"ABC\n"` are rejected.
  `@Email(regexp)` is anchored the same way. The flags `CASE_INSENSITIVE` and `DOTALL`
  become a modifier group (`^(?i:[a-z]+)$`). Any other flag that changes what the expression matches
  fails startup naming the tool, also when it is turned on inside the expression (`(?x)`, `(?m)`):
  `UNICODE_CASE` does together with `CASE_INSENSITIVE`, and is dropped without it. A
  `@Schema(pattern)` is written as given, unanchored, as OpenAPI means it. Some models take any
  pattern as the whole value, so write one that covers it: `^` and `$` around the text, and
  `[\s\S]*` wherever anything may stand.
- A flagged `@Pattern` advertises an ES2025 modifier group such as `(?i:`, which older ECMA
  engines reject (Node 22 and below, older Safari), so a client that compiles the schema with one
  may fail on it. A pattern without flags is one every engine reads.
- No Bean Validation provider runs. `@NotNull`, `@NotEmpty` and `@NotBlank` make a `@Nullable`
  value required, and `@NotNull` an `OptionalInt`, `OptionalLong` or `OptionalDouble`; an `Optional`
  one stays optional. Validation groups are not looked at: a constraint counts whatever its
  `groups`.
- A type read with a builder (`@JsonDeserialize(builder = ...)`) is described by the properties its
  builder reads. A property only the builder has takes its `@Schema` and its constraints on the
  parameter of the builder's method.
- Only tools and elicitation forms are held to these constraints by clew. A prompt, a resource
  template and a completer have no schema: Spring checks their arguments, and startup fails when it
  does not (see [Prompts](prompts.md#constraints)).
- A `URI` argument is `format: uri-reference`, since the mapper reads relative URIs; a `URL` is
  `uri`. A `Map<String, V>` describes `V` under `additionalProperties`.
- Schemas describe values as the application's `JsonMapper` writes them: an enum by the values it
  writes for its constants (so `@JsonValue` and `@JsonProperty` count), `byte[]` as a base64
  string, `LocalTime`, `Duration` and `Period` with no `format`. A mapper that writes `java.time`
  values as timestamps still gets string schemas for them. Properties the mapper ignores
  (`@JsonIgnoreProperties`, `@JsonIncludeProperties`, `READ_ONLY` and `WRITE_ONLY` access) are
  left out: the input schema follows what binding reads, the output schema what is written.

### Your own input schema

When a tool needs keywords no Java signature produces (`allOf`, `if`/`then`/`else`), supply the
input schema by hand:

```java
@ClewTool(description = "Registers a user", inputSchema = "schemas/register.json")
```

The path is a classpath resource, with no `classpath:` prefix. It is read once at startup, which
fails, naming the tool, if it is missing, is not valid JSON, or its root is not
`"type": "object"`. Binding still follows the method's parameters, so the schema's `properties`
must name exactly the arguments, its top-level `required` must list every required argument, and
its `x-mcp-header` values must match the `@ClewParam(header)` values, or startup fails. A header
property's `type` must suit its parameter's Java type. Other property types are not cross-checked,
so keep them in line with the Java types yourself. Supply a schema here too when a custom
serializer or deserializer changes a type's JSON shape: the generated one cannot see it.

### Your own output schema

When the generated output schema cannot describe what a tool sends (a custom serializer changes a
type's JSON shape, the result needs keywords no Java type produces, or the generator refuses the
type), supply it by hand; no schema is generated for that tool then:

```java
@ClewTool(description = "Summarises an order", outputSchema = "schemas/order-summary.json")
```

The resource is read as an input schema is, and startup fails, naming the tool, if it is missing,
is not valid JSON or is not a JSON object. Its root may be of any `type`: `structuredContent` may
be any JSON value. It replaces the generated schema for any return type with structured content,
`CallToolResult` and `ToolResult` included; a tool that returns `void`, text or content blocks has
no structured content to describe, so startup fails. The tool promises that every result conforms;
with `clew.tools.validate-output` on, one that does not, or that has no `structuredContent`, becomes
"Tool result does not match its output schema".

### Mirroring an argument into a header

`@ClewParam(header = "Region")` on a tool parameter adds `"x-mcp-header": "Region"` to its schema
property, so HTTP clients send the argument as an `Mcp-Param-Region` header, where a load balancer
can route on it. The suffix is letters, digits and `-`, unique within the tool ignoring case, and
the argument must be a `String`, an enum, an integral number or a `boolean` (or an `Optional` of
one); otherwise startup fails, as it does for `header` on anything but a tool parameter.

Before the tool runs, clew checks each such argument against its header: a header missing while
the argument has a value, present while it has none, malformed, or different gets JSON-RPC -32020
with HTTP 400. Header values in the `=?base64?...?=` form are decoded strictly; any other value is
literal and must be visible ASCII. Any routing header sent more than once is -32020 too, which is
stricter than the spec. Over stdio there are no headers, so nothing is checked.

## Validation

Each `tools/call` is checked against the tool's advertised input schema, generated or supplied,
after the `Mcp-Param-*` header check and before binding. Validation is strict: JSON that a lax
client relies on Jackson to coerce (`"42"` for an `int`, `null` for a non-nullable) is not
accepted. A call that breaks the schema gets an `isError` result with one text item, a
`<JSON pointer>: <message>` line per violation (at most 20, then `…and N more`), and the tool
never runs.

```properties
clew.tools.validate-input=true
clew.tools.validate-output=false
```

- `clew.tools.validate-input=false` turns the check off.
- `clew.tools.validate-output=true` checks each structured result against the output schema; a
  mismatch becomes an `isError` result, "Tool result does not match its output schema", and a
  warning names the tool. It is off by default and meant for tests and CI.
- Each schema is compiled once at startup. One the validator rejects (a bad `pattern`, a `$ref` it
  cannot resolve) fails startup naming the tool. References are never fetched, so a remote or
  file `$ref` fails startup.
- Patterns run as written with the JDK's `java.util.regex`, so keep them free of catastrophic
  backtracking (linters such as Sonar flag the dangerous ones). A tool that takes a regex from the
  client runs a pattern the client controls, so bound the input's length or use a linear-time
  engine such as RE2/J. A number a double cannot hold (`1e400`) is "number is out of range", and
  non-finite numbers are rejected.
- The validator's `json-pointer`, `relative-json-pointer`, `uri-template` and `hostname` format
  checks can overflow the stack on a very long value, a known issue of the networknt validator, so
  keep argument values sensibly bounded (`@Size` or `maxLength`).
- The work of one call is bounded: it stops once one list of errors holds 10,000, 1,000,000 errors
  were built in all, or the violations hold 1,000,000 characters, so a huge failing argument costs
  bounded memory and time while a large valid one passes.

## Progress and cancellation

Declare a `ClewToolContext` parameter and call `ctx.progress(Progress.of(50).withTotal(100)
.withMessage("Halfway"))` on the handler's own thread. It is sent as `notifications/progress`
only when the request carries a `progressToken`, and a value not greater than the last is dropped.
`ctx.isCancelled()` turns true once the call was cancelled (its client disconnected, its exchange
failed, or it timed out) or the handler's thread is interrupted; a long-running handler should
stop. `notifications/cancelled` is ignored: clew cancels by the transport ending the call, and a
[task](tasks.md) by `tasks/cancel`.
