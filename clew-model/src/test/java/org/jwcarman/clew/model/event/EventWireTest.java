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
package org.jwcarman.clew.model.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventStreamError.ErrorObject;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventWireTest {

  private static final JsonMapper WIRE = JsonMapper.builder().build();

  private static ObjectNode json(String text) {
    return (ObjectNode) WIRE.readTree(text);
  }

  @Nested
  class Serialization {

    @Test
    void poll_result_always_writes_cursor_and_flags() {
      var result =
          new PollEventsResult(null, ResultType.COMPLETE, List.of(), null, false, false, 30_000L);
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"events\":[],\"cursor\":null,\"truncated\":false,"
                  + "\"hasMore\":false,\"nextPollMs\":30000}");
    }

    @Test
    void a_poll_occurrence_has_no_cursor() {
      var occurrence =
          new EventOccurrence(
              "PD-7781",
              "incident.opened",
              "2026-12-22T10:15:30Z",
              json("{\"severity\":\"high\"}"),
              null,
              Map.of("k", "v"));
      var result =
          new PollEventsResult(
              Map.of("m", 1), ResultType.COMPLETE, List.of(occurrence), "c1", true, true, 1_000L);
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"_meta\":{\"m\":1},\"resultType\":\"complete\",\"events\":[{\"eventId\":"
                  + "\"PD-7781\",\"name\":\"incident.opened\",\"timestamp\":"
                  + "\"2026-12-22T10:15:30Z\",\"data\":{\"severity\":\"high\"},"
                  + "\"_meta\":{\"k\":\"v\"}}],\"cursor\":\"c1\",\"truncated\":true,"
                  + "\"hasMore\":true,\"nextPollMs\":1000}");
    }

    @Test
    void occurrence_writes_a_big_decimal_unchanged() {
      var amount = new BigDecimal("12345678901234567890.123456789");
      var data = WIRE.createObjectNode().put("amount", amount);
      var occurrence =
          new EventOccurrence("e1", "payment.settled", "2026-12-22T10:15:30Z", data, null, null);
      assertThat(WIRE.writeValueAsString(occurrence))
          .isEqualTo(
              "{\"eventId\":\"e1\",\"name\":\"payment.settled\",\"timestamp\":"
                  + "\"2026-12-22T10:15:30Z\",\"data\":{\"amount\":"
                  + "12345678901234567890.123456789}}");
    }

    @Test
    void descriptor_writes_delivery_and_both_schemas() {
      var descriptor =
          new EventDescriptor(
              "incident.opened",
              "Incident opened",
              "An incident was opened",
              List.of("poll"),
              json("{\"type\":\"object\",\"properties\":{\"severity\":{\"type\":\"string\"}}}"),
              json("{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"}}}"),
              Map.of("k", "v"));
      assertThat(WIRE.writeValueAsString(descriptor))
          .isEqualTo(
              "{\"name\":\"incident.opened\",\"title\":\"Incident opened\",\"description\":"
                  + "\"An incident was opened\",\"delivery\":[\"poll\"],\"inputSchema\":"
                  + "{\"type\":\"object\",\"properties\":{\"severity\":{\"type\":\"string\"}}},"
                  + "\"payloadSchema\":{\"type\":\"object\",\"properties\":{\"id\":"
                  + "{\"type\":\"string\"}}},\"_meta\":{\"k\":\"v\"}}");
    }

    @Test
    void list_result_omits_absent_optional_members() {
      var descriptor =
          new EventDescriptor("a", null, "An a", List.of("poll"), json("{}"), json("{}"), null);
      var result = new ListEventsResult(null, ResultType.COMPLETE, List.of(descriptor), null);
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"events\":[{\"name\":\"a\",\"description\":\"An a\","
                  + "\"delivery\":[\"poll\"],\"inputSchema\":{},\"payloadSchema\":{}}]}");
    }

    @Test
    void list_result_writes_a_cursor_when_present() {
      var result = new ListEventsResult(null, ResultType.COMPLETE, List.of(), "next");
      assertThat(WIRE.writeValueAsString(result))
          .isEqualTo("{\"resultType\":\"complete\",\"events\":[],\"nextCursor\":\"next\"}");
    }
  }

  /** The messages of a stream, as the specification's examples have them. */
  @Nested
  class Streams {

    private static final String SUBSCRIPTION = "io.modelcontextprotocol/subscriptionId";
    private static final Map<String, Object> META =
        Map.of(SUBSCRIPTION, JsonNodeFactory.instance.numberNode(1));

    @Test
    void active() {
      assertThat(WIRE.writeValueAsString(new EventStreamActive("c1", false, 15_000, META)))
          .isEqualTo(
              "{\"cursor\":\"c1\",\"truncated\":false,\"heartbeatMs\":15000,"
                  + "\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":1}}");
    }

    @Test
    void event() {
      var event =
          new EventOccurrence(
              "evt_001",
              "email.received",
              "2026-02-19T15:30:00Z",
              json("{\"messageId\":\"msg_xyz\"}"),
              "c2",
              META);
      assertThat(WIRE.writeValueAsString(event))
          .isEqualTo(
              "{\"eventId\":\"evt_001\",\"name\":\"email.received\","
                  + "\"timestamp\":\"2026-02-19T15:30:00Z\",\"data\":{\"messageId\":\"msg_xyz\"},"
                  + "\"cursor\":\"c2\",\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":1}}");
    }

    @Test
    void heartbeat() {
      assertThat(WIRE.writeValueAsString(new EventStreamHeartbeat("c3", META)))
          .isEqualTo(
              "{\"cursor\":\"c3\"," + "\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":1}}");
    }

    @Test
    void error_or_terminated() {
      var error = new ErrorObject(-32024, "Forbidden", json("{\"reason\":\"Access revoked\"}"));
      assertThat(WIRE.writeValueAsString(new EventStreamError(error, META)))
          .isEqualTo(
              "{\"error\":{\"code\":-32024,\"message\":\"Forbidden\","
                  + "\"data\":{\"reason\":\"Access revoked\"}},"
                  + "\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":1}}");
    }

    @Test
    void an_error_without_data_has_no_such_member() {
      assertThat(WIRE.writeValueAsString(new ErrorObject(-32024, "Forbidden", null)))
          .isEqualTo("{\"code\":-32024,\"message\":\"Forbidden\"}");
    }

    @Test
    void result_with_an_id_that_is_a_string() {
      Map<String, Object> meta = Map.of(SUBSCRIPTION, JsonNodeFactory.instance.stringNode("sub-1"));
      assertThat(WIRE.writeValueAsString(new StreamEventsResult(meta, ResultType.COMPLETE)))
          .isEqualTo(
              "{\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":\"sub-1\"},"
                  + "\"resultType\":\"complete\"}");
    }

    @Test
    void params_read_every_member() {
      var params =
          WIRE.readValue(
              "{\"name\":\"email.received\",\"arguments\":{\"from\":\"a\"},\"cursor\":\"c1\","
                  + "\"maxAgeMs\":300000,\"heartbeatMs\":15000,\"_meta\":{\"k\":\"v\"}}",
              StreamEventsParams.class);
      assertThat(params)
          .isEqualTo(
              new StreamEventsParams(
                  "email.received",
                  json("{\"from\":\"a\"}"),
                  "c1",
                  300_000L,
                  15_000L,
                  Map.of("k", "v")));
    }
  }

  @Nested
  class Deserialization {

    @Test
    void poll_params_read_absent_cursor_as_null() {
      var params = WIRE.readValue("{\"name\":\"incident.opened\"}", PollEventsParams.class);
      assertThat(params.cursor()).isNull();
      assertThat(params)
          .isEqualTo(new PollEventsParams("incident.opened", null, null, null, null, null));
    }

    @Test
    void poll_params_read_an_explicit_null_as_absent() {
      var params =
          WIRE.readValue(
              "{\"name\":\"incident.opened\",\"arguments\":null,\"cursor\":null,"
                  + "\"maxAgeMs\":null,\"maxEvents\":null}",
              PollEventsParams.class);
      assertThat(params.arguments()).isNull();
      assertThat(params)
          .isEqualTo(new PollEventsParams("incident.opened", null, null, null, null, null));
    }

    @Test
    void poll_params_read_a_max_events_beyond_the_int_range() {
      var params =
          WIRE.readValue(
              "{\"name\":\"incident.opened\",\"maxEvents\":9007199254740991}",
              PollEventsParams.class);
      assertThat(params.maxEvents()).isEqualTo(9_007_199_254_740_991L);
    }

    @Test
    void poll_params_read_every_member() {
      var params =
          WIRE.readValue(
              "{\"name\":\"incident.opened\",\"arguments\":{\"severity\":\"high\"},"
                  + "\"cursor\":\"c1\",\"maxAgeMs\":60000,\"maxEvents\":10,"
                  + "\"_meta\":{\"k\":\"v\"}}",
              PollEventsParams.class);
      assertThat(params)
          .isEqualTo(
              new PollEventsParams(
                  "incident.opened",
                  json("{\"severity\":\"high\"}"),
                  "c1",
                  60_000L,
                  10L,
                  Map.of("k", "v")));
    }
  }
}
