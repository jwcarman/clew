# clew Skills extension design

Status: approved 2026-12-21 · Date: 2026-12-21 · Author: James Carman · Target: 0.3.0 (moved from 0.2.0 on 2026-12-21) ·
Reviewed: builder check; Fable (2026-12-21)

## 1. Intent and why

The Skills extension (`io.modelcontextprotocol/skills`, SEP-2640, `modelcontextprotocol/ext-skills`,
Final; spec ext-skills v0.1.0) lets a server ship Agent Skills: folders with a `SKILL.md` (YAML frontmatter, then
instructions) and supporting files, which a host loads into the agent when the task calls for them.
Its own pitch includes "shipping the instructions for using a server together with the server
itself".

James wants it in 0.3.0, the release after MCP Apps (0.2.0), as part of keeping clew at the state of the art. Like Apps
and tasks it goes in the engine. It is written against 2026-07-28 from the start (per-request
capabilities, `server/discover`, `ttlMs`/`cacheScope`, `resultType`), so it fits clew's model with
no translation.

**Success:** a developer drops `src/main/resources/skills/weather-reports/SKILL.md` (plus any files
beside it) into a clew app; a Skills host lists it, loads it on demand and verifies every file. No
annotation, no configuration. Startup fails, naming the fix, for anything a host would reject.

## 2. Goals, non-goals, anti-goals

**Goals**
- Everything the spec (ext-skills v0.1.0) asks of a server: `skills/list`, `skills/get`,
  `resources/directory/read` (declared with `directoryRead: true`), skill files as resources under
  `skill://`, complete manifests with `sha256` digests and sizes, verbatim frontmatter, the spec's
  error codes and messages, `resultType`, `ttlMs` and `cacheScope` on every result.
- Zero-ceremony skills from a folder; skills from a filesystem location for operators.
- Every rule a host enforces (names, limits, frontmatter that re-parses identically, manifest
  completeness) checked at startup.
- Native images; a showcase skill; a guide; the conformance suite's Skills scenarios.

**Non-goals (0.3.0)**
- Dynamic skills (`"resources": "dynamic"`, content generated per read). See §9.
- Per-caller or confidential skills (filtering lists or reads by identity). See §9.
- Reloading skills in a running server: devtools restarts cover the dev loop (§5.7).
- Pagination: one page, as clew's other lists (§5.3).
- A client side. clew is a server.
- Checking skill *content* beyond the frontmatter rules.

**Anti-goals**
- Skills appearing **by accident** because a library jar happens to contain a `skills/` folder.
  This is accident prevention, not an attack defence: a malicious dependency already runs
  in-process and could register tools. So the rule is cheap (§5.1), and every skill's origin is
  logged.
- Serving bytes, or frontmatter, that differ from what the manifest promises: hosts reject the
  skill, and the user sees a broken skill with no server-side error.
- A second registration system: skill files are resources in the existing `ResourceRegistry`,
  through the same static-content resource kind Apps introduces, with its observability and audit.
- Anything the spec forbids: guessing from the URI scheme, incomplete manifests, curated
  frontmatter.

## 3. Constraints and spec facts

- `clew-engine` stays Spring-free and YAML-free: autoconfigure finds files and parses frontmatter;
  the engine receives skills as data (path, frontmatter as a JSON tree, files with bytes) and
  assigns each file's MIME type itself (`SkillMimeTypes`).
- clew facts: `MethodRegistry` registers methods; `TaskHandlers` registers its methods only when a
  task tool exists, the precedent here. `ResourceHandlers.registerWith` freezes the registry and
  registers nothing when it is empty. `ResourceSignature` requires a `HandlerMethod`; `ttlMs` and
  `cacheScope` on reads come only from a handler-returned `ReadResourceResult`. `VisibleList`
  rejects any `cursor`. `DiscoverHandler.capabilitiesFor(..., boolean tasks)` builds `extensions`.
  `Resource` has `size`; nothing computes digests today. `CacheScope` is `PUBLIC`/`PRIVATE`;
  `ResultType.COMPLETE` exists. `ClewRuntimeHints` registers `prompts/**`;
  `ClewHandlerAotProcessor` registers per-path hints. No classpath resource scanning exists yet.
  `HeaderSafe.requireUri` needs printable-ASCII resource URIs (for `Mcp-Name` on
  `resources/read`). Autoconfigure has no YAML dependency.
