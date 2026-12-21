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

package org.jwcarman.clew.examples.everything.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * CORS on the MCP endpoint, for a host that runs in a browser: with {@code
 * everything.cors.allowed-origins} set, a listed page's preflight passes and its responses carry
 * {@code Access-Control-Allow-Origin}; with it unset, nothing does.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EverythingHttpCorsTest {

  private static final String HOST = "http://localhost:8093";
  private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";

  /** What the MCP client SDK sends with a tools/call for describe_room. */
  private static final String MCP_HEADERS =
      "accept,content-type,mcp-protocol-version,mcp-method,mcp-name,mcp-param-room";

  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private static ConfigurableApplicationContext withCors;
  private static ConfigurableApplicationContext withoutCors;

  @BeforeAll
  static void start() {
    withCors = launch("--everything.cors.allowed-origins=" + HOST);
    withoutCors = launch();
  }

  @AfterAll
  static void stop() {
    withCors.close();
    withoutCors.close();
  }

  @Nested
  class With_allowed_origins {

    @Test
    void a_listed_origin_passes_the_preflight_for_a_post_with_the_mcp_headers() {
      HttpResponse<String> preflight = preflight(withCors, HOST);

      assertThat(preflight.statusCode()).isEqualTo(200);
      assertThat(preflight.headers().firstValue(ALLOW_ORIGIN)).hasValue(HOST);
      assertThat(preflight.headers().firstValue("Access-Control-Allow-Methods"))
          .hasValueSatisfying(methods -> assertThat(methods).contains("POST"));
      assertThat(preflight.headers().firstValue("Access-Control-Allow-Headers"))
          .hasValueSatisfying(headers ->
              assertThat(headers.toLowerCase().split(",\\s*")).contains(MCP_HEADERS.split(",")));
    }

    @Test
    void a_listed_origin_gets_the_allow_origin_header_on_a_call() {
      McpResponse response = client(withCors).withOrigin(HOST).discover();

      assertThat(response.status()).isEqualTo(200);
      assertThat(response.headers().firstValue(ALLOW_ORIGIN)).hasValue(HOST);
    }

    @Test
    void an_unlisted_origin_fails_the_preflight() {
      HttpResponse<String> preflight = preflight(withCors, "http://localhost:9999");

      assertThat(preflight.statusCode()).isEqualTo(403);
      assertThat(preflight.headers().firstValue(ALLOW_ORIGIN)).isEmpty();
    }
  }

  @Nested
  class Without_allowed_origins {

    @Test
    void a_preflight_gets_no_allow_origin_header() {
      HttpResponse<String> preflight = preflight(withoutCors, HOST);

      assertThat(preflight.headers().firstValue(ALLOW_ORIGIN)).isEmpty();
    }

    @Test
    void a_call_from_a_loopback_page_is_served_with_no_allow_origin_header() {
      McpResponse response = client(withoutCors).withOrigin(HOST).discover();

      assertThat(response.status()).isEqualTo(200);
      assertThat(response.headers().firstValue(ALLOW_ORIGIN)).isEmpty();
    }
  }

  private static ConfigurableApplicationContext launch(String... args) {
    String[] all = new String[args.length + 3];
    all[0] = "--server.port=0";
    all[1] = "--spring.main.banner-mode=off";
    all[2] = "--logging.level.root=WARN";
    System.arraycopy(args, 0, all, 3, args.length);
    return SpringApplication.run(EverythingHttpApp.class, all);
  }

  private static URI mcpUri(ConfigurableApplicationContext app) {
    int port = app.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    return URI.create("http://localhost:" + port + "/mcp");
  }

  private static McpTestClient client(ConfigurableApplicationContext app) {
    return new McpTestClient(mcpUri(app));
  }

  /** The browser's preflight for a POST from a page at {@code origin}. */
  private static HttpResponse<String> preflight(ConfigurableApplicationContext app, String origin) {
    HttpRequest request =
        HttpRequest.newBuilder(mcpUri(app))
            .method("OPTIONS", BodyPublishers.noBody())
            .header("Origin", origin)
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", MCP_HEADERS)
            .build();
    try {
      return HTTP.send(request, BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException("The preflight to " + request.uri() + " failed", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted sending the preflight", e);
    }
  }
}
