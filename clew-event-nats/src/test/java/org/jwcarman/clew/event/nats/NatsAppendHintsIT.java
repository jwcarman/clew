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
package org.jwcarman.clew.event.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.nats.client.Connection;
import io.nats.client.ErrorListener;
import io.nats.client.JetStreamOptions;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.Subscription;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.engine.event.EventStore.EventSubscription;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** What becomes of the hints when rights are missing, or a connection is cut or closed. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NatsAppendHintsIT {

  private static final String HINTS = "_clew.appended.";
  private static final String PASSWORD = "test";

  @Container
  private static final GenericContainer<?> NATS =
      NatsFixture.container("2.15.4")
          .withCopyToContainer(
              Transferable.of(
                  """
                  jetstream: {}
                  authorization {
                    users = [
                      { user: all, password: test }
                      { user: no-publish, password: test,
                        permissions: { publish: { deny: "_clew.>" } } }
                      { user: no-subscribe, password: test,
                        permissions: { subscribe: { deny: "_clew.>" } } }
                    ]
                  }
                  """),
              "/clew.conf")
          .withCommand("-c", "/clew.conf");

  private final String name = "event-" + UUID.randomUUID();
  private final AtomicInteger told = new AtomicInteger();
  private final Queue<String> errors = new ConcurrentLinkedQueue<>();
  private Connection connection;
  private NatsEventStore store;

  @BeforeEach
  void connect() throws IOException, InterruptedException {
    connection = connect("all");
    store = store(connection);
    NatsFixture.create(connection, NatsFixture.stream(name).build());
  }

  @AfterEach
  void disconnect() throws InterruptedException {
    connection.close();
  }

  private Connection connect(String user) throws IOException, InterruptedException {
    return Nats.connect(
        new Options.Builder()
            .server(NatsFixture.url(NATS))
            .userInfo(user, PASSWORD)
            .reconnectWait(Duration.ofMillis(100))
            .errorListener(
                new ErrorListener() {
                  @Override
                  public void errorOccurred(Connection from, String error) {
                    errors.add(error);
                  }
                })
            .build());
  }

  private static NatsEventStore store(Connection connection) {
    return new NatsEventStore(connection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX);
  }

  private void append(NatsEventStore by) {
    by.append(List.of(event()));
  }

  private NewEvent event() {
    return new NewEvent(name, "id", Instant.EPOCH, "{}");
  }

  private List<String> stored() {
    return store.read(name, "nats:0", null, 100).events().stream()
        .map(StoredEvent::position)
        .toList();
  }

  /** Subscribes, and returns once the server knows of it. */
  private EventSubscription subscribe(NatsEventStore by, Connection on) throws Exception {
    EventSubscription subscription = by.subscribe(name, told::incrementAndGet);
    on.flush(Duration.ofSeconds(10));
    return subscription;
  }

  @Test
  void an_append_of_many_events_is_one_hint() throws Exception {
    try (EventSubscription _ = subscribe(store, connection)) {
      store.append(List.of(event(), event(), event()));
      append(store);

      await().until(() -> told.get() >= 2);
      assertThat(told).hasValue(2);
    }
  }

  /** Not the event, which core subscribers would get before the replicas have it. */
  @Test
  void a_hint_is_an_empty_message_on_a_subject_that_no_stream_has() throws Exception {
    Subscription hints = connection.subscribe(HINTS + ">");
    append(store);

    Message hint = hints.nextMessage(Duration.ofSeconds(10));

    assertThat(hint.getSubject()).isEqualTo(HINTS + NatsFixture.PREFIX + name);
    assertThat(hint.getData()).isEmpty();
  }

  @Test
  void a_user_who_may_not_publish_hints_appends_but_tells_nobody() throws Exception {
    Connection restricted = connect("no-publish");
    try (EventSubscription _ = subscribe(store, connection)) {
      append(store(restricted));
      append(store(restricted));
      restricted.flush(Duration.ofSeconds(10));
      assertThat(stored()).hasSize(2);

      append(store);

      await().until(() -> told.get() > 0);
      assertThat(told).as("told of the third event only").hasValue(1);
      // One for each append: the client's own listener logs each.
      await().until(() -> errors.size() >= 2);
      assertThat(errors)
          .hasSize(2)
          .allSatisfy(
              error -> assertThat(error).containsIgnoringCase("permissions violation for publish"));
    } finally {
      restricted.close();
    }
  }

  @Test
  void a_user_who_may_not_subscribe_is_not_told_and_appends_and_reads() throws Exception {
    Connection restricted = connect("no-subscribe");
    try (EventSubscription _ = subscribe(store(restricted), restricted)) {
      append(store(restricted));

      assertThat(store(restricted).read(name, "nats:0", null, 10).events()).hasSize(1);
      restricted.flush(Duration.ofSeconds(10));
      assertThat(told).hasValue(0);
      await().until(() -> !errors.isEmpty());
      assertThat(errors)
          .singleElement()
          .asString()
          .containsIgnoringCase("permissions violation for subscription");
    } finally {
      restricted.close();
    }
  }

  private static Stream<RuntimeException> refusals() {
    return Stream.of(
        new IllegalStateException("Connection is Closed"),
        new IllegalArgumentException("Bad subject"));
  }

  /** As when the connection closes, or its buffer is full, just after the events were stored. */
  @ParameterizedTest
  @MethodSource("refusals")
  void a_hint_that_cannot_be_sent_does_not_fail_the_append(RuntimeException refusal) {
    AtomicInteger refused = new AtomicInteger();
    Connection refusing =
        (Connection)
            Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (_, method, arguments) -> {
                  if (method.getName().equals("publish")
                      && arguments[0] instanceof String subject
                      && subject.startsWith(HINTS)) {
                    refused.incrementAndGet();
                    throw refusal;
                  }
                  try {
                    return method.invoke(connection, arguments);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });

    append(store(refusing));

    assertThat(refused).hasValue(1);
    assertThat(stored()).hasSize(1);
  }

  @Test
  void hints_come_back_by_themselves_after_the_connection_was_cut() throws Exception {
    Connection cut = connect("all");
    try (EventSubscription _ = subscribe(store(cut), cut)) {
      cut.forceReconnect();

      await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> {
            append(store);
            return told.get() > 0;
          });
    } finally {
      cut.close();
    }
  }

  @Test
  void a_closed_connection_fails_the_subscription_and_ends_an_open_one() throws Exception {
    Connection closing = connect("all");
    NatsEventStore stopped = store(closing);
    EventSubscription open = subscribe(stopped, closing);

    closing.close();

    assertThatCode(open::close).doesNotThrowAnyException();
    assertThatThrownBy(() -> stopped.subscribe(name, told::incrementAndGet))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void a_closed_subscription_is_told_to_the_server() throws Exception {
    EventSubscription subscription = subscribe(store, connection);

    subscription.close();
    connection.flush(Duration.ofSeconds(10));
    append(store);
    connection.flush(Duration.ofSeconds(10));

    assertThat(told).hasValue(0);
  }
}
