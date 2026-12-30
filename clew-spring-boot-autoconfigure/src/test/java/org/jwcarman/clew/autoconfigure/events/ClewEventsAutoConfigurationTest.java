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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.URL;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.events.app.ByTeam;
import org.jwcarman.clew.autoconfigure.events.app.EventsApp;
import org.jwcarman.clew.autoconfigure.events.app.IncidentOpened;
import org.jwcarman.clew.autoconfigure.events.broken.NotARecord;
import org.jwcarman.clew.autoconfigure.events.configured.Configured;
import org.jwcarman.clew.autoconfigure.events.nameless.Nameless;
import org.jwcarman.clew.autoconfigure.events.secured.Guarded;
import org.jwcarman.clew.autoconfigure.events.undescribed.Undescribed;
import org.jwcarman.clew.autoconfigure.observation.ClewMetricsAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.ClewMethodSecurityAutoConfiguration;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.event.CursorBinding;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.jwcarman.clew.engine.event.EventHandlers;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventStreams;
import org.jwcarman.clew.engine.event.EventWatch;
import org.jwcarman.clew.engine.event.EventsExtension;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StreamEnd;
import org.jwcarman.clew.engine.event.StreamListener;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEventsAutoConfigurationTest {

  private static final String ENABLED = "clew.events.enabled=true";
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewEventsAutoConfiguration.class));

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  // ---------------------------------------------------------------- fixtures

  /** A store of the application's own, as a durable one would be. */
  static class OwnStore implements EventStore {
    private final EventStore events = new InMemoryEventStore(Clock.systemUTC(), 10);

    @Override
    public void append(List<NewEvent> added) {
      events.append(added);
    }

    @Override
    public String head(String name) {
      return events.head(name);
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      return events.read(name, after, notBefore, limit);
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      events.trim(name, appendedBefore);
    }
  }

  /** Records the searches of the event package, which only a scan makes. */
  static class ScanRecorder extends ClassLoader {
    private final List<String> packages = new ArrayList<>();

    ScanRecorder() {
      super(ScanRecorder.class.getClassLoader());
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
      if (name.equals(IncidentOpened.class.getPackageName().replace('.', '/') + "/")) {
        packages.add(name);
      }
      return super.getResources(name);
    }
  }

  /** Notes whether the application's last singleton existed when this bean was created. */
  @Lazy
  static class LazyAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    private final boolean afterSingletons;

    LazyAccess(ConfigurableListableBeanFactory beanFactory) {
      this.afterSingletons = beanFactory.containsSingleton("last");
    }

    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Defines a singleton that comes after every bean of clew's. */
  @Configuration(proxyBeanMethods = false)
  @AutoConfigureAfter(ClewEventsAutoConfiguration.class)
  static class Last {
    @Bean
    String last() {
      return "last";
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity
  static class MethodSecurity {}

  static class TeamAccess implements ClewEventAccess<Guarded.ByAccess, ByTeam> {
    @Override
    @PreAuthorize("hasAuthority('team:' + #subscription.team())")
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OnCallAccess implements ClewEventAccess<Guarded.ByRole, Void> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean allows(Void subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OnCallPredicate implements ClewEventPredicate<Guarded.ByPredicate, Void> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean accepts(Guarded.ByPredicate event, Void subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OnCallSource implements ClewEventSource<Guarded.BySource, Void, Long> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public Long head(Void subscription, ClewEventContext ctx) {
      return 1L;
    }

    @Override
    public ClewEventPage<Guarded.BySource, Long> read(
        Long after, Void subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  // ---------------------------------------------------------------- helpers

  private ApplicationContextRunner serving(Class<?> event) {
    return runner.withInitializer(context ->
        AutoConfigurationPackages.register(
            (BeanDefinitionRegistry) context, event.getPackageName()));
  }

  private JsonNode send(ApplicationContext context, String method, String params) {
    return context
        .getBean(MethodRegistry.class)
        .find(method)
        .orElseThrow()
        .handle(
            wire.readTree(params), new RequestContext(null, ALICE, null, null), new NoResponses());
  }

  private JsonNode extensions(ApplicationContext context) {
    return send(context, "server/discover", "{}").path("capabilities").path("extensions");
  }

  private JsonNode poll(ApplicationContext context, String name, String cursor) {
    return poll(context, name, "{}", cursor);
  }

  private JsonNode poll(ApplicationContext context, String name, String arguments, String cursor) {
    return send(
        context,
        "events/poll",
        "{\"name\":\"%s\",\"arguments\":%s,\"cursor\":%s}"
            .formatted(name, arguments, cursor == null ? "null" : '"' + cursor + '"'));
  }

  private String start(ApplicationContext context, String name) {
    return poll(context, name, null).required("cursor").stringValue();
  }

  private static void publish(ApplicationContext context, Object event) {
    EventAppender appender = context.getBean(EventAppender.class);
    appender.append(List.of(appender.toNewEvent(event).orElseThrow()));
  }

  private static EventDeclaration only(ApplicationContext context) {
    return context.getBean(EventCatalog.class).all().iterator().next().declaration();
  }

  private static void assertRefused(AssertableApplicationContext context, String message) {
    assertThat(context).hasFailed();
    assertThat(
            Stream.iterate(context.getStartupFailure(), Objects::nonNull, Throwable::getCause)
                .filter(IllegalStateException.class::isInstance)
                .map(Throwable::getMessage))
        .contains(message);
  }

  private static final class NoResponses implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification notification) {
      // events send none
    }

    @Override
    public void respond(JsonRpcResponse response) {
      // the handler returns its result
    }
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class Off {

    @Test
    void disabled_by_default_registers_nothing() {
      ScanRecorder scans = new ScanRecorder();
      ApplicationContextRunner application = serving(IncidentOpened.class).withClassLoader(scans);

      List<ILoggingEvent> logs =
          LogCapture.capture(
              ClewEventsAutoConfiguration.class,
              Level.DEBUG,
              () ->
                  application.run(context -> {
                    assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(EventStore.class)
                        .doesNotHaveBean(EventCatalog.class)
                        .doesNotHaveBean(EventCursors.class)
                        .doesNotHaveBean(EventAppender.class)
                        .doesNotHaveBean(EventHandlers.class)
                        .doesNotHaveBean(EventWatch.class)
                        .doesNotHaveBean(EventStreams.class);
                    assertThat(context.getBean(MethodRegistry.class).find("events/list")).isEmpty();
                    assertThat(extensions(context).has(EventsExtension.ID)).isFalse();
                  }));
      assertThat(logs).isEmpty();
      assertThat(scans.packages).isEmpty();

      application
          .withPropertyValues(ENABLED)
          .run(context -> assertThat(scans.packages).isNotEmpty());
    }

    @Test
    void a_wrong_declaration_does_not_matter() {
      serving(NotARecord.class)
          .withPropertyValues("clew.events.enabled=false")
          .run(context -> assertThat(context).hasNotFailed());
    }
  }

  @Nested
  class On {

    @Test
    void enabled_registers_methods_and_the_discover_entry() {
      serving(IncidentOpened.class)
          .withPropertyValues(ENABLED)
          .run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(InMemoryEventStore.class);
            assertThat(extensions(context).has(EventsExtension.ID)).isTrue();
            assertThat(
                    asReceived(send(context, "events/list", "{}")).required("events").valueStream())
                .extracting(event -> event.required("name").stringValue())
                .containsExactlyInAnyOrder("incident_opened", "order_shipped");
            assertThat(start(context, "order_shipped")).isNotEmpty();
          });
    }

    @Test
    void enabled_with_no_events_adds_no_discover_entry() {
      runner
          .withPropertyValues(ENABLED)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(extensions(context).has(EventsExtension.ID)).isFalse();
            assertThat(context.getBean(MethodRegistry.class).find("events/poll")).isEmpty();
          });
    }

    @Test
    void an_application_gets_it_through_auto_configuration() {
      // Without a web server the stdio transport would start and read the test runner's input.
      ClewTestRunners.webApplicationContext()
          .withUserConfiguration(EventsApp.class)
          .withPropertyValues(ENABLED)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(extensions(context).has(EventsExtension.ID)).isTrue();
          });
    }

    @Test
    void the_catalog_is_built_only_after_the_singletons() {
      serving(IncidentOpened.class)
          .withPropertyValues(ENABLED)
          .withConfiguration(AutoConfigurations.of(Last.class))
          .withUserConfiguration(LazyAccess.class)
          .run(context -> assertThat(context.getBean(LazyAccess.class).afterSingletons).isTrue());
    }

    @Test
    void each_event_logs_one_debug_line_naming_its_beans() {
      ApplicationContextRunner application =
          serving(IncidentOpened.class).withPropertyValues(ENABLED).withBean(LazyAccess.class);
      String app = IncidentOpened.class.getPackageName();

      assertThat(registrations(application, Level.DEBUG))
          .containsExactlyInAnyOrder(
              "Registered event 'incident_opened' → %s.IncidentOpened (access: %s, predicate: none, source: none)"
                  .formatted(app, LazyAccess.class.getName()),
              "Registered event 'order_shipped' → %s.Orders$OrderShipped (access: none, predicate: none, source: none)"
                  .formatted(app));
      assertThat(registrations(application, Level.INFO)).isEmpty();
    }

    private List<String> registrations(ApplicationContextRunner application, Level level) {
      return LogCapture.capture(
              "org.jwcarman.clew.autoconfigure.ClewHandlerScanner",
              level,
              () -> application.run(context -> assertThat(context).hasNotFailed()))
          .stream()
          .map(ILoggingEvent::getFormattedMessage)
          .filter(message -> message.startsWith("Registered event "))
          .toList();
    }

    @Test
    void a_type_that_is_no_record_fails_startup() {
      serving(NotARecord.class)
          .withPropertyValues(ENABLED)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining(NotARecord.class.getName()));
    }

    @Test
    void a_poll_delivers_an_event_appended_through_the_appender() {
      serving(Guarded.class)
          .withPropertyValues(ENABLED)
          .run(context -> {
            String cursor = start(context, "by_role");
            publish(context, new Guarded.ByRole("i-1"));

            assertThat(poll(context, "by_role", cursor).required("events").valueStream())
                .singleElement()
                .satisfies(
                    event -> assertThat(event.required("data")).hasToString("{\"id\":\"i-1\"}"));
          });
    }
  }

  @Nested
  class Push {

    /** Takes a stream's messages, and says when it is open. */
    private static final class Client implements ResponseSink {
      private final CountDownLatch active = new CountDownLatch(1);
      private final CountDownLatch heard = new CountDownLatch(2);

      @Override
      public void notify(JsonRpcNotification notification) {
        active.countDown();
        heard.countDown();
      }

      @Override
      public void respond(JsonRpcResponse response) {
        // the handler returns its result
      }
    }

    private static final String STREAM = "{\"name\":\"by_role\"}";

    private ApplicationContextRunner pushing(String... properties) {
      return serving(Guarded.class).withPropertyValues(ENABLED).withPropertyValues(properties);
    }

    private JsonNode stream(ApplicationContext context, Client client) {
      return context
          .getBean(MethodRegistry.class)
          .find("events/stream")
          .orElseThrow()
          .handle(
              wire.readTree(STREAM),
              new RequestContext(null, ALICE, null, null)
                  .withRequestId(JsonNodeFactory.instance.numberNode(7)),
              client);
    }

    private Stream<JsonNode> delivery(ApplicationContext context) {
      return asReceived(send(context, "events/list", "{}"))
          .required("events")
          .valueStream()
          .map(event -> event.required("delivery"));
    }

    private static void awaitOpen(CountDownLatch latch) throws InterruptedException {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void events_are_pushed_by_default_from_one_watch() {
      pushing()
          .run(context -> {
            assertThat(context)
                .hasNotFailed()
                .hasSingleBean(EventWatch.class)
                .hasSingleBean(EventStreams.class)
                .hasSingleBean(EventStreamsLifecycle.class);
            assertThat(delivery(context))
                .hasSize(4)
                .allSatisfy(modes -> assertThat(modes).hasToString("[\"poll\",\"push\"]"));
          });
    }

    @Test
    void push_off_leaves_streams_unsupported_and_makes_no_watch() {
      pushing("clew.events.push.enabled=false")
          .run(context -> {
            assertThat(context)
                .hasNotFailed()
                .doesNotHaveBean(EventWatch.class)
                .doesNotHaveBean(EventStreams.class)
                .doesNotHaveBean(EventStreamsLifecycle.class);
            assertThat(delivery(context))
                .hasSize(4)
                .allSatisfy(modes -> assertThat(modes).hasToString("[\"poll\"]"));
            Client client = new Client();
            JsonRpcException refusal =
                catchThrowableOfType(JsonRpcException.class, () -> stream(context, client));
            assertThat(refusal.code()).isEqualTo(-32026);
          });
    }

    /** The type is internal, and clew's own bean of it is the only one that is asked for. */
    @Test
    void an_applications_stream_listener_is_left_alone() {
      SimpleMeterRegistry meters = new SimpleMeterRegistry();
      List<String> heard = new CopyOnWriteArrayList<>();
      pushing()
          .withConfiguration(AutoConfigurations.of(ClewMetricsAutoConfiguration.class))
          .withBean(MeterRegistry.class, () -> meters)
          .withBean("applications", StreamListener.class, () -> new Hearing(heard))
          .run(context -> {
            assertThat(context).hasNotFailed();
            try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
              Client client = new Client();
              Future<JsonNode> open = threads.submit(() -> stream(context, client));
              awaitOpen(client.active);
              context.getSourceApplicationContext().stop();
              assertThat(open.get(10, TimeUnit.SECONDS).isObject()).isTrue();
            }
            assertThat(meters.get("clew.event.stream.duration").timer().count()).isEqualTo(1);
            assertThat(heard).isEmpty();
          });
    }

    private record Hearing(List<String> heard) implements StreamListener {
      @Override
      public void opened(String event) {
        heard.add(event);
      }

      @Override
      public void pushed(String event) {
        heard.add(event);
      }

      @Override
      public void ended(String event, StreamEnd end, Duration lasted) {
        heard.add(event);
      }
    }

    @Test
    void a_stop_ends_the_streams_and_a_start_keeps_new_ones_open() {
      pushing()
          .run(context -> {
            try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
              Client before = new Client();
              Future<JsonNode> ended = threads.submit(() -> stream(context, before));
              awaitOpen(before.active);

              context.getSourceApplicationContext().stop();

              assertThat(ended.get(10, TimeUnit.SECONDS).required("resultType").stringValue())
                  .isEqualTo("complete");

              context.getSourceApplicationContext().start();
              Client after = new Client();
              Future<JsonNode> open = threads.submit(() -> stream(context, after));
              awaitOpen(after.active);
              publish(context, new Guarded.ByRole("i-1"));
              awaitOpen(after.heard);
              assertThat(open.isDone()).isFalse();
              context.getSourceApplicationContext().stop();
              assertThat(open.get(10, TimeUnit.SECONDS).isObject()).isTrue();
            }
          });
    }

    @Test
    void the_streams_end_before_the_web_server_waits_for_its_requests() {
      pushing()
          .run(context ->
              assertThat(context.getBean(EventStreamsLifecycle.class).getPhase())
                  .isGreaterThan(new WebServerGracefulShutdownLifecycle(null).getPhase()));
    }

    @Test
    void the_limits_come_from_the_properties() {
      pushing("clew.events.push.max-streams=1")
          .run(context -> {
            try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
              Client first = new Client();
              Future<JsonNode> open = threads.submit(() -> stream(context, first));
              awaitOpen(first.active);

              Client second = new Client();
              JsonRpcException refusal =
                  catchThrowableOfType(JsonRpcException.class, () -> stream(context, second));

              assertThat(refusal.code()).isEqualTo(-32025);
              assertThat(refusal.data()).hasToString("{\"limit\":\"streams\",\"max\":1}");
              context.getSourceApplicationContext().stop();
              assertThat(open.get(10, TimeUnit.SECONDS).isObject()).isTrue();
            }
          });
    }
  }

  @Nested
  class Declarations {

    private ApplicationContextRunner configured(String... properties) {
      return serving(Configured.class)
          .withPropertyValues(ENABLED, "app.title=", "app.retention=2h")
          .withPropertyValues(properties);
    }

    @Test
    void placeholder_retention_resolves() {
      configured("app.title=Set", "app.description=By the environment", "app.poll=PT7S")
          .run(context -> {
            EventDeclaration event = only(context);
            assertThat(event.title()).isEqualTo("Set");
            assertThat(event.description()).isEqualTo("By the environment");
            assertThat(event.retention()).isEqualTo(Duration.ofHours(2));
            assertThat(event.pollInterval()).isEqualTo(Duration.ofSeconds(7));
          });
    }

    @Test
    void an_empty_title_is_none() {
      configured().run(context -> assertThat(only(context).title()).isNull());
    }

    @Test
    void the_global_durations_are_the_defaults() {
      serving(IncidentOpened.class)
          .withPropertyValues(ENABLED, "clew.events.retention=3h", "clew.events.poll-interval=10s")
          .run(context ->
              assertThat(context.getBean(EventCatalog.class).all())
                  .hasSize(2)
                  .allSatisfy(event -> {
                    assertThat(event.declaration().retention()).isEqualTo(Duration.ofHours(3));
                    assertThat(event.declaration().pollInterval())
                        .isEqualTo(Duration.ofSeconds(10));
                  }));
    }

    @ParameterizedTest
    @ValueSource(strings = {"soon", "0s", "-1h"})
    void bad_retention_fails_startup(String retention) {
      configured("app.retention=" + retention)
          .run(context ->
              assertRefused(
                  context,
                  "Event 'configured' (%s): retention '%s' is not a positive duration"
                      .formatted(Configured.class.getName(), retention)));
    }

    @Test
    void a_bad_poll_interval_fails_startup() {
      configured("app.poll=0s")
          .run(context ->
              assertRefused(
                  context,
                  "Event 'configured' (%s): pollInterval '0s' is not a positive duration"
                      .formatted(Configured.class.getName())));
    }

    @Test
    void an_empty_name_fails_startup() {
      serving(Nameless.class)
          .withPropertyValues(ENABLED)
          .run(context ->
              assertRefused(
                  context, "add name = \"…\" to @ClewEvent on " + Nameless.class.getName()));
    }

    @Test
    void a_blank_description_fails_startup() {
      serving(Undescribed.class)
          .withPropertyValues(ENABLED)
          .run(context ->
              assertRefused(
                  context,
                  "add description = \"…\" to @ClewEvent on " + Undescribed.class.getName()));
    }
  }

  @Nested
  class Store {

    @Test
    void memory_can_be_named() {
      runner
          .withPropertyValues(ENABLED, "clew.events.store=Memory")
          .run(context -> assertThat(context).hasSingleBean(InMemoryEventStore.class));
    }

    @Test
    void a_store_whose_module_is_not_configured_fails_startup() {
      runner
          .withPropertyValues(ENABLED, "clew.events.store=JDBC")
          .run(context ->
              assertRefused(
                  context,
                  "clew.events.store is jdbc, but no clew-event-jdbc store is configured; add the"
                      + " org.jwcarman.clew:clew-event-jdbc dependency (its auto-configuration not"
                      + " excluded), or set clew.events.store=memory"));
    }

    @Test
    void a_blank_store_fails_startup() {
      runner
          .withPropertyValues(ENABLED, "clew.events.store=  ")
          .run(context ->
              assertRefused(
                  context,
                  "clew.events.store is blank; set it to memory, redis, jdbc, kafka or nats, or remove"
                      + " it"));
    }

    @Test
    void the_applications_own_store_replaces_it() {
      serving(IncidentOpened.class)
          .withPropertyValues(ENABLED)
          .withBean(OwnStore.class)
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(OwnStore.class));
    }

    private List<ILoggingEvent> warnings(ApplicationContextRunner application) {
      return LogCapture.capture(
          ClewEventsAutoConfiguration.class,
          Level.WARN,
          () -> application.run(context -> assertThat(context).hasNotFailed()));
    }

    @Test
    void a_store_that_outlives_the_encryption_key_is_warned_about() {
      ApplicationContextRunner application =
          serving(IncidentOpened.class).withPropertyValues(ENABLED);

      assertThat(warnings(application.withBean(OwnStore.class)))
          .extracting(ILoggingEvent::getFormattedMessage)
          .containsExactly(
              "Event cursors are sealed with a per-process key: a restart turns every cursor into"
                  + " a gap. Configure an encryption key, usually with clew.encryption.active-key.");
      assertThat(warnings(application)).isEmpty();
      assertThat(
              warnings(
                  application
                      .withBean(OwnStore.class)
                      .withPropertyValues(
                          "clew.encryption.active-key="
                              + "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")))
          .isEmpty();
      assertThat(
              warnings(
                  application
                      .withBean(OwnStore.class)
                      .withBean(EncryptionKeys.class, () -> EncryptionKeys.of(key(1), List.of()))))
          .isEmpty();
    }

    private static String key(int seed) {
      byte[] bytes = new byte[32];
      Arrays.fill(bytes, (byte) seed);
      return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void a_cursor_opens_after_its_key_becomes_a_previous_key() {
      CursorBinding binding = CursorBinding.of("incident.opened", null, ClewIdentity.ANONYMOUS);
      JsonNode position = JsonNodeFactory.instance.numberNode(7);
      List<String> cursors = new ArrayList<>();
      ApplicationContextRunner application =
          serving(IncidentOpened.class).withPropertyValues(ENABLED);

      application
          .withPropertyValues("clew.encryption.active-key=" + key(1))
          .run(context -> cursors.add(context.getBean(EventCursors.class).seal(binding, position)));
      application
          .withPropertyValues(
              "clew.encryption.active-key=" + key(2), "clew.encryption.previous-keys=" + key(1))
          .run(context ->
              assertThat(context.getBean(EventCursors.class).open(binding, cursors.getFirst()))
                  .hasValueSatisfying(opened -> assertThat(opened.intValue()).isEqualTo(7)));
    }
  }

  @Nested
  class With_method_security {

    private final ApplicationContextRunner secured =
        serving(Guarded.class)
            .withPropertyValues(ENABLED)
            .withConfiguration(AutoConfigurations.of(ClewMethodSecurityAutoConfiguration.class))
            .withUserConfiguration(MethodSecurity.class)
            .withBean(TeamAccess.class)
            .withBean(OnCallAccess.class)
            .withBean(OnCallPredicate.class)
            .withBean(OnCallSource.class);

    private static void signIn(String... authorities) {
      SecurityContextHolder.getContext()
          .setAuthentication(
              UsernamePasswordAuthenticationToken.authenticated(
                  "alice", null, AuthorityUtils.createAuthorityList(authorities)));
    }

    private void assertForbidden(
        ApplicationContext context, String name, String arguments, String cursor) {
      JsonRpcException refused =
          catchThrowableOfType(
              JsonRpcException.class, () -> poll(context, name, arguments, cursor));

      assertThat(refused.code()).isEqualTo(-32024);
      assertThat(refused).hasMessage("Forbidden");
    }

    private List<String> listed(ApplicationContext context) {
      return asReceived(send(context, "events/list", "{}"))
          .required("events")
          .valueStream()
          .map(event -> event.required("name").stringValue())
          .toList();
    }

    @Test
    void an_annotated_predicate_fails_startup_without_enable_method_security() {
      serving(Guarded.class)
          .withPropertyValues(ENABLED)
          .withConfiguration(AutoConfigurations.of(ClewMethodSecurityAutoConfiguration.class))
          .withBean(OnCallPredicate.class)
          .run(context ->
              assertRefused(
                  context,
                  ("Handler %s.accepts carries @PreAuthorize, which no Spring Security"
                          + " method-security proxy applies to it, so the check would be skipped."
                          + " Annotate a @Configuration class with @EnableMethodSecurity"
                          + " (prePostEnabled must stay true), in its default proxy mode (not"
                          + " AdviceMode.ASPECTJ).")
                      .formatted(OnCallPredicate.class.getName())));
    }

    @Test
    void a_denial_by_each_kind_of_bean_is_forbidden() {
      secured.run(context -> {
        signIn("ROLE_USER");
        String cursor = start(context, "by_predicate");
        publish(context, new Guarded.ByPredicate("i-1"));

        assertForbidden(context, "by_access", "{\"team\":\"payments\"}", null);
        assertForbidden(context, "by_predicate", "{}", cursor);
        assertForbidden(context, "by_source", "{}", null);
      });
    }

    @Test
    void an_event_is_hidden_from_a_caller_without_the_role() {
      secured.run(context -> {
        signIn("ROLE_USER");
        assertThat(listed(context))
            .containsExactlyInAnyOrder("by_access", "by_predicate", "by_source");

        signIn("ROLE_ONCALL");
        assertThat(listed(context))
            .containsExactlyInAnyOrder("by_access", "by_role", "by_predicate", "by_source");
      });
    }

    @Test
    void a_caller_with_the_role_gets_the_event() {
      secured.run(context -> {
        signIn("ROLE_ONCALL", "team:payments");
        String cursor = start(context, "by_predicate");
        publish(context, new Guarded.ByPredicate("i-1"));

        assertThat(poll(context, "by_predicate", cursor).required("events")).hasSize(1);
        assertThat(start(context, "by_role")).isNotEmpty();
        assertThat(start(context, "by_source")).isNotEmpty();
        assertThat(
                poll(context, "by_access", "{\"team\":\"payments\"}", null)
                    .required("cursor")
                    .stringValue())
            .isNotEmpty();
      });
    }
  }
}
