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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskSinkTest {

  private static final String PROGRESS = "notifications/progress";

  private final JsonMapper json = JsonMapper.builder().build();
  private final List<String> statuses = new ArrayList<>();
  private final AtomicBoolean stopped = new AtomicBoolean();
  private final AtomicBoolean replaying = new AtomicBoolean();
  private final TaskSink sink = new TaskSink(statuses::add, stopped::get, replaying::get);

  private void progress(String params) {
    sink.notify(new JsonRpcNotification(PROGRESS, json.readTree(params)));
  }

  @Nested
  class Progress_reports {

    @Test
    void the_reports_message_becomes_the_status() {
      progress("{\"progress\":1,\"total\":2,\"message\":\"half way\"}");

      assertThat(statuses).containsExactly("half way");
    }

    @Test
    void progress_with_a_total_reads_as_a_fraction() {
      progress("{\"progress\":1,\"total\":2.5}");

      assertThat(statuses).containsExactly("1/2.5");
    }

    @Test
    void progress_alone_reads_as_the_number() {
      progress("{\"progress\":3.0}");

      assertThat(statuses).containsExactly("3");
    }

    @Test
    void a_message_that_is_not_text_and_a_total_that_is_not_a_number_are_ignored() {
      progress("{\"progress\":4,\"total\":\"many\",\"message\":7}");

      assertThat(statuses).containsExactly("4");
    }

    @Test
    void a_report_made_while_replaying_sets_no_status() {
      replaying.set(true);
      progress("{\"progress\":1,\"message\":\"replayed\"}");
      replaying.set(false);
      progress("{\"progress\":2,\"message\":\"fresh\"}");

      assertThat(statuses).containsExactly("fresh");
    }
  }

  @Nested
  class Other_notifications {

    @Test
    void a_notification_of_another_kind_sets_no_status() {
      sink.notify(new JsonRpcNotification("notifications/message", json.readTree("{}")));

      assertThat(statuses).isEmpty();
    }

    @Test
    void a_progress_notification_without_params_sets_no_status() {
      sink.notify(new JsonRpcNotification(PROGRESS, null));

      assertThat(statuses).isEmpty();
    }
  }

  @Nested
  class Cancellation {

    @Test
    void follows_whether_the_execution_was_told_to_stop() {
      assertThat(sink.cancelRequested()).isFalse();

      stopped.set(true);

      assertThat(sink.cancelRequested()).isTrue();
    }
  }
}
