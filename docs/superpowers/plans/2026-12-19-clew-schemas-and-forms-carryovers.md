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
- Elicited record types are reflected on at run time: `ElicitationShape` reads
  `getRecordComponents`, `getDeclaredConstructors`, the constructor parameters' annotations and
  `getEnumConstants`. These types appear only as class literals at call sites
  (`ctx.elicit(name, message, Trip.class)`), so a bean scan will not find them and AOT cannot infer
  them. The native pass needs reflection hints for them, through a registration API (an
  annotation or a `RuntimeHintsRegistrar` helper) or a bytecode scan of `elicit` call sites.
- `AnchoredJakartaModule` subclasses the victools Jakarta module and `JakartaPatterns` reads
  `@Pattern.flags()`; include both in the annotation-module native check above.

## Later

- `ElicitationShape` carries the shape, the keyword mapping and the form cache in one class.
  Extract the carrier and the keyword extraction into their own classes.
- A package cycle: `replay` uses `tool` (for `ToolSchemaGenerator.argumentSchema`) while `tool`
  uses `replay`. Move the shared schema generation to a package both depend on.
- Elicit shapes are built lazily, so a shape error (an unresolvable placeholder in `@ClewParam`, a
  `@Nullable` on a primitive component, a minimum above a maximum) surfaces at the first elicit of
  the type, not at startup. Build them eagerly for the record types reachable from handlers, if a
  scan can find them.
- Choices are not checked against the component's full-schema bounds: a choice that breaks
  `@Size(min = 5)` is offered and then always rejected. Check each choice with
  `requireWithinBounds`, as defaults are (6c final review, Minor 10).
- `@JsonProperty(isRequired = FALSE)` on an elicited component still makes the form require it,
  while a tool argument of the same record does not. Follow `RequiredFields` or document the
  difference (Minor 11).
- Unsatisfiable bounds (`@Size(min = 5, max = 2)`) are rejected for forms but not for tool
  parameters or components (Minor 12).
- The new `ClewContext` methods are abstract, which breaks hand-written fakes; consider `default`
  methods if `ClewContext` is meant to be implemented by users (Minor 15).
- `json-schema-validator` at compile scope brings `jackson-dataformat-yaml` and
  `snakeyaml-engine`; verify networknt never touches YAML for JSON input, then exclude them
  (Minor 16).
- `ToolInputValidator.compile` also compiles output schemas; rename or move the helper.
- On a parameter, `@ArraySchema(schema = @Schema(...))` (the item schema) is not mapped, and
  `@Schema(accessMode)` (readOnly/writeOnly) is not mapped; victools maps both on a component.
- The deprecated `@Schema(required = true)` is read by victools on a component but not on a
  parameter (reading it would need a deprecation suppression); `requiredMode = REQUIRED` works on
  both.
