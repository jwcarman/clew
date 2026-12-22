# clew 0.3.0 Skills: native spike results

Does a GraalVM native image find, read and serve skills from the classpath with the
runtime walk alone, or does it need a build-time index of skill files?

**Answer:** the runtime walk works in a native image once it drops folder entries that
have no trailing `/`. No index was needed.

## Command

```
./native-acceptance.sh --leg everything --leg conformance --host hodor
```

Host: hodor (Linux x86_64), GraalVM `native-image` 25.0.5.1 (Liberica NIK 25).

## Run 1: commit 716ac707, both legs fail at startup

The walk found the skills, but both binaries failed at startup while reading them:

```
java.io.UncheckedIOException: java.nio.file.FileSystemException:
    skills/conformance-fixture/reference -> is a directory
  at SkillLoader.bytesOf(SkillLoader.java:113) <- SkillLoader.read:87 <- load:70
  at FileSystemResource.getInputStream <- NativeImageResourceFileSystem.newInputStream
```

**Cause.** In a native image, `getResources(rootUrl + "**")` returns `FileSystemResource`s
over `NativeImageResourceFileSystem` (`resource:` URLs). A folder's URL there has no
trailing `/`. `SkillLocations.walkJar` used a trailing `/` to tell folders from files.
That is correct for jar entries and directory walks, so the JVM tests never hit the
problem. The walk therefore kept the `reference` folder as a file, and `SkillLoader`
failed when it tried to read it.

## Fix (commit 6d61012b)

`walkJar` now treats an entry as a folder when its URL ends in `/` (jar entries) or
when it is a `FileSystemResource` whose path is a directory (native-image entries).
This is the narrowest test that fits both. A file that cannot be read still fails at
load, so real errors stay visible.

The AOT processor finds its resource hints through the same `SkillLocations`, and
`SkillLoader` reads only what the walk returns. No other code made the same assumption.

Test: `SkillLocationsTest.Resource_file_systems`. A zip file system lists its folders
the same way a native image does (no trailing `/`). The test points the walk at one
through a small `PathMatchingResourcePatternResolver` subclass that lists every path,
folders included. Before the fix, the walk returned `["SKILL.md", "reference",
"reference/forecast.md"]` and warned that the skill folder belonged to no skill. After
the fix, it returns `["SKILL.md", "reference/forecast.md"]` with no warnings.

## Run 2: commit 6d61012b, both legs pass

| Leg | Result | Tests | Image build | Binary |
|---|---|---|---|---|
| conformance | PASS | 191/199 (the rest are listed expected failures) | 1m33s | 101 MiB |
| everything | PASS | 44/44 | 2m58s | http 104 MiB, stdio 72 MiB |

These results cover the skills scenarios of `EverythingHttpRemoteIT` (discover, `skills/list`,
`skills/get` of the nested skill, skill files absent from `resources/list`), run against the
native http binary. They also cover the conformance Skills scenarios (`sep-2640-skills-enumeration`,
`-manifest`, `-directory`). Only the two SHOULD `skillmd-metadata` checks failed, and both are
listed in `expected-failures-skills.yaml`.

Startup and RSS, everything leg (median of 3 runs; the conformance leg does not measure these):

| App | JVM startup | Native startup | JVM RSS | Native RSS |
|---|---|---|---|---|
| http | 2605 ms | 113 ms | 496 MiB | 125 MiB |
| stdio | 1958 ms | 65 ms | 476 MiB | 84 MiB |

## Index

Not needed. In a native image the runtime walk finds both the default location
(`classpath*:skills/`) and the everything example's `classpath*:labyrinth-skills/`.
`META-INF/clew/skills.idx` was not built.

# Spike S2: Skills hosts

`examples/skills` (commit 77a11db5) ran from its jar on port 8094. The host connected with
`--url http://127.0.0.1:8094/mcp`.

| Host | Reaches the server over 2026-07-28 (no `initialize`) | Calls `skills/list` | Sees `directoryRead` | Loads `SKILL.md` | Reads `reference/permits.md` | Verifies digest and size |
|------|------|------|------|------|------|------|
| fast-agent 0.11.2 (MCP Python SDK 2.4.0) | Yes (`--mcp-protocol modern`) | Yes | Yes | Yes | Yes | Yes, no complaint |
| Claude Code 2.1.352 (desktop, agent-sdk 0.3.345) | Yes (`server/discover`) | No | No | Yes, as a plain resource | Yes, as a plain resource | No |

How it was run: `uvx --from fast-agent-mcp fast-agent go --url ... --mcp-protocol modern --model
passthrough --no-shell`. No language model was involved: the `passthrough` model calls fast-agent's
`read_mcp_skill` tool directly (`***CALL_TOOL read_mcp_skill {...}`).

- **Listing.** fast-agent lists `trip-planning` under the server with `directory_read="true"` and
  `manifest="static"`, and shows the description from the frontmatter.
- **Loading.** `read_mcp_skill` with the SKILL.md URI returns the skill with revision
  `sha256:7b3e2e00…` and names `reference/permits.md` as its one companion file.
  `read_mcp_skill` with `path="reference/permits.md"` returns that file with `mime_type="text/markdown"`.
- **Verification.** fast-agent's `read_mcp_skill` checks each read against the manifest: byte length
  against `size`, SHA-256 against `digest`, and the SKILL.md frontmatter. Both reads passed.
- **What clew got wrong:** nothing. No bug task.

Not covered:
- **Installing the skill.** fast-agent's `/skills add` puts a skill into its managed skills folder.
  It is an interactive command, which `-m` does not run, so it was not tried.
- **Other hosts.** MCPJam Inspector is not covered here.

## Claude Code

Claude Code 2.1.352 connected through a logging proxy, with the server added for one scratch folder
(`claude mcp add --transport http`). It ran one headless session on Haiku (`claude -p`), asked
to list its skills and load `trip-planning`.

- **The extension.** Claude Code declares only `io.modelcontextprotocol/tasks` in its client
  capabilities. It never calls `skills/list`, `skills/get` or `resources/directory/read`.
- **What it called.** `server/discover`, `resources/list`, `tools/list`, then `resources/read` for
  `skill://trip-planning/SKILL.md` and `skill://trip-planning/reference/permits.md`.
- **How the model found the skill.** The skill files are not in `resources/list`, so the model took
  the URI from the server's instructions ("Load skill://trip-planning/SKILL.md before planning a
  trip"). It then followed the relative link to `reference/permits.md`, and its summary of the
  permits was correct.
- **What's missing.** The skill never entered Claude Code's own skill list, which the model reported
  as separate from its Skill tool. No digest or size was checked.
- **Result.** clew serves Claude Code correctly as a plain MCP server. Pointing at the skill from
  `clew.server.instructions`, as `examples/skills` does, is what makes the skill usable there today.
  Neither result is a clew bug.
