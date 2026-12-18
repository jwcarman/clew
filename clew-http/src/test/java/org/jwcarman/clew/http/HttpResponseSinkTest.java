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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HttpResponseSinkTest {

  private final JsonNode id = TestEngines.JSON.getNodeFactory().numberNode(1);
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final RequestLifecycle lifecycle = new RequestLifecycle();
  private final HttpResponseSink sink =
      new HttpResponseSink(
          new ResponseBodyEmitter(0L), response, new JsonRpcCodec(TestEngines.JSON), lifecycle);
  private final Logger sinkLogger = (Logger) LoggerFactory.getLogger(HttpResponseSink.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_sink_logs() {
    originalLevel = sinkLogger.getLevel();
    originalAdditive = sinkLogger.isAdditive();
    sinkLogger.setLevel(Level.DEBUG);
    sinkLogger.setAdditive(false);
    logs.start();
    sinkLogger.addAppender(logs);
  }

  @AfterEach
  void restore_sink_logging() {
    sinkLogger.detachAppender(logs);
    sinkLogger.setLevel(originalLevel);
    sinkLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private JsonRpcNotification progress() {
    return new JsonRpcNotification("notifications/progress", TestEngines.JSON.readTree("{}"));
  }

  private JsonRpcError error(int code) {
    return new JsonRpcError(id, code, "x", null);
  }

  @Test
  void responding_first_commits_a_json_response_with_the_mapped_status() {
    sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

    assertThat(response.getStatus()).isEqualTo(404);
    assertThat(response.getContentType()).startsWith("application/json");
    assertThat(response.getHeader("X-Accel-Buffering")).isNull();
  }

  @Test
  void notifying_first_commits_an_event_stream_that_keeps_status_200() {
    sink.notify(progress());
    sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).startsWith("text/event-stream");
    assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
  }

  @Test
  void writes_after_close_are_dropped_with_a_debug_log() {
    lifecycle.close();

    sink.notify(progress());
    sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).isNull();
    assertThat(logs.list)
        .hasSize(2)
        .allSatisfy(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
          assertThat(event.getFormattedMessage()).contains("dropped");
        });
  }

  @Test
  void a_result_responds_with_200() {
    sink.respond(new JsonRpcResult(id, TestEngines.JSON.readTree("{}")));

    assertThat(response.getStatus()).isEqualTo(200);
  }
}
