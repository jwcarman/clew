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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

/**
 * The application of {@link ClewOAuth2ConfigurerTest}, served under a context path: the challenge
 * must name a metadata URL the application serves. Forwarded headers are on, prefix included, as
 * behind a proxy, and a client's {@code X-Forwarded-Prefix} must not change that URL.
 */
@SpringBootTest(
    classes = ClewOAuth2ConfigurerTest.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      "server.servlet.context-path=/app",
      "server.request.header.forwarded.strategy=framework",
      "server.request.header.forwarded.use-prefix=true"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ContextPathTest {

  private static final Pattern RESOURCE_METADATA =
      Pattern.compile("resource_metadata=\"([^\"]+)\"");

  @LocalServerPort private int port;

  private final HttpClient client = HttpClient.newHttpClient();

  private String base() {
    return "http://127.0.0.1:" + port;
  }

  @Test
  void resource_metadata_is_served_with_a_context_path() throws Exception {
    HttpResponse<String> challenged =
        client.send(
            HttpRequest.newBuilder(URI.create(base() + "/app/mcp"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(challenged.statusCode()).isEqualTo(401);
    Matcher matcher =
        RESOURCE_METADATA.matcher(challenged.headers().firstValue("WWW-Authenticate").orElse(""));
    assertThat(matcher.find()).isTrue();
    URI metadataUrl = URI.create(matcher.group(1));

    assertThat(metadataUrl)
        .hasToString("https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp");

    // The public host is a proxy's; ask this server for the same path.
    HttpResponse<String> metadata =
        client.send(
            HttpRequest.newBuilder(URI.create(base() + metadataUrl.getRawPath())).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(metadata.statusCode()).isEqualTo(200);
    assertThat(JsonMapper.builder().build().readTree(metadata.body()).get("resource").asString())
        .isEqualTo(Tokens.RESOURCE);
  }

  @Test
  void a_forwarded_prefix_does_not_change_resource_metadata() throws Exception {
    HttpResponse<String> challenged =
        client.send(
            HttpRequest.newBuilder(URI.create(base() + "/app/mcp"))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-Prefix", "/x\"y")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(challenged.statusCode()).isEqualTo(401);
    assertThat(challenged.headers().firstValue("WWW-Authenticate"))
        .hasValue(
            "Bearer resource_metadata=\"https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp\", scope=\"mcp:tools mcp:read\"");
  }
}
