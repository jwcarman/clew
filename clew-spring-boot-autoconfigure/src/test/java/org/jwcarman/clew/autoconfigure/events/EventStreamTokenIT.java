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
package org.jwcarman.clew.autoconfigure.events;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp.ParcelDelayed;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Event streams over HTTP of a caller with a real access token, which soon expires. */
@SpringBootTest(
    classes = {WireApp.class, EventStreamTokenIT.Decoder.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      // application.properties excludes OAuth2 and Boot's security; this test is about them.
      "spring.autoconfigure.exclude=",
      "clew.oauth2.resource=" + EventStreamTokenIT.RESOURCE,
      "clew.oauth2.authorization-servers=" + EventStreamTokenIT.ISSUER,
      "clew.events.store=memory",
      "clew.events.enabled=true"
    })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventStreamTokenIT {

  static final String RESOURCE = "https://mcp.example.com/mcp";
  static final String ISSUER = "https://issuer.example.com/realms/clew";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String EVENT = "parcel_delayed";
  private static final SecretKey KEY = newKey();

  /** Only a failing test waits this long; it is shorter than any stream that goes on. */
  private static final long DEADLINE_SECONDS = 20;

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** Accepts the test's own tokens. */
  @Configuration(proxyBeanMethods = false)
  static class Decoder {

    @Bean
    JwtDecoder jwtDecoder() {
      return NimbusJwtDecoder.withSecretKey(KEY).build();
    }
  }

  @LocalServerPort private int port;
  @Autowired private ApplicationEventPublisher publisher;
  @Autowired private MeterRegistry meters;

  private final HttpClient http = HttpClient.newHttpClient();

  @AfterEach
  void closeClient() {
    http.shutdownNow();
  }

  private static SecretKey newKey() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return new SecretKeySpec(key, "HmacSHA256");
  }

  /** A token of Alice's; the expiry loses its fraction of a second. */
  private static String token(Instant expiry) {
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject("alice")
            .audience(List.of(RESOURCE))
            .issuedAt(expiry.minus(Duration.ofMinutes(5)))
            .expiresAt(expiry)
            .build();
    return NimbusJwtEncoder.withSecretKey(KEY)
        .build()
        .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
        .getTokenValue();
  }

  /** Sends a request about the event and returns every message of the response, once it ended. */
  private List<JsonNode> send(String token, String method, String cursor) {
    ObjectNode params = JSON.createObjectNode().put("name", EVENT).put("cursor", cursor);
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.putObject("io.modelcontextprotocol/clientCapabilities");
    ObjectNode body = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 1);
    body.put("method", method).set("params", params);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .header("Mcp-Name", EVENT)
            .POST(BodyPublishers.ofString(body.toString()))
            .build();
    HttpResponse<String> response =
        http.sendAsync(request, BodyHandlers.ofString())
            .orTimeout(DEADLINE_SECONDS, TimeUnit.SECONDS)
            .join();
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return response
        .body()
        .lines()
        .map(line -> line.startsWith("data:") ? line.substring(5).strip() : line)
        .filter(line -> line.startsWith("{"))
        .map(JSON::readTree)
        .toList();
  }

  /** Checks that the stream opened and ended with its result, and returns its cursor. */
  private String openedAndEnded(List<JsonNode> messages) {
    assertThat(messages).hasSize(2);
    assertThat(messages.getFirst().path("method").asString(""))
        .isEqualTo("notifications/events/active");
    assertThat(messages.getLast().at("/result/resultType").asString("")).isEqualTo("complete");
    assertThat(
            meters
                .get("clew.event.stream.duration")
                .tags("clew.event.name", EVENT, "clew.event.stream.end", "expired")
                .timer()
                .count())
        .isEqualTo(1);
    return messages.getFirst().at("/params/cursor").stringValue();
  }

  @Test
  void a_stream_ends_with_its_result_when_the_token_expires_and_a_new_token_goes_on() {
    Instant expiry = Instant.ofEpochSecond(Instant.now().plusSeconds(3).getEpochSecond());

    String cursor = openedAndEnded(send(token(expiry), "events/stream", null));

    assertThat(Instant.now()).isAfterOrEqualTo(expiry);
    publisher.publishEvent(new ParcelDelayed("p-1", "acme", Optional.empty()));
    String fresh = token(Instant.now().plus(Duration.ofMinutes(5)));
    List<JsonNode> answer = send(fresh, "events/poll", cursor);
    assertThat(answer).hasSize(1);
    assertThat(answer.getFirst().at("/result/events/0/data/parcel").asString("")).isEqualTo("p-1");
  }

  /** Spring Security accepts a token for a minute after it expired, as clocks differ. */
  @Test
  void a_token_that_has_just_expired_opens_a_stream_that_ends_at_once() {
    String expired = token(Instant.now().minusSeconds(5));

    openedAndEnded(send(expired, "events/stream", null));
  }
}
