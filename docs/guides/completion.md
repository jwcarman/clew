# Completion

A `@ClewCompletion` method suggests values for one argument of a prompt or one variable of a
resource template, as the user types. It answers `completion/complete`.

```java
@Component
public class GreetingCompletions {

  @ClewCompletion(prompt = "greet", argument = "name")
  public List<String> names(String name) {
    return directory.namesStartingWith(name);
  }

  @ClewCompletion(resourceTemplate = "files://{bucket}/{+path}", argument = "path")
  public List<String> paths(String path, Optional<String> bucket) {
    return storage.paths(bucket.orElse(null), path);
  }
}
```

## The target

Set exactly one of `prompt` (a prompt name) and `resourceTemplate` (a URI template, exactly as
written on its `@ClewResourceTemplate`), and set `argument` to one of that prompt's arguments or
that template's variables. Startup fails if both or neither are set, if the prompt or template
does not exist, if the argument is not one of its arguments, or if another completer already
completes the same argument (naming both beans). The `completions` capability and
`completion/complete` exist only when at least one completer does.

A request for an argument the prompt or template has but no completer completes gets an empty
list. An unknown prompt, template or argument gets invalid params, as does a `ref/resource` naming
a static `@ClewResource`, which has no arguments to complete.

## Parameters

Each parameter, other than a `ClewCompletionContext`, names one of the prompt's arguments or the
template's variables (`@ClewParam(name = "...")` renames one), or startup fails.

- The parameter named by `argument` receives the partial value the user has typed so far.
- The others receive the values the client already resolved (`context.arguments`). A client need
  not send them, so every such parameter must be an `Optional` or carry a known `@Nullable` on a
  reference type, or startup fails naming it. A primitive fails too, since its absent value could
  not be told from a sent one.

Values arrive as strings and are converted as [prompt arguments](prompts.md#arguments) are. A
value that fails to convert gets invalid params naming it. A completer's parameters need no
`@Schema(description)`.

## Results

The method returns a `List<String>` or a whole `CompleteResult` (its `total`, `hasMore` and
`_meta` are kept; a missing `resultType` becomes `complete`). Any other return type fails startup.
Build one with `CompleteResult.of(values)` from `org.jwcarman.clew.model.completion`, then
`withTotal`, `withHasMore` or `withMeta`.

The spec allows at most 100 values: clew sends the first 100 of a longer list, with `hasMore` true
and `total` the number of values there were (or the result's own larger `total`). Returning `null`,
or a list holding `null`, is a failure: the client gets an internal error and the server logs a
warning. To fail with a JSON-RPC error the client sees, throw `ClewProtocolException`.

`completion/complete` carries no `Mcp-Name` header, and a completion's context
(`ClewCompletionContext`) has the caller's identity only, because the spec forbids input-required
results on `completion/complete` (see [handler contexts](getting-started.md#handler-contexts)).

With Spring Security present, a completer follows its prompt or template: a denied completer
looks like no completer (an empty result), and a hidden prompt or template is unknown.
