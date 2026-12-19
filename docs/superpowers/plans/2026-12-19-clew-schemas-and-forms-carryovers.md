# Milestone 6c carry-overs

Items the 6c reviews deferred, each with where it belongs.

## To M9 (native)

- The validator needs a native check: the custom 2020-12 dialect (silent unknown-keyword factory),
  the budgeted regex factory (`BudgetedPatterns`, a JDK `Pattern` over a counting `CharSequence`)
  and networknt's own metadata (`META-INF/native-image`: resources for `draft/.*`, `ucd/.*` and
  `jsv-messages*.properties`). Run a `tools/call` validation and an elicitation answer in the
  native build, and add hints for whatever it misses.
- The victools `jakarta-validation` and `swagger-2` modules and the optional annotation classes
  under AOT. `AnnotationModules` registers each module only when `Class.forName` finds its
  annotation, and the keyword classes read annotations reflectively, so the native build needs
  reflection hints for the annotation types an application uses and must keep the "annotation jar
  absent" path working (the `WithoutAnnotationJarsTest` cases). Decide whether the AOT pass
  precomputes the schemas, which would settle both.

## Later

- `ElicitationShape` carries the shape, the keyword mapping and the form cache in one class.
  Extract the carrier and the keyword extraction into their own classes.
- A package cycle: `replay` uses `tool` (for `ToolSchemaGenerator.argumentSchema`) while `tool`
  uses `replay`. Move the shared schema generation to a package both depend on.
- Elicit shapes are built lazily, so a shape error (an unresolvable placeholder in `@ClewParam`, a
  `@Nullable` on a primitive component, a minimum above a maximum) surfaces at the first elicit of
  the type, not at startup. Build them eagerly for the record types reachable from handlers, if a
  scan can find them.
