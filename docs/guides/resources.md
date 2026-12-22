# Resources and Templates

A resource is something a client can read: a file, a record, a page of documentation. A
`@ClewResource` method serves one at a fixed URI, and a `@ClewResourceTemplate` method serves a
whole family whose URIs match an RFC 6570 template. Both are public methods on singleton Spring
beans, and the server answers `resources/list`, `resources/templates/list` and `resources/read`.

## A resource

```java
@Component
public class DocResources {

  @ClewResource(
      uri = "docs://readme",
      name = "readme",
      description = "The project readme",
      mimeType = "text/markdown")
  public String readme() {
    return readmeText;
  }
}
```

- `uri` must be an absolute URI (one with a scheme, such as `docs://readme` or
  `file:///notes.txt`) of printable ASCII, since it travels in the `Mcp-Name` header of
  `resources/read`; percent-encode anything else. Two resources at one URI fail startup, naming both
  beans.
- `name` is the method name in snake_case when left empty. `title` adds a human-readable one.
- `description` is required: blank fails startup.
- `mimeType` is the MIME type of the contents, such as `text/plain`; empty means none.
- A resource has no arguments: the method declares no parameter, or only a `ClewResourceContext`. Any
  other parameter fails startup, naming it.

## What a resource returns

| Return | Sent as |
|---|---|
| `String` | Text contents, with the resource's URI and `mimeType` |
| `byte[]` | Blob contents, base64-encoded, with the URI and `mimeType` |
| A `ResourceContents` (`TextResourceContents`, `BlobResourceContents`) | As it is |
| A `List` of `ResourceContents` | Every item |
| A `ReadResourceResult` | As it is |
| `null` | "Resource not found" |

Any other return type, `void` included, fails startup. A list holding `null` is a failure: the
client gets an internal error and the server logs a warning. Build contents with the factories of
`org.jwcarman.clew.model.resource`, such as `TextResourceContents.of(uri, text).withMimeType(
"text/plain")` and `ReadResourceResult.of(contents...)`.

**A missing resource is `null`.** Return `null` when the resource does not exist right now, and
the client gets invalid params, "Resource not found", with the requested URI as `data.uri`. A URI
no handler matches gets the same answer. Do not throw for it.

To fail the request with another JSON-RPC error the client sees, throw `ClewProtocolException`
with a `ProtocolError`, or register a `ClewExceptionTranslator` that returns one. Any other
exception is logged and the client gets only "Internal error".

## A resource template

```java
@ClewResourceTemplate(
    uriTemplate = "files://{bucket}/{+path}",
    description = "A file in a bucket",
    mimeType = "text/plain")
public String file(
    @Schema(description = "The bucket name") String bucket,
    @Schema(description = "The path inside the bucket") String path) {
  return storage.read(bucket, path);   // null when there is no such file
}
```

The `uriTemplate` starts with a scheme and is printable ASCII. It uses two kinds of expression:

- `{name}` matches one or more characters other than `/`, `?` and `#`: one path segment;
- `{+name}` also matches `/`, so it spans a multi-segment path, but never `?` or `#`.

`files://{bucket}/{+path}` reads `files://docs/guides/install.md` with `bucket` = `docs` and
`path` = `guides/install.md`. A variable's value is percent-decoded (`a%2Fb` is `a/b`; `+` stays a
plus); a URI with a malformed escape matches nothing, and so does one longer than 2048
characters.

Startup fails for any other operator (`{#x}`, `{?x}`), a modifier (`{x*}`, `{x:3}`), a list
(`{x,y}`), a variable used twice, two expressions with no literal text between them (`{a}{b}`),
more than one `{+name}`, a literal starting with `%` right after a `{name}`, a template with no
variable (use `@ClewResource`), and two templates that differ only in their variable names. A
`{name}` value cannot contain the first character of the literal that follows it: in
`dates://{y}-{m}`, `y` cannot contain `-`, so a client percent-encodes it (`%2D`), as it does `/`.

**Parameters.** Each variable binds the parameter of the same name (`@ClewParam(name = "...")`
renames one), and the parameters must be exactly the template's variables, plus an optional
`ClewResourceContext`. Describe each with `@Schema(description = "...")`: it is required. The value
arrives as a string and is converted as a [prompt argument](prompts.md#arguments) is. A value
that fails to convert fails the request with invalid params naming the variable.

**Which handler reads a URI.** A static `@ClewResource` at exactly the URI wins. Otherwise the
templates are tried by most literal characters (everything outside the expressions), then by
fewer `{+name}` variables, then in registration order, and the first match reads it.

A template returns what a resource does, and contents built from a `String` or `byte[]` carry the
requested URI and the template's `mimeType`. `null` means that resource does not exist.

## Security

With Spring Security present, a resource or template can carry `@PreAuthorize` and its siblings;
a hidden one is left out of the lists and reads as "Resource not found" (see
[Security](security.md#method-security)).
