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

import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.events.published.Published;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventTrimmerTest {

  private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
  private static final Trim ADDED = new Trim("added", NOW.minus(Duration.ofHours(2)));
  private static final Trim REMOVED = new Trim("removed", NOW.minus(Duration.ofHours(3)));

  private final TrimmedStore store = new TrimmedStore();

  /** One trim a store was asked for. */
  record Trim(String name, Instant before) {}

  /** Notes each trim, and fails those of one name. */
  private static final class TrimmedStore implements EventStore {

    private final List<Trim> trims = new CopyOnWriteArrayList<>();
    private String failing;

    @Override
    public void trim(String name, Instant appendedBefore) {
      trims.add(new Trim(name, appendedBefore));
      if (name.equals(failing)) {
        throw new IllegalStateException("store down");
      }
    }

    @Override
    public void append(List<NewEvent> events) {
      // not under test
    }

    @Override
    public String head(String name) {
      return "0";
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      return new EventRead(List.of(), after, false, true);
    }
  }

  private ApplicationContextRunner application(String interval) {
    return ClewTestRunners.applicationContext()
        .withConfiguration(
            AutoConfigurations.of(
                ClewEngineAutoConfiguration.class, ClewEventsAutoConfiguration.class))
        .withPropertyValues(
            "clew.events.enabled=true",
            "clew.encryption.active-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            "clew.events.retention=3h",
            "clew.events.trim-interval=" + interval)
        .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
        .withBean(EventStore.class, () -> store);
  }

  private ApplicationContextRunner serving(String interval) {
    return application(interval)
        .withBean(ClewEventBridgeTest.Supplier.class)
        .withInitializer(context ->
            AutoConfigurationPackages.register(
                (BeanDefinitionRegistry) context, Published.class.getPackageName()));
  }

  private static SmartLifecycle trimmer(ApplicationContext context) {
    return context.getBean("clewEventTrimmer", SmartLifecycle.class);
  }

  private void awaitRounds(int rounds) {
    await().until(() -> store.trims.stream().filter(REMOVED::equals).count() >= rounds);
  }

  @Test
  void trimmer_trims_each_hosted_event_by_its_retention() {
    serving("10ms")
        .run(context -> {
          awaitRounds(2);

          assertThat(store.trims)
              .contains(ADDED, REMOVED)
              .extracting(Trim::name)
              .doesNotContain("supplied");
        });
  }

  @Test
  void a_failure_stops_neither_the_other_events_nor_the_next_round() {
    store.failing = "added";

    List<ILoggingEvent> logs =
        LogCapture.capture(
            "org.jwcarman.clew.autoconfigure.events",
            Level.DEBUG,
            () -> serving("10ms").run(context -> awaitRounds(2)));

    assertThat(logs)
        .filteredOn(log -> log.getLevel() == Level.DEBUG && log.getThrowableProxy() != null)
        .hasSizeGreaterThanOrEqualTo(2)
        .allSatisfy(
            log -> assertThat(log.getThrowableProxy().getMessage()).isEqualTo("store down"));
    assertThat(logs)
        .filteredOn(log -> log.getLevel() == Level.WARN)
        .hasSizeGreaterThanOrEqualTo(2)
        .allSatisfy(log -> {
          assertThat(log.getFormattedMessage())
              .isEqualTo(
                  "Event 'added': trimming its old events failed"
                      + " (java.lang.IllegalStateException); clew tries again in PT0.01S");
          assertThat(log.getThrowableProxy()).isNull();
        });
  }

  @Test
  void it_stops_with_the_context_and_can_start_again() {
    serving("10ms")
        .run(context -> {
          awaitRounds(1);
          SmartLifecycle trimmer = trimmer(context);
          trimmer.stop();
          assertThat(trimmer.isRunning()).isFalse();
          // A round that had already begun ends by itself.
          await().during(Duration.ofMillis(200)).until(this::noTrimSinceLastAsked);

          trimmer.start();
          assertThat(trimmer.isRunning()).isTrue();
          awaitRounds(1);
        });
  }

  private boolean noTrimSinceLastAsked() {
    boolean none = store.trims.isEmpty();
    store.trims.clear();
    return none;
  }

  @Test
  @Timeout(30)
  void it_does_not_wait_for_the_interval_to_stop() {
    serving("1h")
        .run(context -> {
          assertThat(trimmer(context).isRunning()).isTrue();
          context.getSourceApplicationContext().close();
          assertThat(store.trims).isEmpty();
        });
  }

  @Test
  void nothing_runs_without_a_hosted_event() {
    application("10ms")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(trimmer(context).isRunning()).isFalse();
        });
  }

  @Test
  void each_trim_is_observed_and_a_failed_one_says_so() {
    store.failing = "added";
    TestObservationRegistry registry = TestObservationRegistry.create();

    serving("10ms")
        .withBean(ObservationRegistry.class, () -> registry)
        .run(context -> awaitRounds(2));

    assertThat(registry)
        .hasAnObservation(trim ->
            trim.hasNameEqualTo("clew.event.trim.duration")
                .hasContextualNameEqualTo("clew.event.trim added")
                .hasLowCardinalityKeyValue("error.type", "java.lang.IllegalStateException"))
        .hasAnObservation(trim ->
            trim.hasNameEqualTo("clew.event.trim.duration")
                .hasContextualNameEqualTo("clew.event.trim removed")
                .doesNotHaveLowCardinalityKeyValueWithKey("error.type"));
  }
}
