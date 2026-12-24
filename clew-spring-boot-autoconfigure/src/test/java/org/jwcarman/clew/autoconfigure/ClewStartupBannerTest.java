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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.observation.ObservationRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptTemplate;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.events.ClewEventsAutoConfiguration;
import org.jwcarman.clew.autoconfigure.events.ClewJdbcEventStoreAutoConfiguration;
import org.jwcarman.clew.autoconfigure.events.ClewRedisEventStoreAutoConfiguration;
import org.jwcarman.clew.autoconfigure.events.app.IncidentOpened;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.ClewOAuth2AutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.ClewJdbcTaskStoreAutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.DurableStoreClasses;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.stdio.StdioSettings;
import org.jwcarman.clew.stdio.StdioTransport;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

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

  /** An event store of the application's own; nothing publishes or polls in these tests. */
  static class OwnEventStore implements EventStore {
    @Override
    public void append(List<NewEvent> events) {
      throw new UnsupportedOperationException();
    }

    @Override
    public String head(String name) {
      throw new UnsupportedOperationException();
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      throw new UnsupportedOperationException();
    }
  }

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

  /** A method view, {@code ui://labyrinth/map}, and a convention view, {@code ui://weather}. */
  @ClewApp("ui://labyrinth/map")
  public static class Views {
    @ClewTool(description = "Map")
    public String map() {
      return "";
    }

    @ClewTool(description = "Forecast")
    @ClewApp("ui://weather")
    public String forecast() {
      return "";
    }

    @ClewResource(uri = "ui://labyrinth/map", name = "map-view", description = "Map view")
    public String mapView() {
      return "<!doctype html>";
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

  /** A prompt template engine of the application's own, which renders the text as it is. */
  public static class VerbatimTemplates implements ClewPromptTemplates {
    @Override
    public ClewPromptTemplate compile(String text) {
      return values -> text;
    }

    @Override
    public ClewPromptTemplate load(String path) {
      return values -> path;
    }
  }

  /** The application's own resolver: everyone is the same caller. */
  public static class FixedCallerResolver implements ClewIdentityResolver {
    @Override
    public ClewIdentity resolve(HttpServletRequest request) {
      return new ClewIdentity(null, "fixed", ClewClaims.NONE);
    }
  }

  /** The application's decoder, which trusts a key no test token is signed with. */
  @Configuration(proxyBeanMethods = false)
  static class Decoder {
    @Bean
    JwtDecoder jwtDecoder() throws NoSuchAlgorithmException {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return NimbusJwtDecoder.withPublicKey((RSAPublicKey) generator.generateKeyPair().getPublic())
          .build();
    }
  }

  /**
   * The stdio transport's bean under its own name, as {@code ClewStdioAutoConfiguration} defines
   * it, on streams of its own: the auto-configuration would capture the real standard output.
   */
  @Configuration(proxyBeanMethods = false)
  static class Stdio {
    @Bean(name = ClewEngineAutoConfiguration.STDIO_TRANSPORT_BEAN, destroyMethod = "close")
    StdioTransport clewStdioTransport(ClewEngine engine) {
      return new StdioTransport(
          engine,
          JsonRpcCodec.wireMapper(),
          new ByteArrayInputStream(new byte[0]),
          new ByteArrayOutputStream(),
          new StdioSettings(1024, Duration.ofSeconds(1)));
    }
  }

  private static final String ISSUER = "https://issuer.example.com/realms/clew";
  private static final String RESOURCE = "https://mcp.example.com/mcp";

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

  private WebApplicationContextRunner secured() {
    return web.withConfiguration(
        AutoConfigurations.of(
            ServletWebSecurityAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class));
  }

  private WebApplicationContextRunner oauth2() {
    return secured()
        .withConfiguration(AutoConfigurations.of(ClewOAuth2AutoConfiguration.class))
        .withUserConfiguration(Decoder.class)
        .withPropertyValues(
            "clew.oauth2.resource=" + RESOURCE, "clew.oauth2.authorization-servers=" + ISSUER);
  }

  private static ObservationRegistry registryWithHandler() {
    ObservationRegistry registry = ObservationRegistry.create();
    registry.observationConfig().observationHandler(context -> true);
    return registry;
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

              clew %s · MCP 2026-07-28 · engine only
                tools       3  get-weather, search, convert
                prompts     1  greeting
                resources   1  app-config
                templates   1  file
                completions 2  greeting:name, files://{+path}:path
                encryption  ephemeral key
                observation off\
              """
                  .formatted(ClewStartupBanner.CLEW_VERSION));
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
          .contains("\n  completions 0\n  tasks       2  export, import_\n  task store ");
    }

    @Test
    void the_banner_lists_the_views_by_path() {
      String banner = only(bannerLogs(engine.withBean(Views.class)));

      assertThat(banner)
          .contains(
              "\n  templates   0\n  apps        2  labyrinth/map, weather\n  completions 0\n");
    }

    @Test
    void skills_row_names_the_skill_paths() {
      String banner =
          only(
              bannerLogs(
                  engine.withPropertyValues(
                      "clew.skills.locations=classpath*:skill-fixtures/nested/")));

      assertThat(banner)
          .contains(
              """

                templates   0
                skills      2  labyrinth-guide, labyrinth-guide/expedition-planning
                completions 0
              """);
    }

    @Test
    void the_skills_row_follows_the_apps_row() {
      String banner =
          only(
              bannerLogs(
                  engine
                      .withBean(Views.class)
                      .withPropertyValues(
                          "clew.skills.locations=classpath*:skill-fixtures/nested/")));

      assertThat(banner)
          .contains(
              """

                apps        2  labyrinth/map, weather
                skills      2  labyrinth-guide, labyrinth-guide/expedition-planning
                completions 0
              """);
    }

    @Test
    void banner_shows_events_row_and_warnings() {
      ApplicationContextRunner events =
          engine
              .withConfiguration(AutoConfigurations.of(ClewEventsAutoConfiguration.class))
              .withPropertyValues("clew.events.enabled=true");
      ApplicationContextRunner serving =
          events.withInitializer(context ->
              AutoConfigurationPackages.register(
                  (BeanDefinitionRegistry) context, IncidentOpened.class.getPackageName()));

      assertThat(only(bannerLogs(serving)))
          .contains(
              "\n  events      2 events · in-memory (per node) store · poll and push · beta (ext-events 537c03d)\n");
      assertThat(only(bannerLogs(serving.withBean("own", EventStore.class, OwnEventStore::new))))
          .contains("2 events · OwnEventStore store · poll and push · beta");
      assertThat(
              only(
                  bannerLogs(
                      serving
                          .withConfiguration(
                              AutoConfigurations.of(
                                  DataSourceAutoConfiguration.class,
                                  DataSourceTransactionManagerAutoConfiguration.class,
                                  DataSourceInitializationAutoConfiguration.class,
                                  ClewJdbcEventStoreAutoConfiguration.class))
                          .withPropertyValues(
                              "clew.events.store=jdbc",
                              "spring.sql.init.schema-locations="
                                  + "classpath:org/jwcarman/clew/event/jdbc/schema-h2.sql"))))
          .contains(
              "\n  events      2 events · JdbcEventStore store · poll and push · beta (ext-events 537c03d)\n");
      assertThat(
              only(
                  bannerLogs(
                      serving
                          .withConfiguration(
                              AutoConfigurations.of(
                                  DataRedisAutoConfiguration.class,
                                  ClewRedisEventStoreAutoConfiguration.class))
                          .withPropertyValues("clew.events.store=redis"))))
          .contains(
              "\n  events      2 events · RedisEventStore store · poll and push · beta (ext-events 537c03d)\n");
      assertThat(only(bannerLogs(serving.withPropertyValues("clew.events.push.enabled=false"))))
          .contains("(per node) store · poll · beta");
      assertThat(only(bannerLogs(events))).doesNotContain("events");
    }

    @Test
    void no_apps_row_for_skills_alone() {
      String banner =
          only(
              bannerLogs(
                  engine.withPropertyValues(
                      "clew.skills.locations=classpath*:skill-fixtures/nested/")));

      assertThat(banner).doesNotContain("apps");
    }

    @ParameterizedTest
    @ValueSource(strings = {"skills", "apps", "events", "tasks"})
    void has_no_row_for_what_a_plain_tool_server_lacks(String row) {
      String banner = only(bannerLogs(engine.withBean(Weather.class)));

      assertThat(banner).doesNotContain(row);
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

      assertThat(banner).contains("\n  encryption  ephemeral key");
    }

    @Test
    void counts_configured_keys_and_never_shows_one_or_its_id() {
      String active = key(7);
      String previous = key(9);

      String banner =
          only(
              bannerLogs(
                  engine.withPropertyValues(
                      "clew.encryption.active-key=" + active,
                      "clew.encryption.previous-keys=" + previous)));

      assertThat(banner)
          .contains("\n  encryption  2 keys configured")
          .doesNotContain(active)
          .doesNotContain(previous)
          .doesNotContain("ephemeral");
    }

    @Test
    void counts_one_configured_key() {
      String banner =
          only(bannerLogs(engine.withPropertyValues("clew.encryption.active-key=" + key(7))));

      assertThat(banner).contains("\n  encryption  1 key configured");
    }

    @Test
    void counts_the_applications_own_keys() {
      EncryptionKeys own = EncryptionKeys.of(key(7), List.of(key(9)));

      String banner = only(bannerLogs(engine.withBean(EncryptionKeys.class, () -> own)));

      assertThat(banner).contains("\n  encryption  2 keys configured");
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
  class Task_store {

    @Test
    void marks_the_in_memory_default_as_not_durable() {
      String banner = only(bannerLogs(engine.withBean(Jobs.class)));

      assertThat(banner)
          .contains(
              """

                tasks       2  export, import_
                task store  InMemoryTaskStore (not durable)
                encryption \
              """);
    }

    @Test
    void names_a_durable_store_without_the_mark() {
      String banner =
          only(
              bannerLogs(
                  engine
                      .withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC))
                      .withConfiguration(
                          AutoConfigurations.of(
                              DataSourceAutoConfiguration.class,
                              DataSourceInitializationAutoConfiguration.class,
                              ClewJdbcTaskStoreAutoConfiguration.class))
                      .withPropertyValues(
                          "clew.tasks.store=jdbc",
                          "spring.sql.init.schema-locations="
                              + "classpath:org/jwcarman/clew/task/jdbc/schema-h2.sql")
                      .withBean(Jobs.class)));

      assertThat(banner).contains("\n  task store  JdbcTaskStore\n");
    }

    @Test
    void is_absent_without_task_tools() {
      String banner = only(bannerLogs(engine.withBean(Weather.class)));

      assertThat(banner).doesNotContain("task store");
    }
  }

  @Nested
  class Identity {

    @Test
    void is_anonymous_over_http_without_spring_security() {
      String banner = only(webBannerLogs(web));

      assertThat(banner).contains("\n  identity    anonymous (no Spring Security)\n");
    }

    @Test
    void is_the_spring_security_principal_with_a_security_filter_chain() {
      String banner = only(webBannerLogs(secured()));

      assertThat(banner).contains("\n  identity    Spring Security principal\n");
    }

    @Test
    void is_the_oauth2_resource_server_with_clew_oauth2_and_never_shows_its_urls() {
      String banner = only(webBannerLogs(oauth2()));

      assertThat(banner)
          .contains("\n  identity    OAuth2 resource server (JWT)\n")
          .doesNotContain(ISSUER)
          .doesNotContain(RESOURCE)
          .doesNotContain("example.com");
    }

    @Test
    void names_the_applications_own_resolver() {
      String banner = only(webBannerLogs(oauth2().withBean("callers", FixedCallerResolver.class)));

      assertThat(banner).contains("\n  identity    FixedCallerResolver (replaced)\n");
    }

    @Test
    void names_the_interface_for_a_lambda_resolver() {
      ClewIdentityResolver anyone = request -> ClewIdentity.ANONYMOUS;

      String banner =
          only(webBannerLogs(web.withBean("callers", ClewIdentityResolver.class, () -> anyone)));

      assertThat(banner).contains("\n  identity    ClewIdentityResolver (replaced)\n");
    }

    @Test
    void is_absent_without_the_http_transport() {
      String banner = only(bannerLogs(engine));

      assertThat(banner).doesNotContain("identity");
    }

    @Test
    void is_absent_over_stdio() {
      String banner = only(bannerLogs(engine.withUserConfiguration(Stdio.class)));

      assertThat(banner).contains("· stdio\n").doesNotContain("identity");
    }
  }

  @Nested
  class Observation {

    @Test
    void is_off_without_a_registry() {
      String banner = only(bannerLogs(engine));

      assertThat(banner).endsWith("\n  observation off");
    }

    @Test
    void is_off_with_a_registry_that_has_no_handler() {
      String banner =
          only(bannerLogs(engine.withBean(ObservationRegistry.class, ObservationRegistry::create)));

      assertThat(banner).endsWith("\n  observation off");
    }

    @Test
    void is_on_with_a_registry_that_has_a_handler() {
      String banner =
          only(
              bannerLogs(
                  engine.withBean(
                      ObservationRegistry.class, ClewStartupBannerTest::registryWithHandler)));

      assertThat(banner).endsWith("\n  observation on");
    }
  }

  @Nested
  class Replaced_beans {

    @Test
    void have_no_rows_while_clews_own_are_in_use() {
      String banner = only(bannerLogs(everything()));

      assertThat(banner)
          .doesNotContain("replaced")
          .doesNotContain("prompt engine")
          .doesNotContain("tool registry")
          .doesNotContain("translators")
          .doesNotContain("converter");
    }

    @Test
    void name_the_applications_prompt_engine() {
      String banner = only(bannerLogs(engine.withBean("templates", VerbatimTemplates.class)));

      assertThat(banner).endsWith("\n  prompt engine VerbatimTemplates (replaced)");
    }

    @Test
    void name_each_replaced_piece_and_widen_the_labels_to_fit() {
      StringConverter strings =
          new StringConverter() {
            @Override
            public boolean canConvert(Type target) {
              return false;
            }

            @Override
            public Object convert(String value, Type target) {
              return value;
            }
          };

      String banner =
          only(
              bannerLogs(
                  engine
                      .withBean(Weather.class)
                      .withBean("tools", ToolRegistry.class, ToolRegistry::new)
                      .withBean(
                          "translators",
                          ExceptionTranslators.class,
                          () -> new ExceptionTranslators(List.of()))
                      .withBean("strings", StringConverter.class, () -> strings)));

      assertThat(banner)
          .isEqualTo(
              """

              clew %s · MCP 2026-07-28 · engine only
                tools         1  get-weather
                prompts       0
                resources     0
                templates     0
                completions   0
                encryption    ephemeral key
                observation   off
                tool registry ToolRegistry (replaced)
                translators   ExceptionTranslators (replaced)
                converter     StringConverter (replaced)\
              """
                  .formatted(ClewStartupBanner.CLEW_VERSION));
    }
  }

  @Nested
  class Whole_banner {

    @Test
    void over_http_with_tasks_in_memory() {
      String banner = only(webBannerLogs(web.withBean(Jobs.class)));

      assertThat(banner)
          .isEqualTo(
              """

              clew %s · MCP 2026-07-28 · Streamable HTTP at /mcp
                tools       3  export, import_, ping
                prompts     0
                resources   0
                templates   0
                completions 0
                tasks       2  export, import_
                task store  InMemoryTaskStore (not durable)
                encryption  ephemeral key
                identity    anonymous (no Spring Security)
                observation off\
              """
                  .formatted(ClewStartupBanner.CLEW_VERSION));
    }

    @Test
    void over_http_with_jdbc_tasks_and_oauth2() {
      String banner =
          only(
              webBannerLogs(
                  oauth2()
                      .withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC))
                      .withConfiguration(
                          AutoConfigurations.of(
                              DataSourceAutoConfiguration.class,
                              DataSourceInitializationAutoConfiguration.class,
                              ClewJdbcTaskStoreAutoConfiguration.class))
                      .withPropertyValues(
                          "clew.tasks.store=jdbc",
                          "spring.sql.init.schema-locations="
                              + "classpath:org/jwcarman/clew/task/jdbc/schema-h2.sql",
                          "clew.encryption.active-key=" + key(7))
                      .withBean(
                          ObservationRegistry.class, ClewStartupBannerTest::registryWithHandler)
                      .withBean(Jobs.class)));

      assertThat(banner)
          .isEqualTo(
              """

              clew %s · MCP 2026-07-28 · Streamable HTTP at /mcp
                tools       3  export, import_, ping
                prompts     0
                resources   0
                templates   0
                completions 0
                tasks       2  export, import_
                task store  JdbcTaskStore
                encryption  1 key configured
                identity    OAuth2 resource server (JWT)
                observation on\
              """
                  .formatted(ClewStartupBanner.CLEW_VERSION));
    }

    @Test
    void over_stdio() {
      String banner =
          only(bannerLogs(engine.withUserConfiguration(Stdio.class).withBean(Weather.class)));

      assertThat(banner)
          .isEqualTo(
              """

              clew %s · MCP 2026-07-28 · stdio
                tools       1  get-weather
                prompts     0
                resources   0
                templates   0
                completions 0
                encryption  ephemeral key
                observation off\
              """
                  .formatted(ClewStartupBanner.CLEW_VERSION));
    }
  }

  @Nested
  class Version {

    @Test
    void is_the_build_version_from_clews_own_build_info() {
      assertThat(ClewStartupBanner.class.getResource(ClewStartupBanner.BUILD_INFO)).isNotNull();
      assertThat(ClewStartupBanner.CLEW_VERSION).matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?");
    }

    @Test
    void is_the_build_version_of_a_build_info_file(@TempDir Path dir) throws IOException {
      Path file = Files.writeString(dir.resolve("build-info.properties"), "build.version=9.8.7\n");

      assertThat(ClewStartupBanner.version(file.toUri().toURL())).isEqualTo("9.8.7");
    }

    @Test
    void is_dev_without_a_build_info_file() {
      assertThat(ClewStartupBanner.version(null)).isEqualTo("dev");
    }

    @Test
    void is_dev_when_the_build_info_has_no_version(@TempDir Path dir) throws IOException {
      Path file = Files.writeString(dir.resolve("build-info.properties"), "build.name=x\n");

      assertThat(ClewStartupBanner.version(file.toUri().toURL())).isEqualTo("dev");
    }

    @Test
    void a_build_info_that_cannot_be_read_fails(@TempDir Path dir) throws IOException {
      URL missing = dir.resolve("absent.properties").toUri().toURL();

      assertThatThrownBy(() -> ClewStartupBanner.version(missing))
          .isInstanceOf(UncheckedIOException.class);
    }
  }
}
