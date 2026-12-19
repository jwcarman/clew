# M7 carry-overs

Items left open when M7 (slim OAuth2, `clew-oauth2`) merged on 2026-12-19.

## To M9 (native)

- Runtime hints for `clew-oauth2`: `ClewOAuth2Settings` binding, the decoder wrapper, the
  resource-metadata customizer and `ClewIdentity` claim normalization under AOT.
- KeycloakIT stays JVM-only; the native smoke test uses a static JWKS instead.

## Behaviour to know

- An app whose MCP chain uses an exact `securityMatcher("/mcp")` fails startup until it matches
  `/mcp/**`: the startup check probes the path with a trailing `/` too.
- `ClewIdentity` refuses unsupported claim values (Set, Map, Instant, BigDecimal, non-finite
  numbers), a blank subject and a blank issuer. Custom resolvers get an
  `IllegalArgumentException`; stored tasks with such claims fail with -32603.
- `spring-boot-webmvc` is an optional dependency of the autoconfigure module (for
  `DispatcherServletPath`).
- One unreachable branch stays uncovered: `TaskIdentity.put`'s `default -> throw`, and
  `AudienceCheckingJwtDecoder`'s fallback for a validation error with no description.

## Keycloak notes (interop proof only)

- Keycloak ignores RFC 8707 `resource`; audience comes from an `oidc-audience-mapper`.
- Its issuer follows the host the client used: production needs `KC_HOSTNAME`.
- Importing `clientScopes` drops the `basic` scope, and with it `sub`.
- Tokens carry `typ: JWT`, not `at+jwt`; `aud` is a single string.
