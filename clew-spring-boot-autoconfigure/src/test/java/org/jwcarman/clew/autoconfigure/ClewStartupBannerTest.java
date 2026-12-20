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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewCompletion;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewStartupBannerTest {

  private final ApplicationContextRunner engine =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private final WebApplicationContextRunner web =
      ClewTestRunners.webApplicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewHttpAutoConfiguration.class));

  /** The first tool, declared in its own bean so registration order is the bean order. */
  public static class Weather {
    @ClewTool(name = "get-weather", description = "Weather")
    public String weather(@Schema(description = "The city") String city) {
      return city;
    }
  }

  /** The second tool. */
  public static class Search {
    @ClewTool(description = "Search")
    public String search(@Schema(description = "The query") String query) {
      return query;
    }
  }

  /** The third tool. */
  public static class Convert {
    @ClewTool(description = "Convert")
    public String convert(@Schema(description = "The value") String value) {
      return value;
    }
  }

  /** A prompt, a resource, a template and the completion of the prompt's argument. */
  public static class Others {
    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return name;
    }

    @ClewResource(uri = "config://app", name = "app-config", description = "Config")
    public String config() {
      return "{}";
    }

    @ClewResourceTemplate(uriTemplate = "files://{+path}", description = "File")
    public String file(@Schema(description = "The path") String path) {
      return path;
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name) {
      return List.of(name);
    }

    @ClewCompletion(resourceTemplate = "files://{+path}", argument = "path")
    public List<String> paths(String path) {
      return List.of(path);
    }
  }

  /** Eleven tools, one more than a banner lists by name. */
  public static class Eleven {
    @ClewTool(description = "T01")
    public String t01() {
      return "";
    }

    @ClewTool(description = "T02")
    public String t02() {
      return "";
    }

    @ClewTool(description = "T03")
    public String t03() {
      return "";
    }

    @ClewTool(description = "T04")
    public String t04() {
      return "";
    }

    @ClewTool(description = "T05")
    public String t05() {
      return "";
    }

    @ClewTool(description = "T06")
    public String t06() {
      return "";
    }

    @ClewTool(description = "T07")
    public String t07() {
      return "";
    }

    @ClewTool(description = "T08")
    public String t08() {
      return "";
    }

    @ClewTool(description = "T09")
    public String t09() {
      return "";
    }

    @ClewTool(description = "T10")
    public String t10() {
      return "";
    }

    @ClewTool(description = "T11")
    public String t11() {
      return "";
    }
  }

  /** Two task tools and a plain one. */
  public static class Jobs {
    @ClewTool(description = "Export")
    @ClewTask
    public String export() {
      return "";
    }

    @ClewTool(description = "Import_")
    @ClewTask
    public String import_() {
      return "";
    }

    @ClewTool(description = "Ping")
    public String ping() {
      return "";
    }
  }

  private static String key(int seed) {
    byte[] bytes = new byte[32];
    Arrays.fill(bytes, (byte) seed);
    return Base64.getEncoder().encodeToString(bytes);
  }

  /**
   * Starts {@code runner}, then publishes the {@code ApplicationStartedEvent} that a context runner
   * does not publish itself, and returns what the banner logged.
   */
  private static List<ILoggingEvent> bannerLogs(ApplicationContextRunner runner) {
    return capture(() ->
        runner.run(context -> {
          assertThat(context).hasNotFailed();
          started(context.getSourceApplicationContext());
        }));
  }

  private static List<ILoggingEvent> webBannerLogs(WebApplicationContextRunner runner) {
    return capture(() ->
        runner.run(context -> {
          assertThat(context).hasNotFailed();
          started(context.getSourceApplicationContext());
        }));
  }

  private static void started(ConfigurableApplicationContext context) {
    context.publishEvent(
        new ApplicationStartedEvent(
            new SpringApplication(), new String[0], context, Duration.ZERO));
  }

  private static List<ILoggingEvent> capture(Runnable run) {
    return LogCapture.capture(ClewStartupBanner.class, Level.INFO, run);
  }

  private static String only(List<ILoggingEvent> events) {
    assertThat(events).hasSize(1);
    assertThat(events.getFirst().getLevel()).isEqualTo(Level.INFO);
    return events.getFirst().getFormattedMessage();
  }

  private ApplicationContextRunner everything() {
    return engine
        .withBean(Weather.class)
        .withBean(Search.class)
        .withBean(Convert.class)
        .withBean(Others.class);
  }

  @Nested
  class Content {

    @Test
    void is_one_plain_info_summary_in_registration_order() {
      String banner = only(bannerLogs(everything()));

      assertThat(banner)
          .isEqualTo(
              """

              clew dev · MCP 2026-07-28 · engine only
                tools       3  get-weather, search, convert
                prompts     1  greeting
                resources   1  app-config
                templates   1  file
                completions 2  greeting:name, files://{+path}:path
                replay      ephemeral key\
              """);
    }

    @Test
    void shows_a_zero_count_without_names_for_a_primitive_with_no_entry() {
      String banner = only(bannerLogs(engine.withBean(Weather.class)));

      assertThat(banner)
          .contains("\n  tools       1  get-weather\n")
          .contains("\n  prompts     0\n")
          .contains("\n  resources   0\n")
          .contains("\n  templates   0\n")
          .contains("\n  completions 0\n");
    }

    @Test
    void the_banner_lists_task_tools() {
      String banner = only(bannerLogs(engine.withBean(Jobs.class)));

      assertThat(banner)
          .contains("\n  tools       3  export, import_, ping\n")
          .contains("\n  completions 0\n  tasks       2  export, import_\n  replay ");
    }

    @Test
    void has_no_tasks_row_without_task_tools() {
      String banner = only(bannerLogs(engine.withBean(Weather.class)));

      assertThat(banner).doesNotContain("tasks");
    }

    @Test
    void lists_ten_names_but_only_the_count_above_ten() {
      String banner = only(bannerLogs(engine.withBean(Eleven.class)));

      assertThat(banner)
          .contains("\n  tools       11\n  prompts      0\n")
          .doesNotContain("t01")
          .doesNotContain("…");
    }

    @Test
    void reports_an_ephemeral_key_when_none_is_configured() {
      String banner = only(bannerLogs(engine));

      assertThat(banner).contains("\n  replay      ephemeral key");
    }

    @Test
    void counts_configured_keys_and_never_shows_one_or_its_id() {
      String active = key(7);
      String previous = key(9);

      String banner =
          only(
              bannerLogs(
                  engine.withPropertyValues(
                      "clew.replay.active-key=" + active,
                      "clew.replay.previous-keys=" + previous)));

      assertThat(banner)
          .contains("\n  replay      2 keys configured")
          .doesNotContain(active)
          .doesNotContain(previous)
          .doesNotContain("ephemeral");
    }

    @Test
    void counts_one_configured_key() {
      String banner =
          only(bannerLogs(engine.withPropertyValues("clew.replay.active-key=" + key(7))));

      assertThat(banner).contains("\n  replay      1 key configured");
    }

    @Test
    void is_not_logged_before_the_application_has_started() {
      List<ILoggingEvent> events = capture(() -> engine.run(context -> {}));

      assertThat(events).isEmpty();
    }

    @Test
    void is_not_logged_when_disabled() {
      List<ILoggingEvent> events =
          bannerLogs(everything().withPropertyValues("clew.banner.enabled=false"));

      assertThat(events).isEmpty();
    }

    @Test
    void is_not_logged_for_a_child_contexts_started_event() {
      List<ILoggingEvent> events =
          capture(() ->
              engine.run(parent -> {
                try (AnnotationConfigApplicationContext child =
                    new AnnotationConfigApplicationContext()) {
                  child.setParent(parent.getSourceApplicationContext());
                  child.refresh();
                  started(child);
                }
              }));

      assertThat(events).isEmpty();
    }

    @Test
    void is_logged_for_its_own_contexts_started_event_even_with_a_child() {
      List<ILoggingEvent> events =
          capture(() ->
              engine.run(parent -> {
                try (AnnotationConfigApplicationContext child =
                    new AnnotationConfigApplicationContext()) {
                  child.setParent(parent.getSourceApplicationContext());
                  child.refresh();
                  started(child);
                }
                started(parent.getSourceApplicationContext());
              }));

      assertThat(events).hasSize(1);
    }

    @Test
    void is_logged_when_enabled_explicitly() {
      List<ILoggingEvent> events =
          bannerLogs(everything().withPropertyValues("clew.banner.enabled=true"));

      assertThat(events).hasSize(1);
    }
  }

  @Nested
  class Transport {

    @Test
    void is_engine_only_without_the_http_transport() {
      String banner = only(bannerLogs(engine));

      assertThat(banner).contains("MCP 2026-07-28 · engine only");
    }

    @Test
    void names_the_http_transport_and_its_endpoint_path() {
      String banner = only(webBannerLogs(web));

      assertThat(banner)
          .contains("MCP 2026-07-28 · Streamable HTTP at /mcp")
          .doesNotContain("engine only");
    }

    @Test
    void follows_a_configured_path() {
      String banner = only(webBannerLogs(web.withPropertyValues("clew.http.path=/rpc")));

      assertThat(banner).contains("MCP 2026-07-28 · Streamable HTTP at /rpc");
    }
  }

  @Nested
  class Version {

    @Test
    void is_dev_when_the_jar_has_no_implementation_version() {
      assertThat(ClewStartupBanner.version(null)).isEqualTo("dev");
    }

    @Test
    void is_the_implementation_version_of_the_jar() {
      assertThat(ClewStartupBanner.version("1.2.3")).isEqualTo("1.2.3");
    }
  }
}
