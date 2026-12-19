# 6b carry-overs

Items left open when 6b (0.1.0 polish) merged on 2026-12-19.

## To 6c (schemas and forms)

- Elicitation shapes treat only `Optional` as optional; make them follow the same nullability
  rule as tool parameters (`@Nullable` from the known list, `OptionalInt`/`Long`/`Double`).
- `@ClewParam(required = true)` on an `Optional` or `@Nullable` parameter is silently overridden;
  decide whether that fails startup.
- `@Nullable` on a primitive is ignored silently; consider a startup warning or failure.
- `Map<String, Record>` values: victools emits no `additionalProperties`, so the record is not
  described.
- `withNull` has no test for a `const` schema.
- A field marked only `@JsonProperty(isRequired = FALSE)` stays non-null in output schemas.

## To M9 (native)

- `Nullability` loads the known `@Nullable` annotations with `Class.forName` through its own class
  loader: register the present ones for reflection, and decide whether an annotation visible only
  to a child class loader should count.

## Performance notes

- `tools/list` with 50 tools costs about 60 µs per call, almost all of it serialising the schemas
  again. Caching the encoded list (per caller once 7a filters it) is the obvious optimisation.
