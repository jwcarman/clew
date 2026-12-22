# Skills

The Skills extension (`io.modelcontextprotocol/skills`) lets a server ship
[Agent Skills](https://agentskills.io/) beside its tools. A skill is a folder holding a `SKILL.md`
(YAML frontmatter, then instructions in Markdown) and any files the instructions refer to. A host
lists a server's skills and loads one into the agent when a task calls for it, so a server can
ship the instructions for using it together with the server itself.

clew implements the extension as specified by SEP-2640 (Final); ext-skills v0.1.0, against MCP
2026-07-28. The skill format (folders, frontmatter, naming rules) is the Agent Skills
specification's.

```text
src/main/resources/skills/weather-reports/SKILL.md     the skill
src/main/resources/skills/weather-reports/reference/   files its instructions link to
```

| You write | clew does |
|---|---|
| A folder holding `SKILL.md` under `skills/` on the classpath | Serves it as a skill, with a manifest of every file in it, each with a `sha256` digest and size |
| Nothing | Checks every skill at startup, answers `skills/list`, `skills/get` and `resources/directory/read`, and advertises the extension in `server/discover` |

There is no annotation and nothing to configure. With no skill anywhere, clew registers none of
the three methods and `server/discover` has no Skills entry, so a client that calls one gets
-32601 and nothing changes for an application without skills.

## The convention

A skill is any folder that holds a file named exactly `SKILL.md`. Its skill path is the folder's
path below the location it was found in, `skills/` on the classpath by default (see
[Locations](#locations)), and its files are every file below the folder:

```text
src/main/resources/skills/
  weather-reports/
    SKILL.md
    reference/
      units.md
    templates/
      daily.md
```

```markdown
---
name: weather-reports
description: Use when writing a weather report for a city, to pick the tools to call and lay the report out.
---

# Weather reports

Call `get_weather` for each city the user names. Give temperatures in the units
[reference/units.md](reference/units.md) says the city uses, and fill in
[the daily template](templates/daily.md).
```

Each file is a resource at `skill://<skill-path>/<file-path>`: `skill://weather-reports/SKILL.md`,
`skill://weather-reports/reference/units.md` and `skill://weather-reports/templates/daily.md`. A
host resolves the body's relative links against the skill's folder, as a file system would.

`skills/list` returns every skill in skill-path order, in one page, and `skills/get` returns one by
the URI of its `SKILL.md`. Each entry carries the frontmatter as JSON and the complete manifest:

```json
{
  "uri": "skill://weather-reports/SKILL.md",
  "frontmatter": {
    "name": "weather-reports",
    "description": "Use when writing a weather report for a city, to pick the tools to call and lay the report out."
  },
  "resources": [
    {"uri": "skill://weather-reports/SKILL.md", "digest": "sha256:9f2c…", "size": 412},
    {"uri": "skill://weather-reports/reference/units.md", "digest": "sha256:41ab…", "size": 873},
    {"uri": "skill://weather-reports/templates/daily.md", "digest": "sha256:c07e…", "size": 290}
  ]
}
```

A host checks every file it reads against its digest and size, and parses the `SKILL.md` it reads
and compares the frontmatter with the entry's; any difference and it does not load the skill.
clew reads every file once at startup and serves those same bytes, so what a host reads always
matches the manifest. A `skills/get` for any other URI is -32602, `No skill is served at <uri>`,
and the URI must match exactly: `skill://weather-reports/./SKILL.md` or a percent-encoded variant
is not a skill.

At startup clew logs one INFO line per skill naming where it came from, and the banner gains a
`skills` row naming the skills by path:

```text
  templates   0
  skills      2  labyrinth-guide, labyrinth-guide/expedition-planning
  completions 0
```

## Nested skills and namespaces

A skill path may have folders above the skill: `skills/acme/billing/refunds/SKILL.md` is the skill
`acme/billing/refunds`, whose `name` is `refunds`, at `skill://acme/billing/refunds/SKILL.md`.
`acme` and `acme/billing` are namespace folders, which hold skills but are none themselves. A
namespace folder's name is lowercase letters, digits, `.`, `_` and `-`, and does not start with
`.`.

A skill may also hold another skill: `labyrinth-guide/expedition-planning/SKILL.md` inside
`labyrinth-guide`. The inner skill has its own entry, and the outer skill's manifest lists the
inner skill's files too, since the spec requires a manifest to be complete. The same file then
appears in two manifests, and counts towards both skills' [limits](#limits-and-memory). A skill and
the skills inside it must come from the same location.

**Any folder that holds a `SKILL.md` is a skill** and must pass every rule on this page. A sample
or template `SKILL.md` inside a skill would be served as a skill of its own, so give it another
name, such as `SKILL.example.md`.

Two skills with the same skill path, from two locations, fail startup naming both. Two skills with
the same `name` under different paths are allowed (hosts tell them apart by URI); clew logs a
warning.

## Folders

`resources/directory/read` lists the direct children of a folder: a skill's folder
(`skill://weather-reports`), any folder inside a skill (`skill://weather-reports/reference`) or a
namespace folder (`skill://acme`). The children come in one page, sorted by URI. A file is listed
with its `uri`, `name` (the file name), `mimeType` and `size`; a `SKILL.md` with the `name` and
`description` of its frontmatter instead; a subfolder with its `uri`, its `name` and `mimeType`
`inode/directory`.

Folders are derived from the files clew serves, so **a folder with no served file below it does
not exist.** An empty folder under a `file:` location, or one holding only dot-files, is not an
empty list: a directory read of it is -32602, `<uri> is not a directory resource`, as a read of a
file's URI or of an unknown URI is. A `cursor` is -32602, `Invalid cursor`.

## Files and MIME types

- **Skipped:** every file and folder whose name starts with `.` (`.DS_Store`, `.git`). Symbolic
  links are followed, and a link loop or a link whose target does not exist fails startup. A link
  is served as its target, wherever that is: a link to `/etc/hosts` inside a skill folder serves
  `/etc/hosts`, so link only to what you mean to publish.
- **Text or binary:** a file that is valid UTF-8 is served as text, byte for byte, its byte order
  mark and line endings kept; any other file as a base64 blob. The digest and size are over the raw
  bytes either way.
- **MIME type:** `SKILL.md` is `text/markdown`. Other files take theirs from the extension, in any
  case: `md` and `markdown` are `text/markdown`, `txt` `text/plain`, `json` `application/json`,
  `yaml` and `yml` `application/yaml`, `xml` `application/xml`, `html` and `htm` `text/html`, `css`
  `text/css`, `js` and `mjs` `text/javascript`, `ts` `text/x-typescript`, `py` `text/x-python`, `sh`
  `text/x-shellscript`, `java` `text/x-java`, `csv` `text/csv`, `png`, `jpg` and `jpeg`, `gif`,
  `webp` and `svg` their `image/` types, and `pdf` `application/pdf`. Any other text file is
  `text/plain` and any other binary file `application/octet-stream`. clew keeps its own table
  rather than ask the JDK, whose guesses differ between platforms and in a native image.
- **File names** may hold only letters, digits and `- . _ ~ ! $ & ' ( ) * + , ; =`, so a file's URI
  is its path with nothing encoded, and a host resolving a relative link gets the same string. A
  space or an accented letter fails startup:

    ```text
    Skill 'weather-reports' (file:/app/target/classes/skills/weather-reports/): file 'notes v2.md' has a character a skill URI cannot carry unencoded (' ' at index 5); rename it using letters, digits and - . _ ~ ! $ & ' ( ) * + , ; =
    ```

- **Warned about and ignored:** a file under a location that belongs to no skill
  (`skills/README.md`), a folder holding `skill.md` or another spelling of `SKILL.md`, and a
  configured location that holds no skills. A `SKILL.md` directly in a location, with no folder of
  its own, fails startup.

## Frontmatter

`SKILL.md` must be UTF-8 with no byte order mark, start with a `---` line, then the YAML
frontmatter, then a closing `---` line; the body after it is not checked. clew serves the
frontmatter as JSON, every key the author wrote, in order.

| Field | Rule |
|---|---|
| `name` | Required, a string: 1 to 64 of `a-z`, `0-9` and `-`, with no leading, trailing or doubled `-`, and equal to the skill's folder name |
| `description` | Required, a string of 1 to 1024 characters: what the skill does and when to use it |
| `compatibility` | Optional, a string of at most 500 characters |
| `allowed-tools` | Optional, a string |
| `metadata` | Optional, a mapping of strings to strings. A key starting `io.modelcontextprotocol/` logs a warning: the prefix is reserved for MCP extensions, which define none yet |
| Anything else | Any value the quoting rule below accepts |

Lengths count Unicode code points. A frontmatter that breaks a rule fails startup naming the skill,
where it came from and the fix, as `name 'Weather' must be 1 to 64 characters of a-z, 0-9 and '-',
with no leading, trailing or doubled '-'; rename it`.

### Quoting

A host re-parses the `SKILL.md` it reads with whatever YAML library it has, and compares the
result with the frontmatter clew sent; if they differ, it refuses the skill, and nothing at the
server says so. Hosts do not all read YAML alike: PyYAML and classic SnakeYAML read YAML 1.1,
others the YAML 1.2 core schema, and Jackson's YAML module reads close to the YAML 1.2 JSON schema.
So clew refuses, at startup, any unquoted value that one of them could read differently.

**The rule:** a plain (unquoted) scalar, key or value, must read the same under YAML 1.1, the YAML
1.2 core schema and the YAML 1.2 JSON schema. So the only unquoted values that are not strings are:

- empty, and lowercase `null`: null;
- lowercase `true` and `false`;
- JSON integers, `-?(0|[1-9][0-9]*)`, such as `0`, `10` and `-7`;
- JSON floats with a fraction and, if any, a signed exponent, such as `1.5`, `-0.25` and `1.5e+3`.

Every other plain scalar that some schema reads as a non-string is refused, and anything else is a
string everywhere (`name: weather-reports`, a sentence). What each reads:

| Unquoted | YAML 1.1 (PyYAML) | YAML 1.2 core | YAML 1.2 JSON (Jackson) |
|---|---|---|---|
| `yes`, `on`, `OFF` | `true`, `true`, `false` | string | string |
| `010` | 8 | 10 | string |
| `0o17` | string | 15 | string |
| `0b101` | 5 | string | string |
| `1:30` | 90 | string | string |
| `1_000` | 1000 | string | string |
| `1e3` | string | 1000.0 | 1000.0 |
| `-0x1F` | -31 | string | string |
| `2026-01-01` | a date | string | string |
| `.inf` | infinity | infinity | an error |
| `1.0e+400` | infinity | infinity | infinity |
| `Null` | null | null | string |
| `~` | null | null | string |
| `TRUE` | `true` | `true` | string |
| `+3` | 3 | 3 | string |
| `0x1F` | 31 | 31 | string |
| `.5` | 0.5 | 0.5 | string |
| `-.5` | string | -0.5 | string |
| `1.5_0` | 1.5 | string | string |
| `=` | an error (YAML 1.1's value type) | string | string |
| `1.` | 1.0 | 1.0 | 1.0 |

clew refuses every one of them unquoted. `1.` reads alike in all three, but it is not a number as
JSON writes one, and clew accepts only JSON's own numbers: write `1.0`. The 1.1 booleans are
refused in every spelling YAML 1.1 gives them, `y` and `n` included. Each refusal names the file, the line, the key and the
value:

```text
file:/app/target/classes/skills/weather-reports/SKILL.md: line 4: 'version: 1e3' is read differently by YAML 1.1 and YAML 1.2 hosts; quote it
file:/app/target/classes/skills/weather-reports/SKILL.md: line 5: 'released: 2026-01-01' is an unquoted date, which YAML 1.1 hosts read as a timestamp; quote it
file:/app/target/classes/skills/weather-reports/SKILL.md: line 6: 'enabled: TRUE' is read differently by YAML hosts; quote it
file:/app/target/classes/skills/weather-reports/SKILL.md: line 7: 'reviewer: ~' is read differently by YAML hosts; write null or quote it
```

Quote the value (`version: "1e3"`, `released: '2026-01-01'`) to make it a string, or write it the
one way every host reads alike (`enabled: true`, `reviewer: null`). A block scalar (`|` or `>`) is
always a string. `metadata` values must be strings, so `version: 1.0` there fails with
`metadata.version must be a string; quote it`.

The YAML features hosts need not share are refused too: anchors and aliases, merge keys (`<<`),
tags (`!!str`), more than one document, a key written twice, and a key that is not a string.

### `allowed-tools` as a list

`allowed-tools` is one string of tool names separated by spaces. A YAML list fails startup with
`allowed-tools must be a string; write the tools on one line separated by spaces`:

```yaml
# refused
allowed-tools:
  - get_weather
  - get_forecast
```

```yaml
# accepted
allowed-tools: get_weather get_forecast
```

## Limits and memory

A host loads at most 512 files and 16 MiB per skill, so clew refuses a skill over either, nested
skills' files counted:

```text
Skill 'weather-reports' (file:/app/target/classes/skills/weather-reports/): 530 files and 2.1 MiB, nested skills' files counted; a host loads at most 512 files and 16 MiB per skill; split it or remove files
```

clew holds every skill file in memory for the life of the server, several times over (its bytes,
its text and the prebuilt answer to a read). Keep large assets out of skills: a skill is
instructions, and a host reads whatever it needs of it.

## Locations

`clew.skills.locations` lists the Spring resource locations clew looks for skills in. The default
is `classpath*:skills/`, `src/main/resources/skills/` in a Maven or Gradle project. Setting the
property replaces the default, so list `classpath*:skills/` too if the application keeps skills of
its own there:

```yaml
clew:
  skills:
    locations:
      - classpath*:skills/
      - classpath*:acme-billing-skills/
      - file:/opt/skills/
```

- **Every location starts with `classpath*:`, `classpath:` or `file:`.** A location with no prefix,
  such as `/opt/skills`, fails startup: Spring would resolve it against the application's resource
  loader, not the file system.
- **Normalised before use:** a missing trailing `/` is added, and a leading `/` after `classpath:`
  or `classpath*:` is dropped, so `classpath*:/skills` is `classpath*:skills/`.
- **A location that does not exist fails startup** (the default may be absent):

    ```text
    clew.skills.locations: 'classpath*:acme-billing-skills/' does not exist; create it or remove it from the list (a jar built without directory entries cannot be found this way)
    ```

    A classpath location is found through its folder's entry in each jar, so **a jar built without
    directory entries cannot be found by a classpath location.** Maven and Gradle write them by
    default.

- Prefer `classpath*:` to `classpath:`, which finds the folder in the first jar or directory that
  has it and no other.

### The jar rule

The default location serves only the application's own skills. For a `classpath:` or
`classpath*:` location whose normalised path is `skills/`, clew serves a folder that is:

- a directory (`target/classes`, `build/resources/main`, `src/test/resources` in tests, an IDE's
  output folder);
- inside the boot jar's `BOOT-INF/classes` or an executable war's `WEB-INF/classes`;
- inside the jar holding the application's main class (the class with `@SpringBootApplication`):
  the extracted layout of `java -Djarmode=tools -jar app.jar extract`, run as
  `java -jar app/app.jar`, or a shaded jar.

It ignores a `skills/` folder inside any other jar, logging a warning that names the jar. So a
library cannot add skills to an application by being on its classpath. Every other location is
taken whole, jars included.

**A library's skills belong in a folder of their own**, which the library documents and the
application lists, such as `classpath*:acme-billing-skills/`. Don't rely on `skills/` in a library:
a sibling module of a multi-module build is a directory in the IDE, under `spring-boot:run` and in
tests, so its `skills/` is served there, but it is a jar inside the boot jar, where it is ignored.
The everything example does this: its skill lives in `everything-core`, a library jar inside both
apps, under `labyrinth-skills/`, and each app sets
`clew.skills.locations=classpath*:labyrinth-skills/`.

### Skills from the file system

A `file:` location serves skills an operator puts on disk, with no rebuild:
`clew.skills.locations=classpath*:skills/,file:/opt/skills/`. A Kubernetes ConfigMap or Secret
mounted there works: its `..data` and timestamped entries start with `.` and are skipped, and the
links to them are followed. clew reads the files at startup, so restart the application to serve
a change.

## Not in `resources/list`

Skill files are resources, read with `resources/read`, but clew leaves them out of
`resources/list`. The spec gives `resources/list` no role for skills; a host finds them through
`skills/list` and loads them through its verified skill-loading path, which checks every digest and
the frontmatter, and that path should be the only way in. A server with a few skills of twenty
files each would also flood a listing the model may see.

The MCP conformance suite (0.2.0) has two SHOULD checks that look for a `SKILL.md`'s name and
description in `resources/list`, so they warn against clew. clew sets both, and a directory read
shows them; the checks are tracked upstream in
[modelcontextprotocol/conformance#645](https://github.com/modelcontextprotocol/conformance/issues/645).

A `@ClewResource` whose URI is a skill file's fails startup. A `@ClewResourceTemplate` that matches
a skill file's URI never sees it: the skill file is served.

## Caching

Every Skills result and every read of a skill file carries `resultType` `complete`, `cacheScope`
`public` and `ttlMs` from `clew.skills.ttl`, five minutes by default, so a host may keep a result
that long. A negative value fails startup.

## The development loop

clew reads skills once, at startup; there is no reload mode. Spring Boot DevTools makes a restart
the loop: it restarts the application when a file under `target/classes` changes, so an edit to a
skill under `src/main/resources/skills/` restarts it once your IDE's build (or
`mvn process-resources`) copies it to `target/classes/skills/`. Add DevTools as an optional
dependency, which leaves it out of the packaged jar:

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-devtools</artifactId>
  <optional>true</optional>
</dependency>
```

Turn caching off in a `dev` profile, so a host does not keep an old copy between restarts:

```yaml
# application-dev.yml
clew:
  skills:
    ttl: 0
```

A skill in a `file:` location is not on the classpath; add its folder to
`spring.devtools.restart.additional-paths` (`spring.devtools.restart.additional-paths=/opt/skills`)
to restart on its changes.

## Pointing `clew.server.instructions` at a skill

A server's instructions may name a skill's URI, which the spec allows:

```properties
clew.server.instructions=Trailhead trip planning. Load skill://trip-planning/SKILL.md before planning a trip; call find_trails to look up trails.
```

A host that implements the extension can confirm the URI with `skills/get` and load the skill as
it would one it listed. This matters most for hosts that don't implement the extension yet: their
model can still read the URI from the instructions and fetch the skill with `resources/read`,
following its relative links. It gets the content, but no digest or frontmatter is verified, and
the skill does not join the host's own list of skills.

**Hosts at the time of writing:** fast-agent lists clew's skills, loads them and verifies every
digest and size. Claude Code connects to clew but does not implement the extension: it never calls
`skills/list`, yet its model loaded a skill through `resources/read`, from the URI in the server's
instructions. Both [examples/skills](https://github.com/jwcarman/clew/tree/main/examples/skills) and
the everything example point their instructions at their skill.

## Skills are open to every caller

There are no per-caller or confidential skills: every skill is served to every caller who can reach
the server (with [`clew-oauth2`](security.md), every caller with a valid token), and method security
does not apply, since a skill has no handler method. That is why its results are `public`. Keep
anything confidential out of skills and behind tools, which [method security](security.md#method-security)
guards.

## Native images

Classpath locations are resolved when the image is built: clew walks them with the same rules,
the jar rule included, and registers a resource hint for each skill file's exact path, so clew's
hints never add a dependency's `skills/`. They add no other classpath skill files, so set the
classpath locations before building the image: changing them at run time cannot add a skill. A native
image cannot tell which jar a resource came from, so if a dependency's own native resource
configuration includes its `skills/` files, the default location serves them there, where the JVM
ignores them with a warning. `file:` locations are read at startup, as on the JVM. See
[Native Image](native-image.md).

## Not supported yet

- **Dynamic skills**, generated per read (the spec's `"resources": "dynamic"`).
- **Per-caller skills**, filtered by who is calling.
- **Reloading** skills in a running server: restart it (see
  [the development loop](#the-development-loop)).
- **Pagination:** `skills/list` and `resources/directory/read` answer in one page.