- Spec facts (ext-skills v0.1.0, the released spec; `specification/beta/skills.mdx`, where "beta" is only
  the folder name; SEP-2640 is Final):
  - Server declares `extensions["io.modelcontextprotocol/skills"] = {"directoryRead": true}` in
    `server/discover`, and MUST also declare `resources`. Clients call only after seeing it. No
    client settings are defined (open PR #188 proposes some).
  - `skills/list` (paginated) → `{skills: Skill[], nextCursor?}`; `skills/get {uri}` (the SKILL.md
    URI) → `{skill}`. Both `CacheableResult`: `resultType: "complete"`, `ttlMs` and `cacheScope`
    REQUIRED. Example: `ttlMs: 300000`, `cacheScope: "public"`.
  - `Skill = {uri, frontmatter: {name, description, ...}, resources: SkillResource[] | "dynamic",
    _meta?}`; `SkillResource = {uri, digest: "sha256:<64 lowercase hex>", size}`. The array is the
    complete manifest including SKILL.md, and "completeness extends to nested skills": an enclosing
    skill lists a nested skill's files too. Never split across pages. `skills/get` answers for every
    served skill, listed or not.
  - Hosts verify each file's digest and size, treat a read of an unlisted file as a verification
    failure, and re-parse the served `SKILL.md`, comparing its frontmatter with the entry's;
    any mismatch means the skill is not loaded. `SKILL.md` MUST begin with YAML frontmatter.
  - URIs: `skill://<skill-path>/<file-path>`; `<skill-path>` may be nested (`acme/billing/refunds`);
    its last segment MUST equal `frontmatter.name`; the first segment SHOULD be a valid RFC 3986
    reg-name; no trailing slash on directories. Relative references resolve "as a filesystem path
    would"; no encoding is defined.
  - `frontmatter` is the YAML "rendered verbatim as a JSON object", every field the author wrote.
  - SKILL.md MIME SHOULD be `text/markdown`; others "the `mimeType` appropriate to their content".
  - `resources/directory/read {uri, cursor?}` → direct children (`inode/directory` for
    subdirectories), cacheable.
  - Limits per skill: 512 resources, 16 MiB; servers SHOULD NOT serve a skill over either.
  - Errors: -32602 for an unknown skill, an unknown or non-directory directory URI, an unserved skill
    file; -32603 internal. Example message: "No skill is served at skill://…/SKILL.md".
  - Agent Skills rules (agentskills.io): `name` 1–64 chars, `[a-z0-9-]`, no leading, trailing or
    doubled hyphen, equal to the folder name; `description` 1–1024 chars; `compatibility` ≤500;
    `metadata` string→string; `allowed-tools` a space-separated string (hosts ignore it for MCP
    skills unless the user approves). `metadata` keys under `io.modelcontextprotocol/` are reserved.
  - Silent: whether skill files appear in `resources/list` (directories "need not appear");
    ordering; per-caller lists.

## 4. Approaches considered

- **A. In the engine, as tasks and Apps are** (my call, following James's choice for Apps): model
  types in `clew-model`, a skill registry and the three methods in the engine, file discovery and
  YAML in autoconfigure. Only this can register the methods conditionally, write the discover entry
  and keep skill files in the resource registry.
- **B. Skills as plain resources only** (no new methods). Rejected: the spec makes `skills/list`
  and `skills/get` MUST, and hosts don't treat `skill://` resources as skills without them.
- **C. A `@ClewSkill` annotation as the primary way** (airlift's approach). Rejected as the
  primary way: a skill is a folder of files, and a folder is the natural, tool-friendly form
  (authors copy skills between Claude Code, repos and servers unchanged). Annotations only make
  sense for dynamic skills, which are deferred.

## 5. Design

### 5.1 Where skills come from

`clew.skills.locations`: a list of Spring resource locations, each the root of a skills tree.
Default `classpath*:skills/`.

- **A skill** is any directory under a root that contains `SKILL.md` (exact case). Its skill path
  is the directory's path relative to the root (`<root>/acme/billing/refunds/SKILL.md` →
  `acme/billing/refunds`).
- **Its files are every file below its directory**, nested skills' files included (the spec's
  completeness rule). A nested skill also gets its own entry, so the same file can appear in two
  manifests. Limits count over the full set.
- **Skipped while walking:** every dot-prefixed file and directory (`.DS_Store`, `.git`, and the
  `..data` and `..<timestamp>` entries of a Kubernetes ConfigMap or Secret volume). Symlinks are
  followed; a loop fails startup.
- **WARN and ignore:** files under a root that belong to no skill (`skills/README.md`); a
  directory holding `skill.md` in another case; a configured location that exists but holds no
  skills.
- **Locations are normalised** before use: a missing trailing `/` is added and a leading `/` after the
  prefix is dropped, so `classpath*:/skills` is `classpath*:skills/`.
- **The application's own, by exclusion.** For the default location in any spelling (a `classpath:` or
  `classpath*:` location whose normalised path is `skills/`), clew accepts roots that
  are filesystem directories (`target/classes`, `build/resources/main`, `src/test/resources` in
  tests, IntelliJ's output) or the boot jar's `BOOT-INF/classes`, and ignores roots inside any other
  jar (`BOOT-INF/lib/*.jar`, any `jar:` on a plain classpath), logging a WARN that names the jar and
  how to opt in. There is no main-class detection. One difference between launch modes remains and the
  guide states it: a sibling module is a directory in the IDE, under `spring-boot:run` and in tests, so
  its `skills/` is served there, but it is a jar in the boot jar and is ignored. A library's skills
  belong in a folder of their own that the application lists.
- **Opting in to a library's skills:** list a location naming it, such as
  `classpath*:acme-billing-skills/` (a folder the library documents). Locations other than the
  default are taken whole, jars included.
- **Filesystem:** `file:/opt/skills/` serves skills an operator mounts, with no rebuild.
- **Origins are logged** at INFO, one line per skill with its URL, so nothing is silent.
- No skills found anywhere: the extension is not declared and its methods are not registered (the
  tasks precedent), so clients see -32601 and nothing changes for apps without skills.
- Two skills with the same skill path fail startup, naming both origins. Two with the same `name`
  under different paths are allowed (the spec says names SHOULD be unique and hosts MUST NOT assume
  it); clew logs a WARN.

### 5.2 Skill files as resources

At startup autoconfigure reads every file of every skill and hands the engine, per skill: the skill
path, the frontmatter tree, and each file's relative path and bytes. The engine assigns each file's
MIME type (`SkillMimeTypes`, below), computes each file's `sha256` digest and size once and builds
the `Skill` entries.

- **The static-content resource kind.** Each file is registered in `ResourceRegistry` as
  `skill://<skill-path>/<file-path>` through the method-less, prebuilt resource kind the Apps
  design introduces for convention views: the registry entry carries its prebuilt
  `ReadResourceResult` (with `ttlMs` and `cacheScope`), and a read returns it with no binding or
  replay round, but with the usual observation and audit. Skills and Apps share this kind and its
  one listing predicate (Apps hides by capability, Skills always), not two flags. The builder
  designs the kind once, in whichever feature lands first (Apps).
- **Served from the bytes read at startup,** so what a host downloads always matches the manifest.
- **Text or blob by content:** a strict UTF-8 decode (`CodingErrorAction.REPORT`, as
  `PlaceholderPromptTemplates.load` does) decides. Valid UTF-8 is `TextResourceContents` with the
  decoded text, byte for byte (BOM and line endings kept); anything else is `BlobResourceContents`.
  The digest is over the raw bytes either way.
- **MIME label:** assigned in the engine by `SkillMimeTypes`, not handed over by autoconfigure.
  `SKILL.md` is `text/markdown`. Others come from a small extension table that clew
  owns (`md`, `txt`, `json`, `yaml`/`yml`, `xml`, `html`, `css`, `js`, `ts`, `py`, `sh`, `java`,
  `csv`, `png`, `jpg`, `gif`, `svg`, `pdf`; the builder rounds it out), with `text/plain` for
  unknown text and `application/octet-stream` for unknown binary. No JDK guessing (platform- and
  native-dependent).
- **Resource metadata:** `SKILL.md`'s `name` and `description` come from its frontmatter; other
  files use their file name.
- **Not in `resources/list`** (confirmed by James, 2026-12-21). The spec gives `resources/list` no role
  for skills, and the host's verified skill-loading path should be the only way skills are found; the
  conformance suite's two checks that look for `SKILL.md` there are recorded as expected failures.
  Hosts find skill files through `skills/list`; a server with a few
  skills of twenty files each would otherwise flood a listing the model may see.
- **Lookup is by exact URI:** the registry's string match on the URIs clew built. Nothing maps a
  request URI to a path, so traversal, percent-encoded or trailing-slash variants simply don't
  match (-32602). A user `@ClewResource` with the same URI as a skill file fails startup naming the
  skill file. A user resource template matching a skill URI loses to it (static entries win, as
  today).
- **No `Mcp-Name` mirror** for `skills/get` and `resources/directory/read`: the spec defines none,
  and `HeaderValidator` ignores methods without one. `resources/read` of a skill file mirrors as
  any read does.

### 5.3 Methods and discovery

Registered only when at least one skill exists:
- **`skills/list`:** all skills, in skill-path order, one page, no `nextCursor`. Prebuilt once. A
  `cursor` in the request is rejected with -32602 "Invalid cursor", as clew's other lists do.
- **`skills/get {uri}`:** the skill whose SKILL.md URI is exactly `uri`; otherwise -32602
  `"No skill is served at <uri>"`. A missing or non-string `uri` is -32602 too.
- **`resources/directory/read {uri}`:** for `skill://<skill-path>`, every directory inside a
  skill, and every namespace directory above skills (`skill://acme`, which holds skills but is
  none itself): the direct children as `Resource` descriptors (`uri`, `name`, `mimeType`, `size` for
  files; `mimeType: "inode/directory"` for subdirectories). One page; prebuilt. Anything else,
  files included, is -32602 `"<uri> is not a directory resource"`. All children come in the one page,
  sorted by URI. Directories are derived from the files clew serves, so a folder with no served file
  below it (an empty folder under a `file:` location) does not exist. A `SKILL.md` child carries its
  frontmatter `name` and `description`, the only place a client sees that metadata.
- **`server/discover`:** `extensions["io.modelcontextprotocol/skills"] = {"directoryRead": true}`,
  and `resources` (always present here, since skill files are resources). One change to
  `DiscoverHandler.capabilitiesFor`, shared with Apps: it takes the extensions map, which the
  scanner builds from every extension in use (tasks, Apps, Skills), instead of one boolean per
  extension. Apps lands it first.
- **No client capability is required.** The spec defines none; clew answers every client.

### 5.4 Caching and access

Every Skills result and every skill-file read carries `resultType: "complete"`, `cacheScope:
public` and `ttlMs` from `clew.skills.ttl` (default 5 minutes, the spec's example).

Skills are open to every caller who can reach the server, like Apps' convention views: there are no
per-caller or confidential skills in 0.3.0. Put anything confidential behind tools, which method
security guards. `public` is right only while skills are the same for every caller; per-caller
skills (§9) must change it.

### 5.5 Frontmatter

Hosts re-parse the served `SKILL.md` and compare, so clew must read it the way they do: a **YAML
1.2 core-schema** parser, not SnakeYAML's YAML 1.1 (which turns `yes`, `on`, `010`, `1:30`, `1_000`
into booleans and numbers that 1.2 parsers read differently). The builder picks it: Jackson 3's
YAML module if it parses with 1.2 core-schema semantics (it would hand back a JSON tree directly,
and Spring Boot manages it), else SnakeYAML Engine with its core schema. Autoconfigure gains it as
a compile-scope, non-optional dependency.

- `SKILL.md` must begin with `---` on its first line (no BOM, nothing before it) and have a closing
  `---`. Startup fails otherwise.
- The result must be a mapping with string keys whose values are strings, finite numbers, booleans,
  null, lists or mappings of the same. Duplicate keys, merge keys, `.nan`/`.inf`, timestamps and
  any other non-JSON value fail startup naming the key and saying to quote it.
- **Hosts are not all YAML 1.2** (PyYAML and classic SnakeYAML are 1.1), and a host that reads a value
  differently rejects the skill with no server-side error. So an unquoted key or value that YAML 1.1 and
  the YAML 1.2 core schema read differently fails startup, naming the file, line, key and value and
  saying to quote it: the 1.1 booleans (`y`, `yes`, `no`, `on`, `off` in any case), numbers with a
  leading zero (`010`), `0o17`, `0b101`, signed or underscored hexadecimals, numbers with underscores
  (`1_000`), sexagesimals (`1:30`), and floats with an exponent unless they have a `.` and a signed
  exponent (`1e3`), a sign before a leading dot (`-.5`), underscores after the `.` (`1.5_0`), and `=`.
  Refused, never warned (James, 2026-12-21).
- **Hosts are not all core-schema either:** Jackson's YAML module reads the YAML 1.2 JSON schema, where
  only lowercase `null`, `true`, `false`, JSON integers and JSON floats are not strings. So a plain
  scalar, key or value, must read the same under the YAML 1.2 core schema, the YAML 1.2 JSON schema and
  YAML 1.1. The only non-strings accepted unquoted are: empty, `null`, `true`, `false` (lowercase),
  JSON integers (`-?(0|[1-9][0-9]*)`) and JSON floats with a fraction and, if any, a signed exponent
  (`1.5`, `-0.25`, `1.5e+3`). Any other spelling the core schema reads as a non-string (`Null`, `TRUE`,
  `False`, `+3`, `0x1F`, `.5`, `1.`, `+1.5`) fails startup: `'<key>: <value>' is read differently by
  YAML hosts; quote it`. A plain `~` fails with `write null or quote it`.
- The tree is passed through untouched, every key, in author order.
- Checked against Agent Skills (fail startup, naming the file and rule, with "quote it" where that
  is the fix): `name` and `description` present and YAML strings; `name` 1–64, `[a-z0-9-]`, no
  leading, trailing or doubled hyphen, equal to the skill path's last segment; `description`
  1–1024; `compatibility` ≤500 if present (lengths count Unicode code points); `metadata` string→string if present (`version: 1.0`
  unquoted fails, saying to quote it); `allowed-tools` a string if present. A `metadata` key under
  `io.modelcontextprotocol/` logs a WARN (reserved; the extension defines none).
- The instruction body after the frontmatter is not checked.

### 5.6 Startup checks

`IllegalStateException`, subject-problem-fix style, naming the skill's origin:
- Frontmatter: everything in §5.5, YAML errors with their line.
- A skill over 512 files or 16 MiB, nested skills' files counted; name the skill and its totals.
- Skill path: the last segment follows the `name` rule; namespace segments above it follow Apps'
  rule, lowercase `[a-z0-9._-]`, and do not start with `.`.
- File path segments: only RFC 3986 unreserved and sub-delim characters
  (`A–Z a–z 0–9 - . _ ~ ! $ & ' ( ) * + , ; =`), so the URI is the path with no encoding and a host
  resolving a relative reference gets the same string. Anything else fails with "rename it".
- Duplicate skill paths across locations; a user resource colliding with a skill file URI.
- A configured location that doesn't exist (the default may be absent).

### 5.7 The development loop

No reload mode: reloading would change the set of resources after the registry is frozen and the
discover entry is fixed. Instead:
- Spring Boot devtools already restarts when `target/classes/skills/**` changes; add
  `spring.devtools.restart.additional-paths` for a `file:` location. clew starts in well under a
  second, so the restart is the loop.
- `clew.skills.ttl=0` in the dev profile keeps hosts from caching between restarts.
The guide shows both.

### 5.8 The startup banner

A `skills` row like the other registry rows: count plus names (`skills 2  labyrinth-guide,
weather-reports`).

## 6. Native images

- **Classpath locations are resolved at AOT time:** the AOT processor walks them with the same
  rules as §5.1 and registers a resource hint for each skill file's exact path (never a blanket
  `skills/**`, which would embed dependencies' skills). Changing classpath locations at runtime in a
  native image has no effect; the guide says so. `file:` locations work at runtime with no hints.
  On the JVM with `spring.aot.enabled=true`, behaviour is the JVM's: the walk runs at startup.
- **Finding the files at runtime:** spike first. Spring's `PathMatchingResourcePatternResolver`
  walks GraalVM's `resource:` filesystem, so the plain runtime walk may just work with exact-path
  hints (the jar-exclusion check doesn't apply in a native image, where there are no jars). Only if
  it fails does the AOT phase write an index of the files, which the native runtime reads instead.
- Model types (`Skill`, `SkillResource`, `ListSkillsResult`, `GetSkillResult`,
  `ReadResourceDirectoryResult`) live in `clew-model` and get binding hints as all model types do.
- The native acceptance `everything` leg lists, gets and reads a skill and checks a digest.

## 7. Showcase and docs

- **everything image:** a `labyrinth-guide` skill: how to explore the labyrinth with the tools,
  when to use the durable `walk_the_labyrinth` task and how to follow its progress, with a
  `reference/rooms.md` supporting file and a nested skill inside it,
  `labyrinth-guide/expedition-planning`, to exercise skill-in-skill manifests and directory reads.
  The server's `instructions` point at it (`skill://labyrinth-guide/SKILL.md`), which the spec
  allows.
- **Spike S2 (hosts):** with Claude Code (public beta per ext-skills' self-reported list) and any
  second Skills host available, check that they list, load and verify clew's skills over
  2026-07-28. The official client matrix shows no Claude support yet; S2 records what works. It
  does not block the build: the spec, the ITs and the conformance suite are the acceptance target.
- **Conformance:** run the MCP conformance suite's Skills server scenarios in the gate. If the
  pinned suite has none, bump it; if the bump breaks unrelated scenarios, conformance for Skills
  moves to a follow-up and the ITs stand in.
- **Docs:** Guides → Skills (folders, locations and the jar rule, frontmatter rules and quoting,
  limits, the devtools loop, pointing `instructions` at a skill, skills being open to every
  caller, the spec version: ext-skills v0.1.0, SEP-2640 Final); Reference: `clew.skills.*` and the banner row; try-clew: the labyrinth
  guide; CHANGELOG `### Added`.

## 8. Testing

- Engine: digests and sizes (known vectors); manifests include SKILL.md and nested skills' files;
  `skills/list` order, one page, cursor rejected; `skills/get` for listed and nested skills,
  unknown URI message, missing `uri`, URI variants (encoded, trailing slash, `..`) not matching;
  directory reads for skill roots, inner directories, namespace roots, files (rejected), unknown
  URIs; `resultType`, `ttlMs`, `cacheScope` on every result; skill files absent from
  `resources/list` yet readable; methods and discover entry absent with no skills; discover with
  tasks, Apps and Skills together; collisions with user resources.
- The `SKILL.md` descriptor's `name` and `description` on a directory read (the suite cannot see them).
- Wire fidelity: for every fixture, hash the content as sent (UTF-8 bytes of `text`, decoded
  `blob`) and compare with the manifest, with BOM, CRLF and non-UTF-8 fixtures; parse the served
  `SKILL.md` with an independent YAML 1.2 parser and compare with the entry's `frontmatter`.
- Autoconfigure: discovery (nested namespaces, skill-in-skill, multiple locations, `file:`,
  paths joined with `/` from name elements, never a platform separator or an encoded URL path, every
  spelling of the default location), dot-entries skipped, a ConfigMap-style layout, the jar rule (a jar root
  ignored with a WARN, served when its location is listed), every §5.5 and §5.6 failure message,
  limits counted with nested files.
- A boot-jar IT: the everything app as a real `java -jar`, its own skills served, a dependency
  jar's `skills/` ignored.
- HTTP: `resources/read` of a skill URI with `Mcp-Name`.
- Native: the per-path hints (AOT processor tests) and the native leg.
- Conformance: the suite's Skills scenarios.

## 9. Later

- **Dynamic skills:** a `@ClewSkill` method (or a bean API) generating SKILL.md per read, with
  `"resources": "dynamic"`; needs directory reads to list generated files. Wait for a user.
- **Per-caller skills:** reuse method security or a property-based rule to filter lists and reads;
  `cacheScope` becomes `private`, and prebuilt lists filter like `VisibleList`.
- **Reload** in a running server, if devtools restarts ever prove too slow.
- **Pagination,** list filtering (ext-skills #99) and progressive discovery (#122) when the spec
  grows them.
- **Client capability** settings if PR #188 lands.

## 10. Left to the builder

- The YAML 1.2 parser (§5.5); the full MIME table; whether native needs the index (§6 spike).
- The static-content resource kind's shape, designed once with Apps.
- Internal names (skill registry, `SkillsExtension`), beyond the public names fixed here: the
  `clew.skills.*` properties (`locations`, `ttl`), the default `classpath*:skills/`, and the model
  type names, which follow the spec's.
