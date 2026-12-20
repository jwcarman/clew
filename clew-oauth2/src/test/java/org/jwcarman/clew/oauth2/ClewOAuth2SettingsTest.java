/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.clew.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewOAuth2SettingsTest {

  private static final List<String> SERVERS = List.of("https://issuer.example.com");
  private static final String RESOURCE = "https://mcp.example.com/mcp";
  private static final String RESOURCE_PROPERTY = "clew.oauth2.resource";
  private static final String SERVERS_PROPERTY = "clew.oauth2.authorization-servers";
  private static final String SCOPES_PROPERTY = "clew.oauth2.scopes";
  private static final String CLAIMS_PROPERTY = "clew.oauth2.identity-claims";

  private static ClewOAuth2Settings withResource(String resource) {
    return new ClewOAuth2Settings(resource, SERVERS, List.of(), List.of(), "/mcp");
  }

  private static ClewOAuth2Settings withServers(List<String> servers) {
    return new ClewOAuth2Settings(RESOURCE, servers, List.of(), List.of(), "/mcp");
  }

  private static ClewOAuth2Settings withScopes(String... scopes) {
    return new ClewOAuth2Settings(RESOURCE, SERVERS, Arrays.asList(scopes), List.of(), "/mcp");
  }

  private static ClewOAuth2Settings withIdentityClaims(List<String> claims) {
    return new ClewOAuth2Settings(RESOURCE, SERVERS, List.of(), claims, "/mcp");
  }

  private static ClewOAuth2Settings withPath(String path) {
    return new ClewOAuth2Settings(RESOURCE, SERVERS, List.of(), List.of(), path);
  }

  @Nested
  class Valid_settings {

    @Test
    void keep_their_values() {
      ClewOAuth2Settings settings =
          new ClewOAuth2Settings(RESOURCE, SERVERS, List.of("mcp:tools"), List.of("email"), "/mcp");

      assertThat(settings.resource()).isEqualTo(RESOURCE);
      assertThat(settings.authorizationServers()).isEqualTo(SERVERS);
      assertThat(settings.scopes()).containsExactly("mcp:tools");
      assertThat(settings.identityClaims()).containsExactly("email");
      assertThat(settings.mcpPath()).isEqualTo("/mcp");
    }

    @Test
    void null_scopes_and_identity_claims_are_empty() {
      ClewOAuth2Settings settings = new ClewOAuth2Settings(RESOURCE, SERVERS, null, null, "/mcp");

      assertThat(settings.scopes()).isEmpty();
      assertThat(settings.identityClaims()).isEmpty();
    }

    @Test
    void the_lists_are_copied() {
      List<String> scopes = new ArrayList<>(List.of("a"));
      ClewOAuth2Settings settings =
          new ClewOAuth2Settings(RESOURCE, SERVERS, scopes, List.of(), "/mcp");
      scopes.add("b");

      assertThat(settings.scopes()).containsExactly("a");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "http://localhost:8080/mcp",
          "http://127.0.0.1/mcp",
          "HTTPS://MCP.EXAMPLE.COM",
          "http://LOCALHOST/mcp"
        })
    void allow_https_and_http_on_loopback(String resource) {
      assertThat(withResource(resource).resource()).isEqualTo(resource);
    }

    @Test
    void allow_an_http_authorization_server() {
      assertThat(withServers(List.of("http://localhost:9000/realms/a")).authorizationServers())
          .containsExactly("http://localhost:9000/realms/a");
    }
  }

  @Nested
  class The_resource {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void is_required(String resource) {
      assertThatThrownBy(() -> withResource(resource))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("must be set");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "mcp.example.com/mcp",
          "/mcp",
          "ftp://mcp.example.com/mcp",
          "https:///mcp",
          "https://exa mple.com",
          "urn:example:mcp"
        })
    void must_be_an_absolute_https_uri(String resource) {
      assertThatThrownBy(() -> withResource(resource))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("absolute https URI");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "http://mcp.example.com/mcp",
          "http://10.0.0.1/mcp",
          "http://localhost.evil.com"
        })
    void may_be_http_only_on_loopback(String resource) {
      assertThatThrownBy(() -> withResource(resource))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("localhost");
    }

    @Test
    void must_not_have_a_fragment() {
      assertThatThrownBy(() -> withResource("https://mcp.example.com/mcp#x"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("fragment");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://u:p@mcp.example.com/mcp", "https://u@mcp.example.com/mcp"})
    void must_not_have_userinfo(String resource) {
      assertThatThrownBy(() -> withResource(resource))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("user information")
          .hasMessageNotContaining("u:p");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://mcp.example.com/mcp?tenant=a", "https://mcp.example.com/mcp?"})
    void must_not_have_a_query(String resource) {
      assertThatThrownBy(() -> withResource(resource))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(RESOURCE_PROPERTY)
          .hasMessageContaining("query");
    }
  }

  @Nested
  class The_authorization_servers {

    @Test
    void are_required() {
      List<String> none = List.of();

      assertThatThrownBy(() -> withServers(none))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SERVERS_PROPERTY)
          .hasMessageContaining("issuer-uri");
    }

    @Test
    void must_not_be_null() {
      assertThatThrownBy(() -> withServers(null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SERVERS_PROPERTY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer.example.com", " ", "ftp://issuer.example.com", "https://"})
    void must_be_absolute_http_uris(String server) {
      List<String> servers = List.of(server);

      assertThatThrownBy(() -> withServers(servers))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SERVERS_PROPERTY);
    }

    @Test
    void must_not_hold_null() {
      List<String> servers = Arrays.asList("https://a.example.com", null);

      assertThatThrownBy(() -> withServers(servers))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SERVERS_PROPERTY);
    }
  }

  @Nested
  class The_scopes {

    @Test
    void a_scope_with_a_quote_is_refused() {
      assertThatThrownBy(() -> withScopes("mcp:tools", "quo\"te"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SCOPES_PROPERTY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "two words", "back\\slash", "tab\t", "cr\r", "lf\n"})
    void must_hold_no_whitespace_or_backslash(String scope) {
      assertThatThrownBy(() -> withScopes(scope))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SCOPES_PROPERTY);
    }

    @Test
    void must_not_hold_null() {
      assertThatThrownBy(() -> withScopes("a", null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(SCOPES_PROPERTY);
    }
  }

  @Nested
  class The_identity_claims {

    @Test
    void must_not_hold_a_blank_name() {
      List<String> claims = List.of(" ");

      assertThatThrownBy(() -> withIdentityClaims(claims))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(CLAIMS_PROPERTY);
    }

    @Test
    void must_not_hold_null() {
      List<String> claims = Arrays.asList("email", null);

      assertThatThrownBy(() -> withIdentityClaims(claims))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(CLAIMS_PROPERTY);
    }
  }

  @Nested
  class The_mcp_path {

    @Test
    void a_path_with_a_quote_is_refused() {
      assertThatThrownBy(() -> withPath("/mcp\""))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("clew.http.path");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp\r\nX: y", "/mcp\n", "/mcp\r"})
    void a_path_with_a_line_break_is_refused(String path) {
      assertThatThrownBy(() -> withPath(path))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("clew.http.path");
    }

    /** Spaces, a doubled slash and a backslash included: the path is the operator's own. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "/",
          "/mcp",
          "/api/v1/mcp-x_y~z",
          "/a%20b",
          "/a:b@c!$&'()*+,;=",
          "/m cp",
          "//mcp",
          "/mcp\\x"
        })
    void may_be_any_plain_path(String path) {
      assertThat(withPath(path).mcpPath()).isEqualTo(path);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"mcp"})
    void must_start_with_a_slash(String path) {
      assertThatThrownBy(() -> withPath(path))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("clew.http.path");
    }
  }
}
