# Security

Clew secures the HTTP transport as an OAuth2 resource server (`clew-oauth2`) and honours Spring
Security's method-security annotations on handlers. Both build on Spring Security: clew adds what
MCP needs on top.

## OAuth2 resource server

`clew-oauth2` makes the HTTP transport an OAuth2 resource server, as the MCP authorization spec
asks. Spring Security does the work (JWT validation, the RFC 9728 metadata filter, the bearer
challenges). clew adds the audience check, the metadata and challenge contents, a fail-closed
startup check and the caller's `ClewIdentity`. Only JWT access tokens are supported, not opaque
ones.

```xml
<dependency>
  <groupId>org.jwcarman.clew</groupId>
  <artifactId>clew-oauth2</artifactId>
</dependency>
```

```properties
spring.security.oauth2.resourceserver.jwt.issuer-uri=https://auth.example.com/realms/clew
clew.oauth2.resource=https://mcp.example.com/mcp
clew.oauth2.scopes=mcp:read,mcp:write
```

Boot builds the `JwtDecoder` from `issuer-uri` (or `jwk-set-uri`), or declare your own bean. With no
`SecurityFilterChain` of your own, clew registers one: the metadata URLs are open and everything
else needs a token.

| Property | Default | Meaning |
|---|---|---|
| `clew.oauth2.resource` | none, required | This server's resource identifier: an absolute `https` URI (`http` only on `localhost` or `127.0.0.1`), with no user information, query or fragment. Every token's `aud` must contain it exactly |
| `clew.oauth2.authorization-servers` | the `issuer-uri` | The servers listed in the metadata; at least one is required |
| `clew.oauth2.scopes` | none | Scopes the metadata and challenges advertise; each without whitespace, `"` or `\` |
| `clew.oauth2.identity-claims` | none | Token claims copied into `ClewIdentity.claims()` |

A value that breaks its rule fails startup, naming the property. So does a `clew.http.path` that
holds `"`, a carriage return or a line feed, since the challenges quote it.

### What a token must have

- A valid signature and the `JwtDecoder`'s own checks (the issuer when `issuer-uri` is set).
- `exp` and `nbf` windows, with 60 seconds of clock skew. clew checks them itself, so they hold even
  when your decoder's own validator replaced Spring's defaults.
- `exp`, `iss` and `sub`, the last two non-blank strings.
- `clew.oauth2.resource` in `aud`, matched exactly: no case folding, no trailing-slash matching.
  The check is always on and has no property to turn it off.

Anything else gets 401 `invalid_token`. The token comes from the `Authorization` header, through
Spring's default bearer token resolver. A token in `?access_token=` or a form body is not read, so
a request that carries only that has no token and gets 401; when a token is in the header and in the
query, the header's is the one used.

### Metadata and challenges

The metadata is served at `/.well-known/oauth-protected-resource` and at the same URL suffixed
with `clew.http.path`, such as `/.well-known/oauth-protected-resource/mcp`. It names the
`resource`, the `authorization_servers` and the `scopes_supported` (when there are scopes), with
`bearer_methods_supported: ["header"]` and `tls_client_certificate_bound_access_tokens: false`.

```
HTTP/1.1 401 Unauthorized
WWW-Authenticate: Bearer resource_metadata="https://mcp.example.com/.well-known/oauth-protected-resource/mcp", scope="mcp:read mcp:write"
```

A 403 for a token that lacks a scope your rules require is `error="insufficient_scope"` with the
same `resource_metadata` and `scope`. A 401 for a bad token also carries `error="invalid_token"`.

`resource_metadata` comes from `clew.oauth2.resource` and the servlet context path, never from
request headers, so a forged `Host` or `X-Forwarded-Prefix` cannot point a client elsewhere. It is
the RFC 9728 §3.1 URL: the well-known segment goes between the host and the resource's path. Under
a servlet context path (`/app`) it names where the application serves the metadata,
`https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp`. A client that skips the
header and builds the §3.1 URL itself then needs a proxy that maps the host-root URL to that one.
With a servlet path (`spring.mvc.servlet.path`, or the path of a `DispatcherServlet` registration
of your own), the endpoint is `clew.http.path` below it.

