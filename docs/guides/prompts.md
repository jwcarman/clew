# Prompts

A prompt is a public method annotated `@ClewPrompt` on a singleton Spring bean. It answers
`prompts/list` and `prompts/get`, and a client shows it to the user as a template to start from.

```java
@Component
public class GreetingPrompts {

  @ClewPrompt(description = "Greets someone")
  public String greet(
      @Schema(description = "Who to greet") String name,
      @Schema(description = "Their language; English when left out") Optional<String> language) {
    return "Greet " + name + " warmly, in " + language.orElse("English") + ".";
  }
}
```

The default name is the method name in snake_case; `@ClewPrompt(name = "...")` sets another, and
`title` adds a human-readable one. The name travels in the `Mcp-Name` header, so it is printable
ASCII. The `description` is required: blank fails startup.

## Arguments

Each parameter is a prompt argument, named after the parameter (or `@ClewParam(name = "...")`) and
described by `@Schema(description = "...")`, which is required. A `ClewPromptContext` parameter is
not an argument (see [handler contexts](getting-started.md#handler-contexts)). An `Optional`
parameter, or a non-primitive one with a known `@Nullable`, is an optional argument; any other is
required (see [Tools](tools.md)).

Prompt arguments arrive as strings and are converted to the parameter's type: `String`, a
primitive or its wrapper, an enum (by constant name), `UUID`, `URI`, `BigInteger`, `BigDecimal`, a
`java.time` value type (ISO-8601) or an `Optional` of one. Under Spring Boot the conversion is
Spring's, with the application's `Converter`, `GenericConverter` and `Formatter` beans added, so
an application type with a converter works as it does for a `@PathVariable`. Spring's conversion
is used as it is, so it is looser than a plain parse: a `boolean` also accepts `yes`, `on` or `1`,
values are trimmed, and a comma-separated value converts to a collection.

A parameter type that cannot be converted fails startup, naming the parameter. A missing required
argument, or a value that fails to convert, fails the request with invalid params naming the
argument (never echoing the value). Every argument value a client sends must be a JSON string,
whether the method declares it or not: any other value, `null` included, fails the request with
invalid params. String arguments the method does not declare are ignored.

### Constraints

A prompt has no schema, so clew does not check Jakarta Validation constraints on its arguments:
Spring does. Add `spring-boot-starter-validation`, and annotate the bean's class `@Validated`:

```java
@Component
@Validated
public class GreetingPrompts {

  @ClewPrompt(description = "Greets someone")
  public String greet(
      @Schema(description = "Who to greet") @Size(max = 80) String name,
      @Schema(description = "Their date of birth") @Past LocalDate born) {
    return "Greet " + name + ", born " + born + ".";
  }
}
```

Every constraint works, your own included. A value that breaks one fails the request with invalid
params: `Invalid value for argument 'name': size must be between 0 and 80`. The text after the
colon is the constraint's message, which the client sees. Register a `ClewExceptionTranslator` for
`ConstraintViolationException` to send another error.

A constraint that nothing would check fails startup, naming the argument: one on a bean that is not
`@Validated`, or in an application without a validator. `@NotNull` on a required argument, or on an
`Optional`, is always allowed, since neither is ever `null`. The same goes for the variables of a
[resource template](resources.md#a-resource-template) and the arguments of a
[completer](completion.md).

## Results

A prompt returns:

- a `String`: one user text message;
- a content block such as `TextContent` or `ImageContent`: one user message;
- a `PromptMessage`, a `List<PromptMessage>` (or a subtype, or `List<? extends PromptMessage>`),
  sent with the prompt's description;
- a whole `GetPromptResult`, which is sent as it is.

Any other return type, `void` included, fails startup. Returning `null`, or a list holding `null`,
is a failure: the client gets an internal error and the server logs a warning. Build messages with
the factories, such as `PromptMessage.of(Role.USER, TextContent.of("..."))` and
`GetPromptResult.of(messages...)`. `PromptMessage` and `GetPromptResult` are in
`org.jwcarman.clew.model.prompt`, `Role` in `org.jwcarman.clew.model` and `TextContent` in
`org.jwcarman.clew.model.content`.

To fail the request with a JSON-RPC error the client sees, throw `ClewProtocolException` with a
`ProtocolError`, or register a `ClewExceptionTranslator` that returns one. Any other exception, a
`ClewToolException` included (it means nothing outside a tool), is logged and the client gets only
"Internal error".

A prompt can ask the user a question mid-call (see [Elicitation](elicitation.md)), and a
[completion](completion.md) can suggest values for one of its arguments.

## Prompt templates

A prompt that builds a long message is easier to read as a template file. Inject
`ClewPromptTemplates` into the bean that holds the prompt, load the template once in the
constructor, and render it with the prompt's arguments:

```java
@Component
public class GreetingPrompts {

  private final ClewPromptTemplate greeting;

  GreetingPrompts(ClewPromptTemplates templates) {
    this.greeting = templates.load("prompts/greeting.txt");
  }

  @ClewPrompt(description = "Greets someone")
  public String greet(
      @Schema(description = "Who to greet") String name,
      @Schema(description = "Their language; English when left out") Optional<String> language) {
    Map<String, Object> values = new HashMap<>();
    values.put("name", name);
    language.ifPresent(value -> values.put("language", value));
    return greeting.render(values);
  }
}
```

With `prompts/greeting.txt` on the classpath (read as UTF-8 from the root of the application's
class loader; a missing or malformed file fails with an `IllegalArgumentException` naming the
path):

```text
Greet ${name} warmly, in ${language:English}.
```

When the client sends no `language`, the map has no such key, so the default applies.

`templates.compile(text)` does the same for text you already hold. A compiled template is
immutable, so keep it and render it from any thread.

The syntax is Spring's:

| Write | You get |
|---|---|
| `${name}` | the value of `name` |
| `${name:default}` | the value of `name`, or `default` when it is missing; the default may be a placeholder |
| `\${name}` | the literal text `${name}` |

A placeholder whose value is missing (absent or `null`) and that has no default makes `render`
throw `IllegalArgumentException("Prompt template value 'name' is missing")`. Text that is not a
well-formed placeholder, such as an unclosed `${`, is literal. A placeholder whose name would be
built from a value, as in `${${key}}`, counts as missing, and its error names no key, so client
text is never echoed. A value renders with `String.valueOf`, with no formatting and no escaping.

A template sees only the values you pass to `render`: never the Spring `Environment`, system
properties or environment variables. Each value is inserted literally, so a value containing
`${...}` is never expanded. Prompt arguments come from the client, and expanding them would let a
client read your configuration.

To use another template engine, declare your own `ClewPromptTemplates` bean; clew's default backs
off. Every engine keeps the guarantees of `ClewPromptTemplate`: immutable and thread-safe, sees
only the values passed to `render`, inserts each value literally, and throws
`IllegalArgumentException` for a missing value.

## Placeholders in annotations

The `title` and `description` of `@ClewTool`, `@ClewPrompt`, `@ClewResource` and
`@ClewResourceTemplate`, and the `description` and `title` of `@Schema` on a parameter or record
component, can hold `${...}` placeholders. They resolve once at startup against the Spring
`Environment`, so a description can follow configuration:

```java
@ClewTool(name = "search", description = "Searches ${app.catalog.name:the catalog}")
```

A placeholder with no value and no default fails startup, naming the handler and the attribute.
To keep a literal `${`, escape it with a backslash. In a Java string literal a single `\$` is not a
legal escape, so write two backslashes; Spring sees `\${` and advertises `${`:

```java
@ClewTool(name = "expand", description = "Expands \\${HOME} in paths")
```

Template files are not Java, so they keep the single backslash: `\${name}`.

Nothing else resolves. A name, URI, URI template, `inputSchema` or header is a handler's identity
and routing, and must not change with configuration: a name containing `${x}` is advertised
literally, a `@ClewResource` URI containing `${x}` is rejected as not absolute, and in a
`@ClewResourceTemplate` URI template `${x}` is a literal `$` followed by the variable `{x}`, so
startup fails for want of a parameter `x`.
