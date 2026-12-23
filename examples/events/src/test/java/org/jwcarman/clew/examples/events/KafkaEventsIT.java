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

package org.jwcarman.clew.examples.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.AfterAll;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/** The kafka profile: events in a Kafka topic, in a Testcontainers container. */
@ActiveProfiles("kafka")
class KafkaEventsIT extends RunningAppScenarios {

  private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

  /** Starts the broker and creates the topic before the app starts: clew never creates one. */
  @DynamicPropertySource
  static void kafka(DynamicPropertyRegistry registry) throws IOException, InterruptedException {
    KAFKA.start();
    // The README's command, on the listener the broker has for clients inside the container.
    var created =
        KAFKA.execInContainer(
            "/opt/kafka/bin/kafka-topics.sh",
            "--bootstrap-server",
            "localhost:9093",
            "--create",
            "--topic",
            "clew.events.incident_opened",
            "--partitions",
            "1",
            "--config",
            "message.timestamp.type=LogAppendTime");
    assertThat(created.getExitCode()).as(created.getStderr()).isZero();
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  @AfterAll
  static void stopKafka() {
    KAFKA.stop();
  }
}
