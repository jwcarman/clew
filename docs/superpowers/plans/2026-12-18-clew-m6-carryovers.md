# Milestone 6 carry-overs

Items the M6 reviews deferred, each with where it belongs.

## Native (M8 nativization pass)

- `ClewPromptTemplates.load(path)` reads application templates from the classpath, so a native
  image needs resource hints for them. Clew cannot know the paths, so the M8 pass must choose one
  of these: document that applications register the hints themselves (for example
  `RuntimeHintsRegistrar` with `resources().registerPattern("prompts/*")`), or register a
  conventional pattern itself. Then test a `load` in the native build.

## Sonar

- `PlaceholderPromptTemplates` translates Spring's `PlaceholderResolutionException` into an
  `IllegalArgumentException` and deliberately drops it as the cause, because its message carries
  the private-use markers and the template text. If SonarCloud's profile enables S1166 (preserve
  the original exception), this catch will be flagged. Check it at the milestone's Sonar gate, and
  if it is flagged, settle it without suppression, for example with a cause whose message is
  unmarked.
