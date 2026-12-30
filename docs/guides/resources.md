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
- A resource has no arguments: the method declares no parameter, or only a
  `ClewResourceContext`. Any other parameter fails startup, naming it.

## What a resource returns

| Return | Sent as |
|---|---|
| `String` | Text contents, with the resource's URI and `mimeType` |
| `byte[]` | Blob contents, base64-encoded, with the URI and `mimeType` |
| A `ResourceContents` (`TextResourceContents`, `BlobResourceContents`) | As it is |
| A `List` of `ResourceContents` | Every item |
| A `ReadResourceResult` | As it is |
| A Spring `Resource` | Its bytes, as text or a blob: see [A file](#a-file) |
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

### A file

Return a Spring `org.springframework.core.io.Resource` to serve a file, from the classpath, the
disk or anywhere else Spring can read one:

```java
@ClewResource(uri = "docs://handbook", description = "The staff handbook")
public Resource handbook() {
  return new ClassPathResource("handbook.pdf");
}
```

- **Text or blob:** bytes that are valid UTF-8 are sent as text, unchanged; any others as a
  base64 blob. A text file in another encoding is therefore a blob.
- **MIME type:** the annotation's `mimeType`, if set. Otherwise it comes from the extension of the
  file's name, with the table [skill files](skills.md) use; an extension that is not in it, or no
  name at all, gives `text/plain` for text and `application/octet-stream` for the rest.
- **Missing:** if `exists()` is false, the client gets "Resource not found", as for `null`. A
  resource that exists but cannot be read, such as a directory, is an internal error, which the
  server logs.
- **Size:** the whole file is read into memory for every request, and base64 adds a third. That
  suits documents and pictures, not videos. For a large file, return text that links to it.
- **Native images** hold only the classpath files registered when they are built: register yours
  with a [resource hint](native-image.md).

A `List` of Spring resources fails startup, since each item needs a URI of its own. Build that
list from `ResourceContents`.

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
that fails to convert fails the request with invalid params naming the variable. Constraints such
as `@Size` work as they do [on a prompt argument](prompts.md#constraints).

**Which handler reads a URI.** A static `@ClewResource` at exactly the URI wins. Otherwise the
templates are tried by most literal characters (everything outside the expressions), then by
fewer `{+name}` variables, then in registration order, and the first match reads it.

A template returns what a resource does, and contents built from a `String` or `byte[]` carry the
requested URI and the template's `mimeType`. `null` means that resource does not exist.

**Files.** The client chooses the variables, and `../` is a legal value of a `{+path}`, or of a
`{name}` once `%2F` is decoded. Never join one to a directory unchecked: resolve it, and
make sure the result is still inside.

```java
private final Path root = Path.of("/srv/reports").toAbsolutePath().normalize();

@ClewResourceTemplate(uriTemplate = "reports://{+path}", description = "A report")
public Resource report(@Schema(description = "The path of the report") String path) {
  Path file = root.resolve(path).normalize();
  return file.startsWith(root) ? new FileSystemResource(file) : null;   // not found
}
```

This does not stop a symbolic link inside the directory that leads out of it. If others can create
files there, compare `toRealPath()` as well.

## Security

With Spring Security present, a resource or template can carry `@PreAuthorize` and its siblings;
a hidden one is left out of the lists and reads as "Resource not found" (see
[Security](security.md#method-security)).
