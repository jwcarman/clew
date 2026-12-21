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
