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

import io.nats.client.Connection;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamOptions;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Checks, as the context starts, that each event kept in NATS has a stream that a {@link
 * NatsEventStore} can use, and fails startup if not, or if NATS does not answer or is too old. It
 * creates nothing. The application's beans are made by then, so one of them may create the streams.
 */
public final class NatsStreamCheck implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(NatsStreamCheck.class);

  /** The first version that reads in batches. Older ones would send one message and no end. */
  private static final String OLDEST = "2.11.0";

  private final Connection connection;
  private final JetStreamOptions options;
  private final String subjectPrefix;
  private final Supplier<List<EventDeclaration>> hosted;
  private volatile boolean running;

  /**
   * Creates the check.
   *
   * @param connection the store's connection
   * @param options the store's options
   * @param subjectPrefix what the subject of every stream starts with
   * @param hosted gives the events kept in NATS, asked for as the context starts; if there are
   *     none, NATS is not asked anything
   */
  public NatsStreamCheck(
      Connection connection,
      JetStreamOptions options,
      String subjectPrefix,
      Supplier<List<EventDeclaration>> hosted) {
    this.connection = Objects.requireNonNull(connection, "connection");
    this.options = Objects.requireNonNull(options, "options");
    this.subjectPrefix = Objects.requireNonNull(subjectPrefix, "subjectPrefix");
    this.hosted = Objects.requireNonNull(hosted, "hosted");
  }

  /**
   * Checks the streams.
   *
   * @throws IllegalStateException naming each event whose stream cannot be used, and why; events
   *     after one for which NATS does not answer are not checked
   */
  @Override
  public void start() {
    List<EventDeclaration> events = hosted.get();
    if (!events.isEmpty()) {
      check(events);
    }
    running = true;
  }

  private void check(List<EventDeclaration> events) {
    if (connection.getServerInfo().isOlderThanVersion(OLDEST)) {
      throw new IllegalStateException(
          "NATS %s is too old to keep events; clew needs %s or later"
              .formatted(connection.getServerInfo().getVersion(), OLDEST));
    }
    List<IllegalStateException> problems = new ArrayList<>();
    for (EventDeclaration event : events) {
      try {
        check(event);
      } catch (IllegalStateException e) {
        problems.add(e);
      } catch (IOException | JetStreamApiException e) {
        problems.add(
            new IllegalStateException(
                "Event '%s': NATS did not describe its stream; check that NATS is running, with JetStream: %s"
                    .formatted(event.name(), e.getMessage()),
                e));
        break;
      }
    }
    if (problems.size() == 1) {
      throw problems.getFirst();
    }
    if (!problems.isEmpty()) {
      IllegalStateException all =
          new IllegalStateException(
              problems.stream().map(Throwable::getMessage).collect(Collectors.joining("\n")));
      problems.forEach(all::addSuppressed);
      throw all;
    }
  }

  private void check(EventDeclaration event) throws IOException, JetStreamApiException {
    StreamConfiguration stream =
        new NatsStreams(connection.jetStreamManagement(options), subjectPrefix).find(event.name());
    Duration kept = stream.getMaxAge();
    if (kept.isPositive() && kept.compareTo(event.retention()) < 0) {
      LOG.warn(
          "Event '{}': NATS stream '{}' keeps {}, shorter than the event's retention {}; clients"
              + " will see gaps",
          event.name(),
          stream.getName(),
          kept,
          event.retention());
    }
  }

  @Override
  public void stop() {
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  /** Before the application's own lifecycle beans and the web server, which may use the events. */
  @Override
  public int getPhase() {
    return Integer.MIN_VALUE;
  }
}
