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
package org.jwcarman.clew.event.kafka;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Checks, as the context starts, that each event kept in Kafka has a topic that a {@link
 * KafkaEventStore} can use, and fails startup if not, or if Kafka does not answer. It creates
 * nothing. Spring Kafka has created the topics of the application's {@code NewTopic} beans by then,
 * but a broker may be a moment late to know a new topic, so a missing one is asked for again for
 * two seconds.
 */
public final class KafkaTopicCheck implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaTopicCheck.class);

  private static final String LOG_APPEND_TIME = "LogAppendTime";

  /** How long all missing topics together are waited for. */
  private static final Duration WAIT = Duration.ofSeconds(2);

  private static final Duration PAUSE = Duration.ofMillis(100);

  private final Admin admin;
  private final String topicPrefix;
  private final Supplier<List<EventDeclaration>> hosted;
  private volatile boolean running;

  /**
   * Creates the check.
   *
   * @param admin describes the topics
   * @param topicPrefix what the name of every topic starts with
   * @param hosted gives the events kept in Kafka, asked for as the context starts; if there are
   *     none, Kafka is not contacted
   */
  public KafkaTopicCheck(Admin admin, String topicPrefix, Supplier<List<EventDeclaration>> hosted) {
    this.admin = Objects.requireNonNull(admin, "admin");
    this.topicPrefix = Objects.requireNonNull(topicPrefix, "topicPrefix");
    this.hosted = Objects.requireNonNull(hosted, "hosted");
  }

  /**
   * Checks the topics.
   *
   * @throws IllegalStateException naming each event whose topic cannot be used, and why; events
   *     after one for which Kafka does not answer are not checked
   */
  @Override
  public void start() {
    long deadline = System.nanoTime() + WAIT.toNanos();
    List<IllegalStateException> problems = new ArrayList<>();
    for (EventDeclaration event : hosted.get()) {
      try {
        checkOnceKnown(event, deadline);
      } catch (IllegalStateException e) {
        problems.add(e);
        if (e.getCause() instanceof TimeoutException) {
          break;
        }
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
    running = true;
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

  private void checkOnceKnown(EventDeclaration event, long deadline) {
    while (true) {
      try {
        check(event, topicPrefix + event.name());
        return;
      } catch (IllegalStateException e) {
        if (!(e.getCause() instanceof UnknownTopicOrPartitionException)
            || System.nanoTime() - deadline > 0) {
          throw e;
        }
        LockSupport.parkNanos(PAUSE.toNanos());
      }
    }
  }

  private void check(EventDeclaration event, String topic) {
    String name = event.name();
    int partitions =
        get(admin.describeTopics(List.of(topic)).topicNameValues().get(topic), name, topic)
            .partitions()
            .size();
    if (partitions != 1) {
      throw new IllegalStateException(
          "Event '%s': Kafka topic '%s' has %d partitions; clew 0.4.0 needs exactly one"
              .formatted(name, topic, partitions));
    }
    ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
    Config config =
        get(admin.describeConfigs(List.of(resource)).values().get(resource), name, topic);
    if (!setting(config, TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "").equals(LOG_APPEND_TIME)) {
      throw new IllegalStateException(
          "Event '%s': set message.timestamp.type=LogAppendTime on topic '%s'"
              .formatted(name, topic));
    }
    if (setting(config, TopicConfig.CLEANUP_POLICY_CONFIG, "")
        .contains(TopicConfig.CLEANUP_POLICY_COMPACT)) {
      throw new IllegalStateException(
          ("Event '%s': set cleanup.policy=delete on topic '%s'; compaction drops an event when"
                  + " another with its ID is stored")
              .formatted(name, topic));
    }
    // Negative for a topic that keeps its records for ever.
    Duration kept =
        Duration.ofMillis(Long.parseLong(setting(config, TopicConfig.RETENTION_MS_CONFIG, "-1")));
    if (!kept.isNegative() && kept.compareTo(event.retention()) < 0) {
      LOG.warn(
          "Event '{}': topic '{}' keeps {}, shorter than the event's retention {}; clients will see"
              + " gaps",
          name,
          topic,
          kept,
          event.retention());
    }
  }

  /** A setting's value, or {@code missing} if the broker does not report it. */
  private static String setting(Config config, String name, String missing) {
    ConfigEntry entry = config.get(name);
    return entry == null || entry.value() == null ? missing : entry.value();
  }

  private static <T> T get(KafkaFuture<T> answer, String name, String topic) {
    try {
      return answer.toCompletionStage().toCompletableFuture().join();
    } catch (CompletionException e) {
      throw new IllegalStateException(problem(e.getCause(), name, topic), e.getCause());
    }
  }

  private static String problem(Throwable cause, String name, String topic) {
    return switch (cause) {
      case UnknownTopicOrPartitionException _ ->
          ("Event '%s': Kafka topic '%s' does not exist; create it with one partition and"
                  + " message.timestamp.type=LogAppendTime")
              .formatted(name, topic);
      case InvalidTopicException _ ->
          ("Event '%s': Kafka does not allow the topic name '%s'; use only letters, digits, '.',"
                  + " '_' and '-' in the event's name and in clew.events.kafka.topic-prefix, and at"
                  + " most 249 characters together")
              .formatted(name, topic);
      default ->
          ("Event '%s': Kafka did not describe topic '%s'; check that Kafka is running, that"
                  + " spring.kafka.* says how to reach it, and that clew may describe the topic and"
                  + " its configuration")
              .formatted(name, topic);
    };
  }
}
