# Example: secured

Trailhead rangers: an MCP server that is an OAuth2 resource server, with Keycloak as the
authorization server. Spring's own `@PreAuthorize` decides who may use which tool. clew hides
what a caller may not use, Spring's proxy refuses at call time, and clew rebuilds the caller for
a task that runs after the request is gone.

## Run it

You need Docker. From the root of a fresh clone, build the clew modules this example needs once,
then run it:

```shell
./mvnw install -DskipTests -pl examples/secured -am
cd examples/secured
../../mvnw spring-boot:run
```

There is no `docker compose up`. `spring-boot-docker-compose` reads `compose.yaml`, starts
Keycloak 26 on <http://localhost:8096> with the `trailhead` realm imported from
`keycloak/trailhead-realm.json`, and waits for its healthcheck before the app starts. The server
then listens on <http://localhost:8095/mcp>. Stopping the app stops Keycloak too: that is Boot's
default `spring.docker.compose.lifecycle-management=start-and-stop`. The container is stopped, not
removed, so the next run starts faster; `docker compose down` removes it. `--import-realm` skips a
realm that already exists, so after editing `trailhead-realm.json`, run `docker compose down` first.

The app logs one warning: it has no `clew.replay.active-key`, so it seals request state with a key
it generates at startup. Set one with `openssl rand -base64 32` for real use.

## Use it outside this repo

Inside the clew repo this module's parent is `clew-examples`. To start your own project from it,
this standalone `pom.xml` builds the same app:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.1</version>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>trailhead-secured</artifactId>
  <version>0.0.1-SNAPSHOT</version>

  <properties>
    <java.version>25</java.version>
  </properties>

  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>org.jwcarman.clew</groupId>
        <artifactId>clew-bom</artifactId>
        <version>0.1.0-SNAPSHOT</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>

  <dependencies>
    <!-- The one clew dependency: it brings Spring MVC on Tomcat. -->
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-streamable-http-spring-boot-starter</artifactId>
    </dependency>
    <dependency>
      <groupId>org.jwcarman.clew</groupId>
      <artifactId>clew-oauth2</artifactId>
    </dependency>
    <!-- Spring Security's resource server and Boot's auto-configuration for it. -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-oauth2-resource-server</artifactId>
    </dependency>
    <!-- Starts Keycloak from compose.yaml on spring-boot:run. -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-docker-compose</artifactId>
      <scope>runtime</scope>
      <optional>true</optional>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

Use the clew version you built, or the release once 0.1.0 is out. The pom leaves out the test
dependencies: the tests use `example-test-support`, a small MCP client in this repo's `examples/`
folder, so they stay in the repo.

Copy `compose.yaml` and the `keycloak/` folder too: Compose starts Keycloak from them.

## The realm

`keycloak/trailhead-realm.json` has two machine clients, both using the client credentials grant:

| Client | Scopes | Secret (local-only) | Service account `sub` |
|--------|--------|---------------------|-----------------------|
| `trailhead-hiker` | `trails:read` | `trailhead-hiker-secret` | `7c0a8f3e-5b1d-4a2e-9f60-1d2c3b4a5e01` |
| `trailhead-ranger` | `trails:read`, `trails:write` | `trailhead-ranger-secret` | `7c0a8f3e-5b1d-4a2e-9f60-1d2c3b4a5e02` |

The secrets are in the clew repo, so they are for this local Keycloak only: never reuse them, or
import this realm anywhere else. Each client's `description` in the realm file says so too. The
realm fixes each service account's id, so its tokens' `sub` is known up front.

