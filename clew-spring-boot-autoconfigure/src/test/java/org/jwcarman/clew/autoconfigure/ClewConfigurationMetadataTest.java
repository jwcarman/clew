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

package org.jwcarman.clew.autoconfigure;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.events.ClewJdbcEventStoreProperties;
import org.jwcarman.clew.autoconfigure.events.ClewKafkaEventStoreProperties;
import org.jwcarman.clew.autoconfigure.events.ClewNatsEventStoreProperties;
import org.jwcarman.clew.autoconfigure.events.ClewRedisEventStoreProperties;
import org.jwcarman.clew.autoconfigure.security.ClewOAuth2Properties;
import org.jwcarman.clew.autoconfigure.stdio.ClewStdioProperties;
import org.jwcarman.clew.autoconfigure.task.ClewJdbcTaskStoreProperties;
import org.jwcarman.clew.autoconfigure.task.ClewRedisTaskStoreProperties;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewConfigurationMetadataTest {

  private static Map<String, JsonNode> properties() throws IOException {
    try (InputStream in =
        ClewConfigurationMetadataTest.class
            .getClassLoader()
            .getResourceAsStream("META-INF/spring-configuration-metadata.json")) {
      assertThat(in).as("the configuration metadata resource").isNotNull();
      Map<String, JsonNode> byName = new HashMap<>();
      for (JsonNode property : JsonMapper.builder().build().readTree(in).get("properties")) {
        byName.put(property.get("name").asString(), property);
      }
      return byName;
    }
  }

  private static void addComponents(
      Set<String> names, String prefix, Class<? extends Record> type) {
    for (RecordComponent component : type.getRecordComponents()) {
      names.add(prefix + kebab(component.getName()));
    }
  }

  private static void addTypes(
      Map<String, String> types, String prefix, Class<? extends Record> type) {
    for (RecordComponent component : type.getRecordComponents()) {
      types.put(prefix + kebab(component.getName()), component.getGenericType().getTypeName());
    }
  }

  private static String kebab(String name) {
    return name.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
  }

  @Nested
  class Listing {

    @Test
    void every_clew_property_is_listed_with_its_default() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties)
          .containsKeys(
              "clew.server.name",
              "clew.server.version",
              "clew.server.title",
              "clew.server.instructions",
              "clew.server.include-server-info",
              "clew.http.path",
              "clew.http.allowed-origins",
              "clew.http.max-request-bytes",
              "clew.http.request-timeout",
              "clew.encryption.active-key",
              "clew.encryption.previous-keys",
              "clew.replay.token-ttl",
              "clew.replay.max-journal-size",
              "clew.tasks.ttl",
              "clew.tasks.poll-interval",
              "clew.tasks.lease-duration",
              "clew.tasks.heartbeat-interval",
              "clew.tasks.max-journal-size",
              "clew.tasks.node-id",
              "clew.tasks.store",
              "clew.tasks.max-running",
              "clew.tasks.status-interval",
              "clew.tasks.max-attempts",
              "clew.tasks.max-active",
              "clew.tasks.max-active-per-owner",
              "clew.banner.enabled",
              "clew.tools.validate-input",
              "clew.tools.validate-output",
              "clew.observability.record-client-address");
      assertThat(properties.get("clew.tasks.ttl").get("defaultValue").asString()).isEqualTo("1h");
      assertThat(properties.get("clew.tasks.poll-interval").get("defaultValue").asString())
          .isEqualTo("1s");
      assertThat(properties.get("clew.tasks.lease-duration").get("defaultValue").asString())
          .isEqualTo("30s");
      assertThat(properties.get("clew.tasks.heartbeat-interval").get("defaultValue").asString())
          .isEqualTo("10s");
      assertThat(properties.get("clew.tasks.max-journal-size").get("defaultValue").asString())
          .isEqualTo("1MB");
      assertThat(properties.get("clew.tasks.node-id").has("defaultValue")).isFalse();
      assertThat(properties.get("clew.tasks.store").has("defaultValue")).isFalse();
      assertThat(properties.get("clew.tasks.max-running").get("defaultValue").asInt())
          .isEqualTo(256);
      assertThat(properties.get("clew.tasks.status-interval").get("defaultValue").asString())
          .isEqualTo("1s");
      assertThat(properties.get("clew.tasks.max-attempts").get("defaultValue").asInt())
          .isEqualTo(5);
      assertThat(properties.get("clew.tasks.max-active").get("defaultValue").asInt())
          .isEqualTo(10_000);
      assertThat(properties.get("clew.tasks.max-active-per-owner").get("defaultValue").asInt())
          .isEqualTo(100);
    }

    @Test
    void the_server_http_replay_and_tools_defaults_are_listed() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties.get("clew.replay.token-ttl").get("defaultValue").asString())
          .isEqualTo("10m");
      assertThat(properties.get("clew.replay.max-journal-size").get("defaultValue").asString())
          .isEqualTo("64KB");
      assertThat(properties.get("clew.server.version").has("defaultValue")).isFalse();
      assertThat(properties.get("clew.server.instructions").has("defaultValue")).isFalse();
      assertThat(properties.get("clew.server.include-server-info").get("defaultValue").asBoolean())
          .isTrue();
      assertThat(properties.get("clew.http.path").get("defaultValue").asString()).isEqualTo("/mcp");
      assertThat(properties.get("clew.banner.enabled").get("defaultValue").asBoolean()).isTrue();
      assertThat(properties.get("clew.tools.validate-input").get("defaultValue").asBoolean())
          .isTrue();
      assertThat(properties.get("clew.tools.validate-output").get("defaultValue").asBoolean())
          .isFalse();
      assertThat(properties.get("clew.http.max-request-bytes").get("defaultValue").asString())
          .isEqualTo("4MB");
      assertThat(properties.get("clew.http.request-timeout").get("defaultValue").asString())
          .isEqualTo("5m");
    }

    @Test
    void the_encryption_keys_are_described_as_secrets() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties.get("clew.encryption.active-key").get("description").asString())
          .startsWith("Secret: ")
          .contains("requestState", "event cursors", "version control", "ephemeral");
      assertThat(properties.get("clew.encryption.previous-keys").get("description").asString())
          .startsWith("Secret: ")
          .contains("every server has the new active key", "between polls", "leaked");
    }

    @Test
    void every_apps_property_is_listed_with_a_description() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties)
          .containsKeys(
              "clew.apps.listing",
              "clew.apps.versioned-uris",
              "clew.apps.ttl",
              "clew.apps.reload",
              "clew.apps.size-warning",
              "clew.apps.views",
              "clew.apps.defaults.permissions",
              "clew.apps.defaults.domain",
              "clew.apps.defaults.prefers-border",
              "clew.apps.defaults.csp.connect-domains",
              "clew.apps.defaults.csp.resource-domains",
              "clew.apps.defaults.csp.frame-domains",
              "clew.apps.defaults.csp.base-uri-domains");
      properties.forEach((name, property) -> {
        if (name.startsWith("clew.apps.")) {
          assertThat(property.path("description").asString()).as(name).isNotBlank();
        }
      });
      assertThat(properties.get("clew.apps.listing").get("defaultValue").asString())
          .isEqualTo("all");
      assertThat(properties.get("clew.apps.versioned-uris").get("defaultValue").asBoolean())
          .isFalse();
      assertThat(properties.get("clew.apps.ttl").get("defaultValue").asString()).isEqualTo("1h");
      assertThat(properties.get("clew.apps.reload").get("defaultValue").asBoolean()).isFalse();
      assertThat(properties.get("clew.apps.size-warning").get("defaultValue").asString())
          .isEqualTo("1MB");
      assertThat(properties.get("clew.apps.views").get("description").asString())
          .contains("[labyrinth/map]");
    }

    @Test
    void every_skills_property_is_listed_with_a_description() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties).containsKeys("clew.skills.locations", "clew.skills.ttl");
      assertThat(properties.get("clew.skills.locations").get("description").asString())
          .contains("never those inside another jar")
          .contains("native image");
      assertThat(properties.get("clew.skills.ttl").get("description").asString()).isNotBlank();
      assertThat(properties.get("clew.skills.locations").get("defaultValue"))
          .hasToString("[\"classpath*:skills/\"]");
      assertThat(properties.get("clew.skills.ttl").get("defaultValue").asString()).isEqualTo("5m");
    }

    @Test
    void every_events_property_is_listed_with_its_default() throws Exception {
      Map<String, JsonNode> properties = properties();
      Map<String, String> defaults = new HashMap<>();
      properties.forEach((name, property) -> {
        if (name.startsWith("clew.events.")) {
          assertThat(property.path("description").asString()).as(name).isNotBlank();
          defaults.put(name.substring(12), property.path("defaultValue").asString("none"));
        }
      });

      assertThat(properties.get("clew.events.enabled").get("description").asString())
          .startsWith("Beta: ");
      assertThat(defaults)
          .containsExactlyInAnyOrderEntriesOf(
              Map.ofEntries(
                  entry("enabled", "false"),
                  entry("store", "none"),
                  entry("retention", "1h"),
                  entry("poll-interval", "30s"),
                  entry("default-max-events", "100"),
                  entry("max-events", "1000"),
                  entry("scan-limit", "10000"),
                  entry("trim-interval", "1m"),
                  entry("memory.capacity", "10000"),
                  entry("push.enabled", "true"),
                  entry("push.read-interval", "1s"),
                  entry("push.heartbeat", "30s"),
                  entry("push.max-duration", "1h"),
                  entry("push.max-streams", "4000"),
                  entry("push.max-streams-per-caller", "100"),
                  entry("push.max-catch-ups", "4"),
                  entry("push.buffer-size", "4MB"),
                  entry("redis.key-prefix", "clew:events:"),
                  entry("jdbc.table-prefix", "clew_"),
                  entry("jdbc.read-timeout", "30s"),
                  entry("kafka.topic-prefix", "clew.events."),
                  entry("nats.subject-prefix", "clew.events.")));
    }

    @Test
    void the_redis_key_prefix_default_is_listed() throws Exception {
      assertThat(properties().get("clew.tasks.redis.key-prefix").get("defaultValue").asString())
          .isEqualTo("{clew:tasks}:");
    }

    @Test
    void the_oauth2_properties_are_listed_without_defaults() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties)
          .containsKeys(
              "clew.oauth2.resource",
              "clew.oauth2.authorization-servers",
              "clew.oauth2.scopes",
              "clew.oauth2.identity-claims");
      assertThat(properties.get("clew.oauth2.resource").has("defaultValue")).isFalse();
      assertThat(properties.get("clew.oauth2.authorization-servers").get("description").asString())
          .contains("spring.security.oauth2.resourceserver.jwt.issuer-uri");
    }

    @Test
    void the_stdio_properties_are_listed_with_their_defaults() throws Exception {
      Map<String, JsonNode> properties = properties();

      assertThat(properties.get("clew.stdio.enabled").get("defaultValue").asBoolean()).isTrue();
      assertThat(
              DataSize.parse(
                  properties.get("clew.stdio.max-message-bytes").get("defaultValue").asString()))
          .isEqualTo(DataSize.ofMegabytes(4));
      assertThat(
              DurationStyle.detectAndParse(
                  properties.get("clew.stdio.shutdown-grace").get("defaultValue").asString()))
          .isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void the_jdbc_table_name_default_is_listed() throws Exception {
      assertThat(properties().get("clew.tasks.jdbc.table-name").get("defaultValue").asString())
          .isEqualTo("clew_task");
    }

    @Test
    void the_metadata_lists_exactly_the_record_components() throws Exception {
      Set<String> expected = new TreeSet<>();
      addComponents(expected, "clew.server.", ClewProperties.Server.class);
      addComponents(expected, "clew.server.icons[].", ClewProperties.Icon.class);
      addComponents(expected, "clew.http.", ClewProperties.Http.class);
      addComponents(expected, "clew.encryption.", ClewProperties.Encryption.class);
      addComponents(expected, "clew.replay.", ClewProperties.Replay.class);
      addComponents(expected, "clew.tasks.", ClewProperties.Tasks.class);
      addComponents(expected, "clew.tasks.redis.", ClewRedisTaskStoreProperties.class);
      addComponents(expected, "clew.tasks.jdbc.", ClewJdbcTaskStoreProperties.class);
      addComponents(expected, "clew.banner.", ClewProperties.Banner.class);
      addComponents(expected, "clew.tools.", ClewProperties.Tools.class);
      addComponents(expected, "clew.observability.", ClewProperties.Observability.class);
      addComponents(expected, "clew.oauth2.", ClewOAuth2Properties.class);
      addComponents(expected, "clew.stdio.", ClewStdioProperties.class);
      addComponents(expected, "clew.apps.", ClewProperties.Apps.class);
      addComponents(expected, "clew.apps.defaults.", ClewProperties.Defaults.class);
      addComponents(expected, "clew.apps.defaults.csp.", ClewProperties.Csp.class);
      addComponents(expected, "clew.skills.", ClewProperties.Skills.class);
      addComponents(expected, "clew.events.", ClewProperties.Events.class);
      addComponents(expected, "clew.events.memory.", ClewProperties.Events.Memory.class);
      addComponents(expected, "clew.events.push.", ClewProperties.Events.Push.class);
      addComponents(expected, "clew.events.redis.", ClewRedisEventStoreProperties.class);
      addComponents(expected, "clew.events.jdbc.", ClewJdbcEventStoreProperties.class);
      addComponents(expected, "clew.events.kafka.", ClewKafkaEventStoreProperties.class);
      addComponents(expected, "clew.events.nats.", ClewNatsEventStoreProperties.class);
      // Nested records are groups, not properties.
      expected.remove("clew.events.memory");
      expected.remove("clew.events.push");
      expected.remove("clew.apps.defaults");
      expected.remove("clew.apps.defaults.csp");

      assertThat(properties().keySet()).containsExactlyInAnyOrderElementsOf(expected);
    }
  }

  @Nested
  class Consistency {

    @Test
    void the_listed_defaults_are_the_bound_defaults() throws Exception {
      Map<String, JsonNode> properties = properties();
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
          .run(context -> {
            ClewProperties bound = context.getBean(ClewProperties.class);
            assertThat(properties.get("clew.server.version").has("defaultValue")).isFalse();
            assertThat(bound.server().version()).isNull();
            assertThat(
                    properties
                        .get("clew.server.include-server-info")
                        .get("defaultValue")
                        .asBoolean())
                .isEqualTo(bound.server().includeServerInfo());
            assertThat(properties.get("clew.http.path").get("defaultValue").asString())
                .isEqualTo(bound.http().path());
            assertThat(
                    DataSize.parse(
                        properties
                            .get("clew.http.max-request-bytes")
                            .get("defaultValue")
                            .asString()))
                .isEqualTo(bound.http().maxRequestBytes());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.http.request-timeout").get("defaultValue").asString()))
                .isEqualTo(bound.http().requestTimeout());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.replay.token-ttl").get("defaultValue").asString()))
                .isEqualTo(bound.replay().tokenTtl());
            assertThat(
                    DataSize.parse(
                        properties
                            .get("clew.replay.max-journal-size")
                            .get("defaultValue")
                            .asString()))
                .isEqualTo(bound.replay().maxJournalSize());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.tasks.ttl").get("defaultValue").asString()))
                .isEqualTo(bound.tasks().ttl());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.tasks.poll-interval").get("defaultValue").asString()))
                .isEqualTo(bound.tasks().pollInterval());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.tasks.lease-duration").get("defaultValue").asString()))
                .isEqualTo(bound.tasks().leaseDuration());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties
                            .get("clew.tasks.heartbeat-interval")
                            .get("defaultValue")
                            .asString()))
                .isEqualTo(bound.tasks().heartbeatInterval());
            assertThat(
                    DataSize.parse(
                        properties
                            .get("clew.tasks.max-journal-size")
                            .get("defaultValue")
                            .asString()))
                .isEqualTo(bound.tasks().maxJournalSize());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.apps.ttl").get("defaultValue").asString()))
                .isEqualTo(bound.apps().ttl());
            assertThat(
                    DataSize.parse(
                        properties.get("clew.apps.size-warning").get("defaultValue").asString()))
                .isEqualTo(bound.apps().sizeWarning());
            assertThat(properties.get("clew.apps.listing").get("defaultValue").asString())
                .isEqualToIgnoringCase(bound.apps().listing().name());
            assertThat(
                    DurationStyle.detectAndParse(
                        properties.get("clew.skills.ttl").get("defaultValue").asString()))
                .isEqualTo(bound.skills().ttl());
            assertThat(
                    properties.get("clew.skills.locations").get("defaultValue").get(0).asString())
                .isEqualTo(bound.skills().locations().getFirst());
          });
    }

    @Test
    void each_listed_type_is_the_record_components_type() throws Exception {
      Map<String, String> expected = new HashMap<>();
      addTypes(expected, "clew.server.", ClewProperties.Server.class);
      addTypes(expected, "clew.server.icons[].", ClewProperties.Icon.class);
      addTypes(expected, "clew.http.", ClewProperties.Http.class);
      addTypes(expected, "clew.encryption.", ClewProperties.Encryption.class);
      addTypes(expected, "clew.replay.", ClewProperties.Replay.class);
      addTypes(expected, "clew.tasks.", ClewProperties.Tasks.class);
      addTypes(expected, "clew.tasks.redis.", ClewRedisTaskStoreProperties.class);
      addTypes(expected, "clew.tasks.jdbc.", ClewJdbcTaskStoreProperties.class);
      addTypes(expected, "clew.banner.", ClewProperties.Banner.class);
      addTypes(expected, "clew.tools.", ClewProperties.Tools.class);
      addTypes(expected, "clew.observability.", ClewProperties.Observability.class);
      addTypes(expected, "clew.oauth2.", ClewOAuth2Properties.class);
      addTypes(expected, "clew.stdio.", ClewStdioProperties.class);
      addTypes(expected, "clew.apps.", ClewProperties.Apps.class);
      addTypes(expected, "clew.apps.defaults.", ClewProperties.Defaults.class);
      addTypes(expected, "clew.apps.defaults.csp.", ClewProperties.Csp.class);
      addTypes(expected, "clew.skills.", ClewProperties.Skills.class);
      addTypes(expected, "clew.events.", ClewProperties.Events.class);
      addTypes(expected, "clew.events.memory.", ClewProperties.Events.Memory.class);
      addTypes(expected, "clew.events.push.", ClewProperties.Events.Push.class);
      addTypes(expected, "clew.events.redis.", ClewRedisEventStoreProperties.class);
      addTypes(expected, "clew.events.jdbc.", ClewJdbcEventStoreProperties.class);
      addTypes(expected, "clew.events.kafka.", ClewKafkaEventStoreProperties.class);
      addTypes(expected, "clew.events.nats.", ClewNatsEventStoreProperties.class);
      // Nested records are groups, not properties.
      expected.remove("clew.events.memory");
      expected.remove("clew.events.push");
      expected.remove("clew.apps.defaults");
      expected.remove("clew.apps.defaults.csp");

      Map<String, String> listed = new HashMap<>();
      properties().forEach((name, property) -> listed.put(name, property.get("type").asString()));

      assertThat(listed).isEqualTo(expected);
    }
  }
}
