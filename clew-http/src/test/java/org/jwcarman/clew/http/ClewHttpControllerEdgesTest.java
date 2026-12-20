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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpControllerEdgesTest {

  private static final String META =
      "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\","
              .formatted(ProtocolVersion.CURRENT)
          + "\"io.modelcontextprotocol/clientCapabilities\":{}}";

  private static final ClewHttpSettings DEFAULTS = TestEngines.SETTINGS;

  private static MockHttpServletRequestBuilder block() {
    return post("/mcp")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", "test/block")
        .content(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"test/block\",\"params\":{" + META + "}}");
  }

  private static ClewHttpController controller(ClewEngine engine, ClewHttpSettings settings) {
    return new ClewHttpController(
        engine,
        new JsonRpcCodec(TestEngines.JSON),
        settings,
        ClewIdentityResolver.fromUserPrincipal());
  }

  /** A method that waits until its thread is interrupted, and tells the test when it is. */
  private static final class Blocking {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);

    ClewEngine engine() {
      return TestEngines.create(methods ->
          methods.register(
              "test/block",
              (params, ctx, sink) -> {
                started.countDown();
                try {
                  Thread.sleep(Duration.ofSeconds(30));
                } catch (InterruptedException _) {
                  interrupted.countDown();
                  Thread.currentThread().interrupt();
                }
                return TestEngines.JSON.createObjectNode();
              }));
    }
  }

  private static List<AsyncListener> listeners(MvcResult result) {
    return ((MockAsyncContext) result.getRequest().getAsyncContext()).getListeners();
  }

  private static void timeOut(MvcResult result) throws IOException {
    for (AsyncListener listener : listeners(result)) {
      listener.onTimeout(new AsyncEvent(result.getRequest().getAsyncContext()));
    }
  }

  @Nested
  class A_request_that_ends_before_its_response {

    @Test
    void a_timeout_interrupts_the_handler() throws Exception {
      Blocking blocking = new Blocking();
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(controller(blocking.engine(), DEFAULTS)).build();
      MvcResult result = mvc.perform(block()).andReturn();
      assertThat(blocking.started.await(5, TimeUnit.SECONDS)).isTrue();

      timeOut(result);

      assertThat(blocking.interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void a_failed_exchange_interrupts_the_handler() throws Exception {
      Blocking blocking = new Blocking();
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(controller(blocking.engine(), DEFAULTS)).build();
      MvcResult result = mvc.perform(block()).andReturn();
      assertThat(blocking.started.await(5, TimeUnit.SECONDS)).isTrue();

      AsyncEvent event =
          new AsyncEvent(result.getRequest().getAsyncContext(), new IOException("gone"));
      for (AsyncListener listener : listeners(result)) {
        listener.onError(event);
      }

      assertThat(blocking.interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Nested
  class Timeouts {

    @Test
    void no_request_timeout_leaves_the_exchange_without_one() throws Exception {
      Blocking blocking = new Blocking();
      ClewHttpSettings none = new ClewHttpSettings(List.of(), 4 * 1024 * 1024, Duration.ZERO);
      MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(blocking.engine(), none)).build();

      MvcResult result = mvc.perform(block()).andReturn();

      assertThat(result.getRequest().getAsyncContext().getTimeout()).isZero();
      timeOut(result);
    }

    @Test
    void a_request_timeout_is_given_to_the_exchange_in_milliseconds() throws Exception {
      Blocking blocking = new Blocking();
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(controller(blocking.engine(), DEFAULTS)).build();

      MvcResult result = mvc.perform(block()).andReturn();

      assertThat(result.getRequest().getAsyncContext().getTimeout())
          .isEqualTo(Duration.ofMinutes(5).toMillis());
      timeOut(result);
    }
  }

  @Nested
  class A_failed_request_after_the_response_was_committed {

    @Test
    void is_logged_and_writes_nothing_more() {
      ClewHttpController controller = controller(TestEngines.create(), DEFAULTS);
      MockHttpServletRequest request = new MockHttpServletRequest();
      MockHttpServletResponse response = new MockHttpServletResponse();
      response.setCommitted(true);

      ResponseEntity<String> answer =
          controller.requestFailed(
              new RequestFailure(new IllegalStateException("late")), request, response);

      assertThat(answer).isNull();
    }

    @Test
    void while_uncommitted_it_is_an_internal_error_response() {
      ClewHttpController controller = controller(TestEngines.create(), DEFAULTS);
      MockHttpServletRequest request = new MockHttpServletRequest();
      MockHttpServletResponse response = new MockHttpServletResponse();

      ResponseEntity<String> answer =
          controller.requestFailed(
              new RequestFailure(new IllegalStateException("early")), request, response);

      assertThat(answer).isNotNull();
      assertThat(answer.getStatusCode().value()).isEqualTo(200);
      assertThat(answer.getBody()).contains("\"error\"");
    }
  }

  @Nested
  class Request_headers {

    private int status(MockHttpServletRequestBuilder request) throws Exception {
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(controller(TestEngines.create(), DEFAULTS)).build();
      return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private MockHttpServletRequestBuilder base() {
      return post("/mcp").header("MCP-Protocol-Version", ProtocolVersion.CURRENT).content("{}");
    }

    @Test
    void accepting_only_an_event_stream_is_406() throws Exception {
      assertThat(
              status(
                  base()
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.TEXT_EVENT_STREAM)))
          .isEqualTo(406);
    }

    @Test
    void a_json_subtype_under_another_type_is_415() throws Exception {
      assertThat(
              status(
                  base()
                      .contentType(MediaType.parseMediaType("text/json"))
                      .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)))
          .isEqualTo(415);
    }
  }
}