Each client has an audience mapper that puts `http://localhost:8095/mcp` in the token's `aud`, as
clew requires (Keycloak ignores the RFC 8707 `resource` parameter). The realm keeps Keycloak's
`basic` client scope, which carries `sub`: a realm import that lists its own client scopes
replaces Keycloak's defaults. `KC_HOSTNAME` in `compose.yaml` fixes the issuer at
`http://localhost:8096/realms/trailhead`, whatever host a token request uses. See
[Keycloak](https://jwcarman.org/clew/guides/security/#keycloak) in the clew manual.

## Get a token

```shell
curl -s http://localhost:8096/realms/trailhead/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=trailhead-ranger \
  -d client_secret=trailhead-ranger-secret
```

Send its `access_token` as `Authorization: Bearer <token>` on every MCP request. A request without
one gets the challenge, which names the metadata and the scopes:

```
HTTP/1.1 401
WWW-Authenticate: Bearer resource_metadata="http://localhost:8095/.well-known/oauth-protected-resource/mcp", scope="trails:read trails:write"
```

`GET /.well-known/oauth-protected-resource/mcp` names the resource, Keycloak as the authorization
server, and the two scopes.

## What each caller sees

| Tool | Rule | Hiker | Ranger |
|------|------|-------|--------|
| `trail_report` | `hasAuthority('SCOPE_trails:read')` | listed, allowed | listed, allowed |
| `sign_logbook` | `@Secured("SCOPE_trails:read")` and `#signer == authentication.name` | listed; allowed with the hiker's own `sub`, -32001 `Forbidden` with the ranger's | listed; allowed with the ranger's own `sub`, -32001 `Forbidden` with the hiker's |
| `close_trail` | `hasAuthority('SCOPE_trails:write')` | hidden: -32602 `Unknown tool: close_trail` | listed, allowed |
| `survey_trail` (a task) | `hasAuthority('SCOPE_trails:write')` | hidden: -32602 `Unknown tool: survey_trail` | listed, accepted as a task |

- **Hidden** means `tools/list` leaves the tool out, and a call gets exactly the error of a tool
  that never existed (HTTP 400, -32602), so a hiker cannot learn that `close_trail` exists.
- **Refused at the call.** An expression that uses an argument (`#signer`) cannot be decided for a
  list, so `sign_logbook` is listed to every caller that passes its argument-free check, here
  `@Secured("SCOPE_trails:read")`. The `#signer` check runs when the call arrives, with the bound
  arguments, and a refusal is HTTP 200 with JSON-RPC error -32001 `Forbidden`, whose `data` holds
  only the server's `_meta`.
- **Ownership is `sub`.** `authentication.name` is the token's `sub`, which is unique only within
  its issuer. Never decide who owns something by `azp`: it names the client application (one
  desktop app, one IDE plugin), and every user of that application shares it. Nor by
  `preferred_username`, which can change and in some identity providers the user can edit.
  `trail_report` uses `azp` only to say which client asked.
- Spring Security turns each scope in the token's `scope` claim into a `SCOPE_` authority. The
  app declares `@EnableMethodSecurity(securedEnabled = true)`, and Spring's proxy enforces the
  annotations when clew calls the handler; startup fails without it.

## Why `scope` is in `identity-claims`

`survey_trail` is a `@ClewTask`. It runs on a background thread with no request and no token, so
clew rebuilds the caller there from the `ClewIdentity` it saved: a `Jwt` with only the claims named
in `clew.oauth2.identity-claims`, converted the way Spring converts a real one. Every run, resume
and takeover goes through Spring's proxy as that rebuilt caller, so the `hasAuthority` check on
`survey_trail` is decided again on each run. With `scope` listed, the rebuilt caller holds the same
`SCOPE_` authorities, and the check passes for the ranger. Anything else in the run that checks them
(a downstream bean secured with method security, or `SecurityContextHolder`) sees the ranger.
The survey's result shows it: `fernhollow-loop surveyed by trailhead-ranger with SCOPE_trails:read,
SCOPE_trails:write`, and `SecuredExampleIT` asserts it. Without `scope` in the list, the run's
caller would have no `SCOPE_` authorities and the proxy would fail the task with -32001.

`azp` is listed so that `ctx.identity().claims().get("azp")` names the client in `trail_report`
and in the survey. The claims are kept in the task store until the task expires, so list only the
ones your tools need.

## Server instructions go to everyone

`clew.server.instructions`, and the description of every listed tool, reach every caller. Never
name a tool there that some callers may not see, or hiding it is pointless: this app's
instructions mention only `trail_report` and `sign_logbook`.

## No filter chain of its own

The example declares no `SecurityFilterChain`. With none, clew registers one: the metadata URLs are
open and everything else needs a token. To add your own rules, see
[Your own filter chain](https://jwcarman.org/clew/guides/security/#your-own-filter-chain) in the
clew manual.

## Try it

`requests.http` has the requests in a useful order: the challenge, the metadata, a token request
for each client, then the tools. The tests are the source of truth: no test runs `requests.http`
itself. In IntelliJ IDEA choose the `dev` environment
(`http-client.env.json` holds the port, the Keycloak URL and the realm's local-only secrets). A
token request saves its `access_token` as `{{token}}`, and every MCP request sends it: run the
hiker's token request, then the ranger's, to see both columns of the table above. The survey
request saves its `taskId` for the `tasks/get` after it.

## Tests

- `SecuredExampleTest` needs nothing: `../../mvnw test`. It checks the 401 challenge and the
  metadata. Boot's JWT decoder contacts the issuer only when the first token arrives, so no
  Keycloak is needed.
- `SecuredExampleIT` runs every cell of the table above against Keycloak in a Testcontainers
  container, which the Spring context owns; Boot skips Compose in tests. It needs Docker and is
  skipped unless you pass `-Dexamples.skipITs=false` to `verify`:

  ```shell
  ../../mvnw verify -Dexamples.skipITs=false
  ```
