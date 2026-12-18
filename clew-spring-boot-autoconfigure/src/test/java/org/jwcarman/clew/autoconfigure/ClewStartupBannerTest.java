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
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.jwcarman.clew.api.ClewTool;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewStartupBannerTest {

  private static final String SEPARATOR = ", ";

  private final ApplicationContextRunner engine =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private final WebApplicationContextRunner web =
      new WebApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewHttpAutoConfiguration.class));

  /** The first tool, declared in its own bean so registration order is the bean order. */
  public static class Weather {
    @ClewTool(name = "get-weather")
    public String weather(String city) {
      return city;
    }
  }

  /** The second tool. */
  public static class Search {
    @ClewTool(name = "search")
    public String search(String query) {
      return query;
    }
  }

  /** The third tool. */
  public static class Convert {
    @ClewTool(name = "convert")
    public String convert(String value) {
      return value;
    }
  }

  /** A prompt, a resource, a template and the completion of the prompt's argument. */
  public static class Others {
    @ClewPrompt(name = "greeting")
    public String greeting(String name) {
      return name;
    }

    @ClewResource(uri = "config://app", name = "app-config")
    public String config() {
      return "{}";
    }

    @ClewResourceTemplate(uriTemplate = "files://{+path}", name = "file")
    public String file(String path) {
      return path;
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name) {
      return List.of(name);
    }
  }

  /** Eleven tools, one more than a banner lists by name. */
  public static class Eleven {
    @ClewTool
    public String t01() {
      return "";
    }

    @ClewTool
    public String t02() {
      return "";
    }

    @ClewTool
    public String t03() {
      return "";
    }

    @ClewTool
    public String t04() {
      return "";
    }

    @ClewTool
    public String t05() {
      return "";
    }

    @ClewTool
    public String t06() {
      return "";
    }

    @ClewTool
    public String t07() {
      return "";
    }

    @ClewTool
    public String t08() {
      return "";
    }

    @ClewTool
    public String t09() {
      return "";
    }

    @ClewTool
    public String t10() {
      return "";
    }

    @ClewTool
    public String t11() {
      return "";
    }
  }

  private static String key(int seed) {
    byte[] bytes = new byte[32];
    Arrays.fill(bytes, (byte) seed);
    return Base64.getEncoder().encodeToString(bytes);
  }

  /**
   * Starts {@code runner}, then publishes the {@code ApplicationReadyEvent} that a context runner
   * does not publish itself, and returns what the banner logged.
   */
  private static List<ILoggingEvent> bannerLogs(ApplicationContextRunner runner) {
    return capture(() ->
        runner.run(context -> {
          assertThat(context).hasNotFailed();
          ready(context.getSourceApplicationContext());
        }));
  }

  private static List<ILoggingEvent> webBannerLogs(WebApplicationContextRunner runner) {
    return capture(() ->
        runner.run(context -> {
          assertThat(context).hasNotFailed();
          ready(context.getSourceApplicationContext());
        }));
  }

  private static void ready(ConfigurableApplicationContext context) {
    context.publishEvent(
        new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));
  }

  private static List<ILoggingEvent> capture(Runnable run) {
    Logger banner = (Logger) LoggerFactory.getLogger(ClewStartupBanner.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    Level level = banner.getLevel();
    boolean additive = banner.isAdditive();
    banner.setLevel(Level.INFO);
    banner.setAdditive(false);
    logs.start();
    banner.addAppender(logs);
    try {
      run.run();
    } finally {
      banner.detachAppender(logs);
      banner.setAdditive(additive);
      banner.setLevel(level);
    }
    return logs.list;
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
    void is_one_info_event_with_an_ascii_block_and_the_versions() {
      String banner = only(bannerLogs(everything()));

      assertThat(banner).contains("\\___|_|\\___| \\_/\\_/");
      assertThat(banner).contains("clew dev").contains("MCP 2026-07-28");
      assertThat(banner).matches(text -> text.chars().allMatch(c -> c < 128));
    }

    @Test
    void counts_every_primitive_and_names_each_in_registration_order() {
      String banner = only(bannerLogs(everything()));

      assertThat(banner)
          .contains("tools 3 (get-weather" + SEPARATOR + "search" + SEPARATOR + "convert)")
          .contains("prompts 1 (greeting)")
          .contains("resources 1 (app-config)")
          .contains("resource templates 1 (file)")
          .contains("completions 1 (greeting.name)");
    }

    @Test
    void shows_a_zero_count_for_a_primitive_with_no_entry() {
      String banner = only(bannerLogs(engine.withBean(Weather.class)));

      assertThat(banner)
          .contains("tools 1 (get-weather)")
          .contains("prompts 0")
          .contains("resources 0")
          .contains("resource templates 0")
          .contains("completions 0")
          .doesNotContain("prompts 0 (")
          .doesNotContain("completions 0 (");
    }

    @Test
    void lists_ten_names_but_only_the_count_above_ten() {
      String banner = only(bannerLogs(engine.withBean(Eleven.class)));

      assertThat(banner).contains("tools 11").doesNotContain("t01").doesNotContain("tools 11 (");
    }

    @Test
    void reports_an_ephemeral_key_when_none_is_configured() {
      String banner = only(bannerLogs(engine));

      assertThat(banner).contains("replay ephemeral key");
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
          .contains("replay 2 keys configured")
          .doesNotContain(active)
          .doesNotContain(previous)
          .doesNotContain("ephemeral");
    }

    @Test
    void counts_one_configured_key() {
      String banner =
          only(bannerLogs(engine.withPropertyValues("clew.replay.active-key=" + key(7))));

      assertThat(banner).contains("replay 1 key configured");
    }

    @Test
    void is_not_logged_before_the_application_is_ready() {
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

      assertThat(banner).contains("transport engine only");
    }

    @Test
    void names_the_http_transport_and_its_endpoint_path() {
      String banner = only(webBannerLogs(web));

      assertThat(banner)
          .contains("transport Streamable HTTP at /mcp")
          .doesNotContain("engine only");
    }

    @Test
    void follows_a_configured_path() {
      String banner = only(webBannerLogs(web.withPropertyValues("clew.http.path=/rpc")));

      assertThat(banner).contains("transport Streamable HTTP at /rpc");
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
