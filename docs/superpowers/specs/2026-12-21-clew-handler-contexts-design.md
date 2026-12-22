# Per-handler contexts (clew 0.3.0)

Decided with James on 2026-12-21. Replaces `ClewContext` before 0.3.0 ships.

## Why

`ClewContext` gives every handler kind every capability, including ones the spec forbids there.
A completion handler can call `elicit`, which throws `IllegalStateException` at run time, because
MCP 2026-07-28 says servers MUST NOT send an `InputRequiredResult` on any request other than
`tools/call`, `prompts/get` and `resources/read` (basic/patterns/mrtr, "Server Requirements").
Events (0.4.0) would make it worse: a poll can use the caller's identity and nothing else. James:
"I would rather not prolong a shitty API." clew has no users yet, so it breaks now with no alias.

## Goals

- Each handler kind declares its own context type, holding only what works for that request.
- What the spec forbids on a request is absent from its type (a compile error, not a run-time
  throw).
- Behaviour at run time does not change: one implementation backs every type.

Non-goals: new capabilities; `ClewEventContext` (0.4.0, built on this pattern); changing how
progress, cancellation, steps, elicitation or `supportsApps` behave.

## Approaches

1. **Narrow types with two shared bases (chosen).** A base for what every request has, one for
   what the long-running, input-capable requests have, and one leaf type per handler kind.
2. Five independent interfaces, each repeating its methods. Same user-facing result, five copies
   of the step and elicit javadoc to keep in step.
3. Keep `ClewContext` for tools, prompts and resources and add narrow types only for completion
   and events. Leaves the misleading general name and the "every handler gets everything" idea.

## Design

```java
public interface ClewRequestContext {               // clew-api
  ClewIdentity identity();
}

public interface ClewInteractiveContext extends ClewRequestContext {
  void progress(Progress progress);
  boolean isCancelled();
  // step(...) x4 and elicit(...) x2: signatures and javadoc moved unchanged from ClewContext
}

public interface ClewToolContext extends ClewInteractiveContext { boolean supportsApps(); }
public interface ClewPromptContext extends ClewInteractiveContext {}
public interface ClewResourceContext extends ClewInteractiveContext {}
public interface ClewCompletionContext extends ClewRequestContext {}
```

- **Which type a handler takes.** A `@ClewTool` method (task tools included) takes
  `ClewToolContext`; `@ClewPrompt` takes `ClewPromptContext`; `@ClewResource` and
  `@ClewResourceTemplate` take `ClewResourceContext`; `@ClewCompletion` takes
  `ClewCompletionContext`. Same placement rules as `ClewContext` today: any position, not an
  argument, no `@ClewParam`, not wrapped (`Optional<…>`, `List<…>`, arrays) and not a subtype.
- **Wrong type fails startup.** Any other context type on a handler, the two bases included, is an
  `IllegalStateException` naming the handler, the parameter and the type to declare, e.g.
  `<handler>: parameter 1 is a ClewToolContext; a prompt takes a ClewPromptContext`.
- **Completion gets `identity()` only.** Elicitation there is a spec MUST NOT. Progress is allowed
  by the spec (any request may carry `progressToken`; servers MAY send none) but a completion has
  to answer as the user types, so it is left out. Adding a method later breaks nobody: users call
  these interfaces, they do not implement them.
- **`supportsApps()` is on tools only**: a tool decides whether to return a view.
- **Implementation.** `HandlerContext` implements all four leaf types; each handler kind passes it
  as its own type. No behaviour changes.
- **`ClewContext` is deleted.** `ClewContext` shipped in 0.1.0, so the CHANGELOG's `[Unreleased]`
  opens with a `### Breaking changes` section: one entry saying `ClewContext` is replaced by the
  per-handler types and which handler takes which. No deprecation cycle (clew has no users; James
  2026-12-21). Released sections are not edited.

## Left to the builder

Internal names in the engine, how `HandlerParameter` learns which context type its handler kind
expects, and the exact wording of guide prose, within the rules above.
