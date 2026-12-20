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
public String whoami(ClewContext ctx) {
  ClewIdentity me = ctx.identity();
  return me.subject() + " at " + me.issuer() + ", " + me.claims().get("email");
}
```

A claim is copied when it has one of these kinds: `String`, `Boolean`, `Long`, `Double`,
`List<String>`. An `Instant` such as `exp`, `iat` or `nbf` becomes its epoch second as a `Long`.
Anything else is left out: `null`, a non-finite number, a set or a map, and an integer beyond
`Long`. Claims are copied once, when the request arrives; the token itself is never copied. The
caller is the request's user principal or, without one, the authenticated `Authentication` in
Spring Security's context.

These kinds are `ClewIdentity`'s own contract, so a `ClewIdentityResolver` bean of your own gets the
same claims on a plain call and in a task. `ClewIdentity`'s constructor turns `Integer`, `Short`
and `Byte` into `Long` and `Float` into `Double`, copies a `List<String>` into an immutable list,
and rejects any other value with `IllegalArgumentException`. It also rejects a blank subject or
issuer (no issuer is null), and claims or an issuer without a subject.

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
annotations and no `@EnableMethodSecurity` is needed.

```java
@ClewTool(description = "Deletes an order")
@PreAuthorize("hasAuthority('SCOPE_orders:write')")
public String deleteOrder(@Schema(description = "The order id") String id) { ... }
```

Supported: `@PreAuthorize`, `@PostAuthorize`, `@Secured` and JSR-250 (`@RolesAllowed`,
`@PermitAll`, `@DenyAll`), on tools, prompts, resources, resource templates and completers. clew
enforces them itself with Spring's authorization managers and expression handler, so no proxy is
needed. The call still goes through the bean reference, so `@Transactional` and other advice keep
working.

| Topic | Behaviour |
|---|---|
| Lists | `tools/list`, `prompts/list`, `resources/list` and `resources/templates/list` leave out what the caller may not use |
| Hidden | Same error as a name that never existed: -32602 `Unknown tool`, `Unknown prompt` or `Resource not found` |
| Denied during a call | -32001 `Forbidden`, no data. Covers argument-dependent checks, `@PostAuthorize` and downstream secured beans |
| Completers | A denied completer looks like no completer (an empty result). A hidden prompt or template is unknown |
| `#variable` in an expression | The handler is listed to everyone and checked at call time, with the bound arguments |
| No `#variable` | The check also filters lists, and runs when the call starts, before binding and schema checks |
| Role prefix | `GrantedAuthorityDefaults` is honoured, unless you supply your own `AuthorizationManagerFactory` or expression handler |
| Denial events | Published through your `AuthorizationEventPublisher` bean, if any. Grants are not published. See [Observability](observability.md#audit) |
| Your translator | A `ClewExceptionTranslator<AccessDeniedException>` of yours outranks clew's -32001 mapping |

### What startup refuses

clew fails startup, naming the handler or the setting, rather than leave a check unenforced:

- `@PreFilter` and `@PostFilter` on a handler: clew does not filter a handler's arguments or
  result, and refuses the annotation rather than ignore it. Filter the collection in the handler
  body instead.
- `@AuthorizeReturnObject` on a handler, its class or a meta-annotation: clew writes the result as
  it is, so the annotations on the result's own methods would not be checked. Return a DTO that
  holds only what the caller may see, or secure the result's consumers instead.
- `SecurityContextHolder` in `MODE_GLOBAL`, which would share one `Authentication` across every
  MCP request, so one caller's identity would decide another's call. Keep the default thread-local
  mode.
- More than one `JwtAuthenticationConverter` bean (see below).

`@HandleAuthorizationDenied` is ignored: a denial always throws.

**Double evaluation.** If your app also proxies the handler bean with `@EnableMethodSecurity`, the
checks run twice. The result is the same, but a `@bean` method with side effects in an expression
runs twice.

### Tasks

- Access is decided once, when the task is accepted. Revoking a role afterwards does not stop an
  accepted task. Resumes and takeovers do not check again; ownership still applies.
- On a `@ClewTask` tool, `@PostAuthorize` and any expression that uses an argument fail startup,
  naming the handler.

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