Behind a proxy, set Boot 4.2's `server.request.header.forwarded.*` properties (for example
`strategy=framework`, and `use-prefix=true` for `X-Forwarded-Prefix`) so the application sees the
request as the client sent it. They change how requests are routed and matched, not the URLs above.

### Your own filter chain

Apply the configurer to your own chain. Inject it from the auto-configuration:

```java
@Bean
SecurityFilterChain security(HttpSecurity http, ClewOAuth2Configurer clew) {
  return http.with(clew, withDefaults())
      .csrf(csrf -> csrf.ignoringRequestMatchers("/mcp"))
      .authorizeHttpRequests(authorize -> authorize
          .requestMatchers("/.well-known/oauth-protected-resource/**").permitAll()
          .anyRequest().authenticated())
      .build();
}
```

- **Authentication is required on the MCP path by construction.** The configurer adds a filter that
  gives an anonymous request to `clew.http.path`, and to every path below it such as `/mcp/`, the
  401 challenge, so `permitAll()`, no rules at all, or a later filter that strips a trailing slash
  (Spring's `UrlHandlerFilter`) cannot open it. Open the metadata URLs yourself, as above.
- **Any authentication satisfies that filter.** Session login, HTTP Basic or remember-me on the same
  chain pass it too, and give an identity with no issuer, keyed `[null,"<name>"]`. With session
  login, exempting `/mcp` from CSRF leans on the transport's required headers and JSON content
  type. Prefer a stateless chain for `/mcp` that takes bearer tokens only.
- **Startup fails closed.** It fails, naming the fix, when:
  - no Spring Security filter chain is registered: keep `spring-boot-security` and its
    auto-configuration, or register the chain with `@EnableWebSecurity`
    (`@EnableWebSecurity(debug = true)` hides the chain from the check);
  - no chain matches the MCP path or the MCP path with a trailing `/` (`/mcp/`), or the first one
    that does has not applied the configurer: apply it with
    `http.with(clewOAuth2Configurer, withDefaults())` to a chain that matches `/mcp/**`, or order
    that chain first;
  - a chain's request matcher cannot be evaluated at startup: the message names it. Narrow it by
    path.
- **To run without any of this**, such as in some tests, exclude the auto-configuration with
  `spring.autoconfigure.exclude=org.jwcarman.clew.autoconfigure.security.ClewOAuth2AutoConfiguration`.
  The endpoint is then open.
- **CSRF.** Spring exempts requests that carry a bearer token, but a `POST` with none fails CSRF
  with a plain 403 before it can get the 401 challenge. Exempt the MCP path in your chain, as above
  (`/mcp/**` also covers `/mcp/` and the other paths below it that clew guards). The default chain
  exempts the MCP path and every path below it.

### Scopes are your decision

clew advertises scopes; it does not decide which tool needs which. Make that decision in your own
authorization rules or with [method security](#method-security). The MCP spec's rule to account
for scope hierarchies binds whoever makes that decision, which is the application.

### The caller

`ctx.identity()` returns a `ClewIdentity`: the token's `iss` as `issuer()`, its `sub` as
`subject()`, and a snapshot of the claims named in `clew.oauth2.identity-claims`.

```java
@ClewTool(description = "Says who is calling")
public String whoami(ClewToolContext ctx) {
  ClewIdentity me = ctx.identity();
  String email = me.claims().getString("email").orElse("no email");
  return me.subject() + " at " + me.issuer() + ", " + email;
}
```

`claims()` is a `ClewClaims`, read by kind. A claim that is absent, or of another kind, reads as
empty; it never throws. `names()` tells an absent claim from one of another kind.

| Getter | Returns |
| --- | --- |
| `getString(name)` | `Optional<String>` |
| `getBoolean(name)` | `Optional<Boolean>` |
| `getLong(name)` | `Optional<Long>` |
| `getDouble(name)` | `Optional<Double>` |
| `getStrings(name)` | `List<String>`; a single string is a list of one, since `aud` may be either |

In an access check, refuse the caller when a claim the check needs is empty. An empty list passes
`containsAll` and `allMatch`, so look for the value you require with `contains`, or refuse an empty
list first:

```java
if (!ctx.identity().claims().getStrings("groups").contains("rangers")) {
  throw new ClewToolException("Rangers only");
}
```

A claim is copied when it has one of these kinds: `String`, `Boolean`, `Long`, `Double`,
`List<String>`. An `Instant` such as `exp`, `iat` or `nbf` becomes its epoch second as a `Long`.
Anything else is left out: `null`, a non-finite number, a set or a map, and an integer beyond
`Long`. Claims are copied once, when the request arrives; the token itself is never copied. The
caller is the request's user principal or, without one, the authenticated `Authentication` in
Spring Security's context.

These kinds are `ClewClaims`' own contract, so a `ClewIdentityResolver` bean of your own gets the
same claims on a plain call and in a task. Such a resolver makes them with `ClewClaims.of(map)`, or
`ClewClaims.NONE` for none. It turns `Integer`, `Short` and `Byte` into `Long`, a `BigInteger` that
fits into `Long` and `Float` into `Double`, copies a `List<String>` into an immutable list, and
rejects any other value with `IllegalArgumentException`. `ClewIdentity`'s constructor rejects a
blank subject or issuer (no issuer is null), and claims or an issuer without a subject.

A task belongs to the caller's issuer and subject, so a second user cannot read, update or cancel
it. A task's `ctx.identity()` is the snapshot taken when it was created, claims included, on every
node. Those claims stay in the task store in plain text until the task expires, so name only the
claims your task tools need. No token is stored: a tool that needs the caller's credentials is not
a task tool. See [Tasks and Task Stores](tasks.md#identity).

Never forward the incoming access token to another service. It was issued for this server's
audience. To call an upstream API, use your own client credentials (Spring's OAuth2 client).

### Keycloak

clew is tested against Keycloak 26. Keycloak needs a few settings:

- **Audience.** Keycloak ignores the RFC 8707 `resource` parameter, so a token has no `aud` for your
  server by default. Add an Audience mapper (`oidc-audience-mapper`) to the client, with the
  included custom audience set to `clew.oauth2.resource`.
- **Stable issuer.** Without `KC_HOSTNAME`, the `iss` follows the host of each token request and the
  `issuer-uri` check fails. Set it in production.
- **Keep the `basic` client scope.** It carries `sub`, which clew requires. A realm import that
  lists `clientScopes` replaces Keycloak's defaults, `basic` included.
- **Token type.** Access tokens have header `typ: JWT`, not RFC 9068's `at+jwt`. clew does not
  check `typ`.

## Method security

With Spring Security on the classpath, Spring's own annotations work on handlers. There are no clew
annotations. Your application declares `@EnableMethodSecurity`, and Spring's proxy enforces the
annotations when clew calls the handler.

```java
@Configuration
@EnableMethodSecurity(securedEnabled = true)
class SecurityConfig {}

@ClewTool(description = "Deletes an order")
@PreAuthorize("hasAuthority('SCOPE_orders:write')")
public String deleteOrder(@Schema(description = "The order id") String id) { ... }
```

Supported: `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, `@PostFilter`, `@Secured`, JSR-250
(`@RolesAllowed`, `@PermitAll`, `@DenyAll`) and `@HandleAuthorizationDenied`, on tools, prompts,
resources, resource templates and completers. The proxy runs each check when clew calls the
handler. `@Transactional` and other advice on the bean keep working. Only proxy mode is supported:
`@EnableMethodSecurity(mode = AdviceMode.ASPECTJ)` proxies nothing, so startup fails.

Each family has a flag. `@EnableMethodSecurity` alone covers the first row:

| Annotations | `@EnableMethodSecurity` flag |
|---|---|
| `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, `@PostFilter`, `@HandleAuthorizationDenied` | `prePostEnabled` (on by default) |
| `@Secured` | `securedEnabled = true` |
| `@RolesAllowed`, `@PermitAll`, `@DenyAll` | `jsr250Enabled = true` |

| Topic | Behaviour |
|---|---|
| Lists | `tools/list`, `prompts/list`, `resources/list` and `resources/templates/list` leave out what the caller may not use |
| Hidden | Calling a hidden handler by name gets the same error as a name that never existed: -32602 `Unknown tool`, `Unknown prompt` or `Resource not found` |
| Denied during a call | -32001 `Forbidden`, no data. Covers argument-dependent checks, `@PostAuthorize` and downstream secured beans |
| Filters | `@PreFilter` and `@PostFilter` apply to the handler's argument and result, as on any Spring bean |
| `@HandleAuthorizationDenied` | The proxy's substitute value reaches the caller. It lifts only the argument-free `@PreAuthorize` visibility check: `@Secured` and JSR-250 checks still hide the handler, because Spring substitutes only for pre/post-authorize |
| Completers | A denied completer looks like no completer (an empty result). A hidden prompt or template is unknown. A completion never calls its target, so it always applies the target's full argument-free check, `@HandleAuthorizationDenied` included |
| `#variable` in an expression | The handler is listed to everyone and checked at call time, with the bound arguments |
| No `#variable` | The check also filters lists, and runs when the call starts, before binding and schema checks |
| Shadowing | A resource or template with `@PreAuthorize` and `@HandleAuthorizationDenied` matches every caller, so a refused caller gets its substitute value rather than a lower-precedence match |
| Role prefix | `GrantedAuthorityDefaults` is honoured, unless you supply your own `AuthorizationManagerFactory` or expression handler |
| Denial events | Published through your `AuthorizationEventPublisher` bean, if any. Grants are not published. See [Observability](observability.md#audit) |
| Your translator | A `ClewExceptionTranslator<AccessDeniedException>` of yours outranks clew's -32001 mapping |

### What startup refuses

clew fails startup, naming the handler or the setting, rather than leave a check unenforced:

- An annotation that no method-security proxy on the handler's bean applies. The message names the
  handler, each uncovered annotation and the `@EnableMethodSecurity` flag to set. Without any
  `@EnableMethodSecurity`, every annotation is uncovered.
- `@EnableMethodSecurity(mode = AdviceMode.ASPECTJ)`: nothing is proxied, so the first rule
  fails. AspectJ mode is unsupported, and no property switches the check off.
- `@AuthorizeReturnObject` on a handler, its class or a meta-annotation: clew writes the result as
  it is, so the annotations on the result's own methods would not be checked. Return a DTO that
  holds only what the caller may see, or secure the result's consumers instead.
- `SecurityContextHolder` in `MODE_GLOBAL`, which would share one `Authentication` across every
  MCP request, so one caller's identity would decide another's call. Keep the default thread-local
  mode.
- More than one `JwtAuthenticationConverter` bean (see below).

**Double evaluation.** clew still asks, before the call, whether the caller may see a handler, so
that a hidden handler looks unknown. It uses only the argument-free check, and the proxy then
checks again. An argument-free expression runs twice per tool or prompt call, and three times per
`resources/read` (once while resolving the URI, once on the match, once in the proxy). The result
is the same, but a `@bean` method with side effects in such an expression runs that often.
Argument-dependent expressions, `@PostAuthorize` and the filters run once.

### Tasks

- Every task run, resume and takeover goes through the proxy as the rebuilt caller (see below).
  Revoking a role is not seen, because the rebuilt caller comes from a snapshot of claims.
- A run the proxy refuses fails the task with -32001 `Forbidden`. The authorities a task needs
  must therefore come from claims listed in `clew.oauth2.identity-claims`: list `scope` for
  `SCOPE_` authorities.
- On a `@ClewTask` tool, `@PostAuthorize`, `@PostFilter` and argument-dependent `@PreAuthorize`
  work, checked on each run. A tool that hands off before it runs is first checked on the task
  thread, so a refused caller gets the task and then a failed task. Such a tool is listed to
  everyone anyway.

### Events

An [event](events.md) is guarded by its `ClewEventAccess` bean. Without one, every caller who
reaches the endpoint may read it.

- **Write the check in plain code first.** It works with no `@EnableMethodSecurity`. The annotations
  above work on the `allows` method too, and on the methods of a predicate or a source. Startup
  fails if no proxy applies them.
- **What a refused caller gets.** With an argument-free check, `events/list` leaves the event out
  and a poll or a stream gets -32023 `Event not found`. With one that reads `#subscription`, or in
  plain code, the event is listed and a poll or a stream gets -32024 `Forbidden`. A
  `ClewExceptionTranslator<AccessDeniedException>` of yours outranks the -32024 of an annotation,
  not that of a returned false.
- **`@HandleAuthorizationDenied`** on `allows` needs a handler that returns a `Boolean`. One that
  returns null makes the request fail with an internal error.
- **An open [stream](events.md#when-a-stream-ends) is checked again** at every heartbeat interval, and
  ends when the caller's token expires. A role removed at the identity provider goes unseen until
  the stream ends, after `clew.events.push.max-duration` at the latest.
- **Do not guard an event with a rule on the `Mcp-Name` header**, in a `SecurityFilterChain` or a
  proxy. The header may hold the name in its `=?base64?...?=` form, which a rule for the plain name
  misses, so the rule lets the request through. Use an access bean: it also works over stdio.
- **To read an argument in the annotation**, write `#subscription`:
  `@PreAuthorize("@teams.isMember(authentication, #subscription.team())")` on an `allows` that
  returns true.
- Access beans, predicates and sources run as the caller, on stdio too, where every caller is
  anonymous.

### The `Authentication` a handler sees

A live request uses Spring's `SecurityContextHolder`. A task run (every run, on every node) and a
transport with no request principal (stdio) get one rebuilt from the `ClewIdentity` by
`IdentityAuthentications`, a bean you can replace:

| Identity | Rebuilt as |
|---|---|
| `ANONYMOUS` | `AnonymousAuthenticationToken` |
| With an issuer (`clew-oauth2`) | A synthetic `Jwt` (token value `clew-rebuilt`, header `alg: none`), converted by your `JwtAuthenticationConverter` bean or Spring's default |
| Otherwise | `UsernamePasswordAuthenticationToken`, no authorities |

- Authorities come only from claims in `clew.oauth2.identity-claims`. List `scope` there to get
  `SCOPE_` authorities in tasks.
- A converter set inline on the filter chain is not seen; declare it as a bean. Two
  `JwtAuthenticationConverter` beans fail startup.
- Rebuilt JWT callers carry Spring Security 7's `FACTOR_BEARER` authority.
- The synthetic `Jwt` is never sent anywhere. Token relay during a task run would send
  `Bearer clew-rebuilt`, which downstream rejects. Use your own client credentials.

**stdio.** Every request is anonymous, so only handlers that anonymous callers may use are listed.

## Securing the actuator

With `clew-oauth2` and no filter chain of your own, clew's chain covers `/actuator/**` too, and
Boot's management security backs off. Every Actuator endpoint then needs a token, and any valid MCP
token, even a read-only one, can read an exposed `/actuator/auditevents`, which lists every
caller's subject and calls. Platform health probes also need a token. Declare your own chain that
opens what your platform probes and limits the rest to an authority. A chain of your own replaces
clew's default one, so declare the MCP chain as well (see
[Your own filter chain](#your-own-filter-chain)):

```java
@Bean
@Order(1)
SecurityFilterChain actuator(HttpSecurity http) {
  return http.securityMatcher("/actuator/**")
      .authorizeHttpRequests(authorize -> authorize
          .requestMatchers("/actuator/health/**").permitAll()
          .anyRequest().hasAuthority("SCOPE_ops"))
      .oauth2ResourceServer(oauth2 -> oauth2.jwt(withDefaults()))
      .build();
}
```

## Rate limiting

clew has no rate limiter of its own. Put one in front of it, at the gateway or in Spring.

**Every MCP method arrives at one path.** A client posts each JSON-RPC message to `/mcp`, so a rule
on the path alone counts `tools/call`, `tools/list` and `tasks/get` as the same thing. To limit
methods apart, key on the `Mcp-Method` header, and on `Mcp-Name` for one tool or prompt. A client
sends `Mcp-Method` on every message and `Mcp-Name` on the methods that name a tool, prompt,
resource, task or event (see [Transports](transports.md#streamable-http)), and clew rejects a
request whose headers disagree with its body with HTTP 400 before anything runs, so a client cannot
spend a cheap method's budget on an expensive call. `Mcp-Name` may arrive in its `=?base64?...?=`
form; a rule that matches tool names must decode it or treat the encoded form as another name.

### At the gateway

A gateway or reverse proxy (nginx, Envoy, a cloud API gateway) can limit per client IP, per token
or per method before a request reaches the JVM. In nginx, for example, every address gets 20
requests a second, and 2 a second of them may be `tools/call`:

```nginx
map $http_mcp_method $mcp_tool_call {
    tools/call $binary_remote_addr;
    default    "";
}
limit_req_zone $binary_remote_addr zone=mcp:10m rate=20r/s;
limit_req_zone $mcp_tool_call zone=mcp_tools:10m rate=2r/s;

server {
    location = /mcp {
        limit_req zone=mcp burst=40 nodelay;
        limit_req zone=mcp_tools burst=5 nodelay;
        limit_req_status 429;
        proxy_pass http://clew;
    }
}
```

A request with an empty key is not counted, so the second zone sees only `tools/call`. To limit per
caller rather than per address, use a gateway that validates the JWT and keys on its `sub` claim
(Envoy's JWT filter and most cloud gateways can). Keying on the raw `Authorization` header also
works, but resets whenever the client refreshes its token.

### In Spring

A servlet filter on the MCP path (`clew.http.path`) does the same inside the application. Register
it with Spring Boot's `FilterRegistrationBean`: its default order runs it after Spring Security's
filter chain, so the caller is already authenticated. Key on the caller the way clew does, through
the `ClewIdentityResolver` bean (see [The caller](#the-caller)); `ClewIdentity.key()` is the issuer
and subject, and is null for an anonymous caller, who falls back to the address. This one uses
[Bucket4j](https://bucket4j.com) (`com.bucket4j:bucket4j_jdk17-core`) and Caffeine to forget idle
callers:

```java
class McpRateLimitFilter extends OncePerRequestFilter {

  private final ClewIdentityResolver identities;
  private final Cache<String, Bucket> buckets =
      Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(10)).build();

  McpRateLimitFilter(ClewIdentityResolver identities) {
    this.identities = identities;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    ClewIdentity caller = identities.resolve(request);
    String who = caller.isAnonymous() ? request.getRemoteAddr() : caller.key();
    boolean toolCall = "tools/call".equals(request.getHeader("Mcp-Method"));
    Bucket bucket = buckets.get(who + (toolCall ? " tools/call" : ""), key -> newBucket(toolCall));
    if (bucket.tryConsume(1)) {
      chain.doFilter(request, response);
    } else {
      response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
    }
  }

  private static Bucket newBucket(boolean toolCall) {
    int perMinute = toolCall ? 60 : 600;
    return Bucket.builder()
        .addLimit(limit -> limit.capacity(perMinute).refillGreedy(perMinute, Duration.ofMinutes(1)))
        .build();
  }
}

@Bean
FilterRegistrationBean<McpRateLimitFilter> mcpRateLimit(ClewIdentityResolver identities) {
  FilterRegistrationBean<McpRateLimitFilter> registration =
      new FilterRegistrationBean<>(new McpRateLimitFilter(identities));
  registration.addUrlPatterns("/mcp", "/mcp/*");
  return registration;
}
```

- **The buckets are per node.** Several nodes each allow the full rate. For one limit across the
  cluster, use the gateway, or Bucket4j's Redis or JDBC backends.
- **Behind a proxy, `getRemoteAddr()` is the proxy** until Boot honours the forwarded headers (see
  [Client address](observability.md#client-address)).
- **Don't read the body in the filter.** clew's controller reads the request's own input stream,
  so a filter that has consumed it leaves the controller an empty body, which fails with 400.
  Spring's `ContentCachingRequestWrapper` does not help: it keeps what the controller reads, it
  does not replay what the filter read. The `Mcp-Method` and `Mcp-Name` headers already carry what
  a limit needs.

### stdio

Over stdio there is nothing to limit: the client launched the server as its own subprocess, and is
its only caller.
