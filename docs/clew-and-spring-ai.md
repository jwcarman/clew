---
description: Two ways to build an MCP server with Spring. Which to choose, how they compare side by side, and how to use both.
---

# Clew and Spring AI

[Spring AI](https://docs.spring.io/spring-ai/reference/) is a framework for building AI
applications with Spring: chat models, tool calling, retrieval, and MCP clients and servers. Clew
does one of those jobs, MCP servers, and concentrates on calls that ask the user questions, run for
a long time, or must survive a lost node.

Both serve MCP 2026-07-28 without sessions, so any instance can answer any request.

This page compares clew 0.8.0 with Spring AI 2.1.1 and the MCP Java SDK 2.2.1 beneath it, as of
December 2026. Both move quickly, so check
[Spring AI's MCP documentation](https://docs.spring.io/spring-ai/reference/mcp/index.html) for what
has changed since.

## Which to choose

Choose Spring AI if:

- your application calls models, or needs an MCP client: clew has neither;
- your server's clients speak a version of MCP older than 2026-07-28, which clew refuses. That
  includes Claude's custom connectors today (see
  [which clients work](try-clew.md#your-client-must-speak-mcp-2026-07-28));
- you need Java 17 or 21, WebFlux or reactive handlers. Clew needs Java 25 and Spring MVC;
- your tools change while the server runs. Clew's are fixed at startup;
- you need a stable API and a large community. Clew is at 0.x, and its API may still change.

Choose clew if:

- a tool runs for minutes and must finish even if its node does not;
- a tool asks the user something partway through, and the work before the question must not simply
  run again;
- you want MCP Apps views, Skills or, as a beta, events, without writing the protocol yourself;
- you want OAuth2, observations and audit events for MCP from the same library.

## Side by side

| | clew 0.8.0 | Spring AI 2.1.1 |
|---|---|---|
| Scope | MCP servers | AI applications, with MCP clients and servers |
| MCP versions | 2026-07-28 | 2026-07-28, or 2025-11-25 and earlier; each server speaks one generation |
| Needs | Java 25, Spring Boot 4 | Java 17, Spring Boot 4 |
| Transports | Streamable HTTP on Spring MVC, stdio | Streamable HTTP on Spring MVC or WebFlux, stdio |
| Handlers | Blocking methods | Blocking or reactive methods |
| Asking the user | [`ctx.elicit`](guides/elicitation.md) in the middle of a method, with journaled steps | The method returns an `InputRequiredResult` and is called again with the answer |
| Long-running tasks | [`@ClewTask`](guides/tasks.md), with memory, Redis and JDBC stores | [Not yet in the SDK](https://github.com/modelcontextprotocol/java-sdk/issues/1013) |
| MCP Apps | [`@ClewApp`](guides/apps.md) | [Not yet in the SDK](https://github.com/modelcontextprotocol/java-sdk/issues/999) |
| Skills | [`skills/` folders](guides/skills.md) | [Not yet in the SDK](https://github.com/modelcontextprotocol/java-sdk/pull/1214) |
| Events | [Beta](guides/events.md), by polling and by push | Not documented |
| Tools that change at run time | No | Yes, and clients are told through `subscriptions/listen` |
| OAuth2 | [`clew-oauth2`](guides/security.md) | [MCP Security](https://docs.spring.io/spring-ai/reference/mcp/security.html), a community project |
| Metrics and traces of MCP calls | [Built in](guides/observability.md) | Not documented for the server |

Where Spring AI has no built-in support, the SDK's `McpFeature` lets an application add protocol
methods of its own.

## The difference in code

Both can ask the user to confirm a booking. With Spring AI, the method returns the question, and is
called again from the top with the answer. Whatever it needs from the first call, it puts in the
`requestState`, which the server signs, and reads back (`FORM` is the JSON Schema of the
question, and `text` builds a `CallToolResult`):

```java
@McpTool(name = "book_hotel", description = "Books a hotel in a city")
public CallToolOutcome bookHotel(
    McpModernRequestContext ctx,
    CallToolRequest request,
    @McpToolParam(description = "The city to book in") String city) {
  ElicitResult answer = ctx.inputResponse("confirm", ElicitResult.class);
  if (answer == null) {
    Quote quote = pricing.quote(city);
    return InputRequiredResult.builder()
        .elicit("confirm", ElicitFormRequest.builder("Book at " + quote.price() + "?", FORM).build())
        .requestState(quote.id())
        .build();
  }
  if (answer.action() != ElicitResult.Action.ACCEPT
      || !Boolean.TRUE.equals(answer.content().get("book"))) {
    return text("Not booked");
  }
  return text(bookings.book(request.requestState()));
}
```

With clew, the method asks and carries on (`Confirm` is a record with one boolean, `book`):

```java
@ClewTool(description = "Books a hotel in a city")
public String bookHotel(
    @Schema(description = "The city to book in") String city, ClewToolContext ctx) {
  Quote quote = ctx.step("quote", Quote.class, () -> pricing.quote(city));
  Confirm answer =
      ctx.elicit("confirm", "Book at " + quote.price() + "?", Confirm.class).orElseThrow();
  if (!answer.book()) {
    return "Not booked";
  }
  return ctx.stepWithKey("book", String.class, key -> bookings.book(quote.id(), key.value()));
}
```

Clew also runs the method again from the top, but a finished step returns its recorded result, so
the user confirms the same quote that is booked. That has a price: the code between steps must be
deterministic. [How a call replays](guides/elicitation.md#how-a-call-replays) has the rules.

Add `@ClewTask` and the same journal makes the tool a background task. With a Redis or JDBC store,
another node resumes it if its own is lost, from the first step without a recorded result.

## Using both

The two work together: an application built on Spring AI can call the tools of a clew server. Set the
connection's protocol to `MODERN`, because Spring AI's default is the older handshake, which clew
refuses:

```yaml
spring:
  ai:
    mcp:
      client:
        streamable-http:
          connections:
            hotels:
              url: http://localhost:8080
              protocol: MODERN
```

Checked in December 2026 with Spring AI 2.1.1 and the
[clew everything](try-clew.md) container, over HTTP:

- Tools, structured results and tool errors work.
- `ctx.elicit` works if the client has an `@McpElicitation` method for the connection.
- A `@ClewTask` tool runs as an ordinary call, because the client does not declare the tasks
  extension. The call must therefore finish within the client's
  `spring.ai.mcp.client.request-timeout`, 20 seconds by default. A tool with
  `@ClewTask(required = true)` refuses such a client.
- The client offers the model every tool, including those marked `AppVisibility.APP`, which are
  meant only for a view. Leave them out with a
  [`McpModernToolFilter`](https://docs.spring.io/spring-ai/reference/mcp/client/modern.html#_tool_names_and_filtering)
  bean.
