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

import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamManagement;
import io.nats.client.api.RetentionPolicy;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/** Finds the stream that keeps one event, by its subject, and sees that a store can use it. */
final class NatsStreams {

  /** A subject without wildcards: parts that are not empty, with a dot between them. */
  private static final Pattern SUBJECT = Pattern.compile("[^\\s.*>]+(?:\\.[^\\s.*>]+)*+");

  private final JetStreamManagement management;
  private final String subjectPrefix;

  NatsStreams(JetStreamManagement management, String subjectPrefix) {
    this.management = management;
    this.subjectPrefix = subjectPrefix;
  }

  /** The subject an event is published to. */
  String subject(String event) {
    return subjectPrefix + event;
  }

  /**
   * The configuration of an event's stream.
   *
   * @throws IllegalStateException saying what is wrong, if there is none that a store can use
   */
  StreamConfiguration find(String event) throws IOException, JetStreamApiException {
    String subject = subject(event);
    if (!SUBJECT.matcher(subject).matches()) {
      throw new IllegalStateException(
          "Event '%s': '%s' is not a NATS subject; its parts, separated by single dots, may not be empty or contain spaces, '*' or '>'"
              .formatted(event, subject));
    }
    List<String> names = management.getStreamNames(subject);
    if (names.isEmpty()) {
      throw new IllegalStateException(
          "Event '%s': no NATS stream has the subject '%s'; create one with that subject alone and allow_direct"
              .formatted(event, subject));
    }
    StreamConfiguration stream = management.getStreamInfo(names.getFirst()).getConfiguration();
    if (!stream.getSubjects().equals(List.of(subject))) {
      throw unusable(
          event,
          stream,
          "has the subjects %s; clew needs one with '%s' alone"
              .formatted(stream.getSubjects(), subject));
    }
    if (!stream.getAllowDirect()) {
      throw unusable(event, stream, "cannot be read in batches; set allow_direct on it");
    }
    if (stream.getRetentionPolicy() != RetentionPolicy.Limits) {
      throw unusable(
          event, stream, "drops events that consumers have read; set its retention to limits");
    }
    if (stream.getDenyPurge()) {
      throw unusable(
          event,
          stream,
          "has deny_purge, but clew has to remove its old events; create it without");
    }
    return stream;
  }

  private static IllegalStateException unusable(
      String event, StreamConfiguration stream, String problem) {
    return new IllegalStateException(
        "Event '%s': NATS stream '%s' %s".formatted(event, stream.getName(), problem));
  }
}
