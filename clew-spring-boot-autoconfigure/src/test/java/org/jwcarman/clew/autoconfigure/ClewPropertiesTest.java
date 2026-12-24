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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.model.apps.AppPermission;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewPropertiesTest {

  private static final String HTTP_PATH = "clew.http.path";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  @Nested
  class Binding {

    @Test
    void defaults_apply_when_nothing_is_configured() {
      runner.run(context -> {
        ClewProperties properties = context.getBean(ClewProperties.class);
        assertThat(properties.server().name()).isNull();
        assertThat(properties.server().version()).isNull();
        assertThat(properties.server().instructions()).isNull();
        assertThat(properties.server().includeServerInfo()).isTrue();
        assertThat(properties.server().title()).isNull();
        assertThat(properties.http().path()).isEqualTo("/mcp");
        assertThat(properties.http().allowedOrigins()).isEmpty();
        assertThat(properties.http().maxRequestBytes()).isEqualTo(DataSize.ofMegabytes(4));
        assertThat(properties.http().requestTimeout()).isEqualTo(Duration.ofMinutes(5));
      });
    }

    @Test
    void properties_bind() {
      runner
          .withPropertyValues(
              "clew.http.path=/x",
              "clew.http.allowed-origins=https://a.example,https://b.example",
              "clew.http.max-request-bytes=1MB",
              "clew.http.request-timeout=45s",
              "clew.server.name=y",
              "clew.server.version=1.2.3",
              "clew.server.title=Why")
          .run(context -> {
            ClewProperties properties = context.getBean(ClewProperties.class);
            assertThat(properties.http().path()).isEqualTo("/x");
            assertThat(properties.http().allowedOrigins())
                .isEqualTo(List.of("https://a.example", "https://b.example"));
            assertThat(properties.http().maxRequestBytes()).isEqualTo(DataSize.ofMegabytes(1));
            assertThat(properties.http().requestTimeout()).isEqualTo(Duration.ofSeconds(45));
            assertThat(properties.server().name()).isEqualTo("y");
            assertThat(properties.server().version()).isEqualTo("1.2.3");
            assertThat(properties.server().title()).isEqualTo("Why");
          });
    }

    @Test
    void the_skills_defaults_apply() {
      runner.run(context -> {
        ClewProperties.Skills skills = context.getBean(ClewProperties.class).skills();
        assertThat(skills.locations()).containsExactly("classpath*:skills/");
        assertThat(skills.ttl()).isEqualTo(Duration.ofMinutes(5));
      });
    }

    @Test
    void the_skills_properties_bind() {
      runner
          .withPropertyValues(
              "clew.skills.locations=classpath*:skill-fixtures/empty/,classpath*:skill-fixtures/nested/",
              "clew.skills.ttl=0")
          .run(context -> {
            ClewProperties.Skills skills = context.getBean(ClewProperties.class).skills();
            assertThat(skills.locations())
                .containsExactly(
                    "classpath*:skill-fixtures/empty/", "classpath*:skill-fixtures/nested/");
            assertThat(skills.ttl()).isZero();
          });
    }

    @Test
    void the_events_defaults_apply() {
      runner.run(context ->
          assertThat(context.getBean(ClewProperties.class).events())
              .isEqualTo(
                  new ClewProperties.Events(
                      false,
                      ClewProperties.EventStoreType.MEMORY, // which the test runner names
                      Duration.ofHours(1),
                      Duration.ofSeconds(30),
                      100,
                      1000,
                      10_000,
                      Duration.ofMinutes(1),
                      new ClewProperties.Events.Memory(10_000),
                      new ClewProperties.Events.Push(
                          true,
                          Duration.ofSeconds(1),
                          Duration.ofSeconds(30),
                          Duration.ofHours(1),
                          4000,
                          100,
                          4,
                          DataSize.ofMegabytes(4)))));
    }

    @Test
    void the_events_properties_bind() {
      runner
          .withPropertyValues(
              "clew.events.enabled=true",
              "clew.events.store=memory",
              "clew.events.retention=2h",
              "clew.events.poll-interval=5s",
              "clew.events.default-max-events=7",
              "clew.events.max-events=7",
              "clew.events.scan-limit=9",
              "clew.events.trim-interval=3m",
              "clew.events.memory.capacity=1",
              "clew.events.push.enabled=false",
              "clew.events.push.read-interval=250ms",
              "clew.events.push.heartbeat=5s",
              "clew.events.push.max-duration=10m",
              "clew.events.push.max-streams=3",
              "clew.events.push.max-streams-per-caller=2",
              "clew.events.push.max-catch-ups=1",
              "clew.events.push.buffer-size=0")
          .run(context ->
              assertThat(context.getBean(ClewProperties.class).events())
                  .isEqualTo(
                      new ClewProperties.Events(
                          true,
                          ClewProperties.EventStoreType.MEMORY,
                          Duration.ofHours(2),
                          Duration.ofSeconds(5),
                          7,
                          7,
                          9,
                          Duration.ofMinutes(3),
                          new ClewProperties.Events.Memory(1),
                          new ClewProperties.Events.Push(
                              false,
                              Duration.ofMillis(250),
                              Duration.ofSeconds(5),
                              Duration.ofMinutes(10),
                              3,
                              2,
                              1,
                              DataSize.ofBytes(0)))));
    }

    @ParameterizedTest
    @CsvSource({
      "retention, 0s, PT0S",
      "poll-interval, -1s, PT-1S",
      "trim-interval, 0s, PT0S",
      "default-max-events, 0, 0",
      "max-events, 0, 0",
      "scan-limit, -1, -1",
      "memory.capacity, 0, 0",
      "push.read-interval, 0s, PT0S",
      "push.max-duration, -1s, PT-1S",
      "push.max-streams, 0, 0",
      "push.max-streams-per-caller, 0, 0",
      "push.max-catch-ups, 0, 0"
    })
    void an_events_bound_that_is_not_positive_fails_startup(
        String property, String value, String shown) {
      runner
          .withPropertyValues("clew.events." + property + "=" + value)
          .run(context ->
              assertThat(rootCause(context.getStartupFailure()))
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage("clew.events.%s is %s; set it to more than 0", property, shown));
    }

    @Test
    void a_heartbeat_under_5_seconds_fails_startup() {
      runner
          .withPropertyValues("clew.events.push.heartbeat=4999ms")
          .run(context ->
              assertThat(rootCause(context.getStartupFailure()))
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage(
                      "clew.events.push.heartbeat is PT4.999S; set it to at least 5 seconds"));
    }

    @Test
    void a_negative_buffer_size_fails_startup() {
      runner
          .withPropertyValues("clew.events.push.buffer-size=-1KB")
          .run(context ->
              assertThat(rootCause(context.getStartupFailure()))
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage("clew.events.push.buffer-size is -1024B; set it to 0 or more"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"push.read-interval", "push.heartbeat", "push.max-duration"})
    void a_time_too_long_to_count_in_nanoseconds_fails_startup(String property) {
      runner
          .withPropertyValues("clew.events." + property + "=200000d")
          .run(context ->
              assertThat(rootCause(context.getStartupFailure()))
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage(
                      "clew.events.%s is PT4800000H; set it to at most 100000 days", property));
    }

    @Test
    void more_events_by_default_than_the_maximum_fails_startup() {
      runner
          .withPropertyValues("clew.events.max-events=99")
          .run(context ->
              assertThat(rootCause(context.getStartupFailure()))
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessage(
                      "clew.events.default-max-events is 100, more than"
                          + " clew.events.max-events, which is 99"));
    }

    @Test
    void the_banner_is_enabled_by_default() {
      runner.run(
          context -> assertThat(context.getBean(ClewProperties.class).banner().enabled()).isTrue());
    }

    @Test
    void tool_input_is_validated_and_output_is_not_by_default() {
      runner.run(context -> {
        ClewProperties.Tools tools = context.getBean(ClewProperties.class).tools();
        assertThat(tools.validateInput()).isTrue();
        assertThat(tools.validateOutput()).isFalse();
      });
    }

    @Test
    void tool_validation_can_be_switched() {
      runner
          .withPropertyValues("clew.tools.validate-input=false", "clew.tools.validate-output=true")
          .run(context -> {
            ClewProperties.Tools tools = context.getBean(ClewProperties.class).tools();
            assertThat(tools.validateInput()).isFalse();
            assertThat(tools.validateOutput()).isTrue();
          });
    }

    @Test
    void the_client_address_is_not_recorded_unless_asked() {
      runner.run(context ->
          assertThat(context.getBean(ClewProperties.class).observability().recordClientAddress())
              .isFalse());
      runner
          .withPropertyValues("clew.observability.record-client-address=true")
          .run(context ->
              assertThat(
                      context.getBean(ClewProperties.class).observability().recordClientAddress())
                  .isTrue());
    }

    @Test
    void the_banner_can_be_disabled() {
      runner
          .withPropertyValues("clew.banner.enabled=false")
          .run(context ->
              assertThat(context.getBean(ClewProperties.class).banner().enabled()).isFalse());
    }

    @Test
    void a_port_that_is_only_another_schemes_default_binds() {
      runner
          .withPropertyValues(
              "clew.http.allowed-origins=http://app.example:443,https://app.example:80")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void origins_of_scheme_host_and_optional_port_bind() {
      runner
          .withPropertyValues(
              "clew.http.allowed-origins=https://app.example,http://localhost:8080,http://[::1]:3000")
          .run(context -> assertThat(context).hasNotFailed());
    }
  }

  @Nested
  class Apps {

    @Test
    void the_apps_defaults_apply_when_nothing_is_configured() {
      runner.run(context -> {
        ClewProperties.Apps apps = context.getBean(ClewProperties.class).apps();
        assertThat(apps.listing()).isEqualTo(AppListing.ALL);
        assertThat(apps.versionedUris()).isFalse();
        assertThat(apps.ttl()).isEqualTo(Duration.ofHours(1));
        assertThat(apps.reload()).isFalse();
        assertThat(apps.sizeWarning()).isEqualTo(DataSize.ofMegabytes(1));
        assertThat(apps.sizeWarning().toBytes()).isEqualTo(1_048_576L);
        assertThat(apps.defaults()).isEqualTo(new ClewProperties.Defaults(null, null, null, null));
        assertThat(apps.views()).isEmpty();
      });
    }

    @Test
    void the_apps_properties_bind() {
      runner
          .withPropertyValues(
              "clew.apps.listing=filtered",
              "clew.apps.versioned-uris=true",
              "clew.apps.ttl=10m",
              "clew.apps.reload=true",
              "clew.apps.size-warning=256KB",
              "clew.apps.defaults.csp.connect-domains=https://api.example",
              "clew.apps.defaults.csp.resource-domains=https://cdn.example",
              "clew.apps.defaults.csp.frame-domains=https://frame.example",
              "clew.apps.defaults.csp.base-uri-domains=https://base.example",
              "clew.apps.defaults.permissions=camera,clipboard-write",
              "clew.apps.defaults.domain=app.example",
              "clew.apps.defaults.prefers-border=false")
          .run(context -> {
            ClewProperties.Apps apps = context.getBean(ClewProperties.class).apps();
            assertThat(apps.listing()).isEqualTo(AppListing.FILTERED);
            assertThat(apps.versionedUris()).isTrue();
            assertThat(apps.ttl()).isEqualTo(Duration.ofMinutes(10));
            assertThat(apps.reload()).isTrue();
            assertThat(apps.sizeWarning()).isEqualTo(DataSize.ofKilobytes(256));
            assertThat(apps.defaults())
                .isEqualTo(
                    new ClewProperties.Defaults(
                        new ClewProperties.Csp(
                            List.of("https://api.example"),
                            List.of("https://cdn.example"),
                            List.of("https://frame.example"),
                            List.of("https://base.example")),
                        Set.of(AppPermission.CAMERA, AppPermission.CLIPBOARD_WRITE),
                        "app.example",
                        false));
          });
    }

    @Test
    void a_view_is_keyed_by_its_path_in_brackets() {
      ClewProperties.Apps apps =
          new Binder(
                  new MapConfigurationPropertySource(
                      Map.of(
                          "clew.apps.views.[labyrinth/map].title", "The labyrinth",
                          "clew.apps.views.[labyrinth/map].description", "Its rooms",
                          "clew.apps.views.[labyrinth/map].prefers-border", "true")))
              .bindOrCreate("clew.apps", ClewProperties.Apps.class);

      assertThat(apps.views())
          .containsExactly(
              Map.entry(
                  "labyrinth/map",
                  new ClewProperties.View("The labyrinth", "Its rooms", null, null, null, true)));
    }

    @Test
    void an_unknown_permission_fails_startup_naming_the_property() {
      runner
          .withPropertyValues("clew.apps.defaults.permissions=telepathy")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasStackTraceContaining("clew.apps.defaults.permissions")
                .hasStackTraceContaining("telepathy");
          });
    }
  }

  @Nested
  class Path_validation {

    @Test
    void a_blank_path_fails_startup() {
      runner
          .withPropertyValues("clew.http.path=")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage()).contains(HTTP_PATH);
          });
    }

    @Test
    void a_path_without_a_leading_slash_fails_startup() {
      runner
          .withPropertyValues("clew.http.path=mcp")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains(HTTP_PATH)
                .contains("/");
          });
    }
  }

  @Nested
  class Encryption_text {

    @Test
    void the_text_shows_no_key() {
      String active = "ACTIVE-KEY-TEXT-0123456789abcdefghijklmnopq=";
      String previous = "PREVIOUS-KEY-TEXT-0123456789abcdefghijklm=";
      ClewProperties.Encryption encryption =
          new ClewProperties.Encryption(active, List.of(previous));

      assertThat(encryption.toString())
          .contains("activeKey=set")
          .contains("previousKeys=1")
          .doesNotContain(active)
          .doesNotContain(previous);
      assertThat(
              new ClewProperties(
                      null, null, encryption, null, null, null, null, null, null, null, null)
                  .toString())
          .doesNotContain(active)
          .doesNotContain(previous);
    }

    @Test
    void an_unset_key_reads_unset() {
      runner.run(context ->
          assertThat(context.getBean(ClewProperties.class).encryption().toString())
              .contains("activeKey=unset")
              .contains("previousKeys=0"));
    }
  }

  @Nested
  class Journal_caps {

    @Test
    void a_journal_cap_over_two_gib_names_its_property() {
      runner
          .withPropertyValues("clew.tasks.max-journal-size=3GB")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessageContaining("clew.tasks.max-journal-size")
                  .hasMessageContaining("at most 2147483647 bytes"));
      runner
          .withPropertyValues("clew.replay.max-journal-size=3GB")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessageContaining("clew.replay.max-journal-size"));
    }

    @Test
    void a_journal_cap_that_is_not_positive_names_its_property() {
      DataSize zero = DataSize.ofBytes(0);

      assertThatThrownBy(() -> ClewProperties.intBytes(zero, "clew.tasks.max-journal-size"))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("clew.tasks.max-journal-size")
          .hasMessageContaining("must be positive");
    }

    @Test
    void the_largest_int_size_fits() {
      DataSize largest = DataSize.ofBytes(Integer.MAX_VALUE);

      assertThat(ClewProperties.intBytes(largest, "p")).isEqualTo(Integer.MAX_VALUE);
    }
  }

  @Nested
  class Records_built_directly {

    @Test
    void an_http_path_that_is_absent_is_refused() {
      List<String> origins = List.of();
      DataSize limit = DataSize.ofMegabytes(4);
      Duration timeout = Duration.ofMinutes(5);

      assertThatThrownBy(() -> new ClewProperties.Http(null, origins, limit, timeout))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(HTTP_PATH);
    }

    @Test
    void a_negative_skills_ttl_is_refused() {
      List<String> locations = List.of("classpath*:skills/");
      Duration negative = Duration.ofSeconds(-1);

      assertThatThrownBy(() -> new ClewProperties.Skills(locations, negative))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.skills.ttl is PT-1S; set it to 0 or more");
    }

    @Test
    void a_zero_skills_ttl_is_allowed() {
      ClewProperties.Skills skills =
          new ClewProperties.Skills(List.of("classpath*:skills/"), Duration.ZERO);

      assertThat(skills.ttl()).isZero();
    }

    @Test
    void a_blank_key_and_no_previous_keys_read_as_unset_and_none() {
      ClewProperties.Encryption encryption = new ClewProperties.Encryption(" ", null);

      assertThat(encryption.toString()).contains("activeKey=unset").contains("previousKeys=0");
    }
  }
}
