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

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.FilterWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResponseThreadingIT {

  /** Every status or header write seen by the filter: the method, then the calling thread. */
  private static final Queue<Write> WRITES = new ConcurrentLinkedQueue<>();

  /** Set when the streaming handler finds itself interrupted. */
  private static final AtomicBoolean STREAM_INTERRUPTED = new AtomicBoolean();

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** One recorded write: which response method ran, on which thread. */
  record Write(String method, String thread) {

    static Write of(String method) {
      return new Write(method, Thread.currentThread().getName());
    }
  }

  /** Records the calling thread of every status and header method. */
  static final class RecordingResponse extends HttpServletResponseWrapper {

    private ServletOutputStream stream;
    private PrintWriter writer;

    RecordingResponse(HttpServletResponse response) {
      super(response);
    }

    /** Releases the handler on the first body byte, whichever of it and the header comes first. */
    @Override
    public ServletOutputStream getOutputStream() throws IOException {
      if (stream == null) {
        stream = new ReleasingStream(super.getOutputStream());
      }
      return stream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
      if (writer == null) {
        writer = new PrintWriter(new ReleasingWriter(super.getWriter()));
      }
      return writer;
    }

    private static void firstBodyWrite() {
      TestEngines.SWITCHED_TO_SSE.get().countDown();
    }

    /** A stream that releases the latch on its first write. */
    private static final class ReleasingStream extends ServletOutputStream {
      private final ServletOutputStream delegate;

      ReleasingStream(ServletOutputStream delegate) {
        this.delegate = delegate;
      }

      @Override
      public void write(int b) throws IOException {
        firstBodyWrite();
        delegate.write(b);
      }

      @Override
      public void write(byte[] b, int off, int len) throws IOException {
        firstBodyWrite();
        delegate.write(b, off, len);
      }

      @Override
      public void flush() throws IOException {
        delegate.flush();
      }

      @Override
      public void close() throws IOException {
        delegate.close();
      }

      @Override
      public boolean isReady() {
        return delegate.isReady();
      }

      @Override
      public void setWriteListener(WriteListener listener) {
        delegate.setWriteListener(listener);
      }
    }

    /** A writer that releases the latch on its first write. */
    private static final class ReleasingWriter extends FilterWriter {
      ReleasingWriter(PrintWriter delegate) {
        super(delegate);
      }

      @Override
      public void write(int c) throws IOException {
        firstBodyWrite();
        super.write(c);
      }

      @Override
      public void write(char[] buffer, int off, int len) throws IOException {
        firstBodyWrite();
        super.write(buffer, off, len);
      }

      @Override
      public void write(String text, int off, int len) throws IOException {
        firstBodyWrite();
        super.write(text, off, len);
      }
    }

    @Override
    public void setStatus(int sc) {
      WRITES.add(Write.of("setStatus"));
      super.setStatus(sc);
    }

    @Override
    public void sendError(int sc) throws IOException {
      WRITES.add(Write.of("sendError"));
      super.sendError(sc);
    }

    @Override
    public void sendError(int sc, String msg) throws IOException {
      WRITES.add(Write.of("sendError"));
      super.sendError(sc, msg);
    }

    @Override
    public void setContentType(String type) {
      WRITES.add(Write.of("setContentType"));
      super.setContentType(type);
      noteContentType(type);
    }

    @Override
    public void setCharacterEncoding(String charset) {
      WRITES.add(Write.of("setCharacterEncoding"));
      super.setCharacterEncoding(charset);
    }

    @Override
    public void setHeader(String name, String value) {
      WRITES.add(Write.of("setHeader " + name));
      super.setHeader(name, value);
      if ("Content-Type".equalsIgnoreCase(name)) {
        noteContentType(value);
      }
    }

    @Override
    public void addHeader(String name, String value) {
      WRITES.add(Write.of("addHeader " + name));
      super.addHeader(name, value);
      if ("Content-Type".equalsIgnoreCase(name)) {
        noteContentType(value);
      }
    }

    /** Releases a handler waiting for the switch to SSE once the response says event-stream. */
    private static void noteContentType(String type) {
      if (type != null && type.startsWith("text/event-stream")) {
        TestEngines.SWITCHED_TO_SSE.get().countDown();
      }
    }

    @Override
    public void setIntHeader(String name, int value) {
      WRITES.add(Write.of("setIntHeader " + name));
      super.setIntHeader(name, value);
    }

    @Override
    public void setDateHeader(String name, long date) {
      WRITES.add(Write.of("setDateHeader " + name));
      super.setDateHeader(name, date);
    }
  }

  /** A controller of the application's own, beside clew's. */
  @RestController
  static class PlainController {

    @GetMapping("/plain")
    String plain() {
      throw new IllegalStateException("not clew's");
    }
  }

  /** An embedded Tomcat and Spring MVC around the controller, with the recording filter. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    TomcatServletWebServerAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class,
    ErrorMvcAutoConfiguration.class
  })
  static class App {

    @Bean
    ClewEngine engine() {
      return TestEngines.create(methods -> methods.register("test/stream", App::stream));
    }

    /**
     * Notifies, waits until the response has switched to SSE, notifies again, then answers: the
     * switch must not cancel it.
     */
    private static JsonNode stream(JsonNode params, RequestContext ctx, ResponseSink sink) {
      sink.notify(
          new JsonRpcNotification("notifications/progress", TestEngines.JSON.readTree("{}")));
      try {
        TestEngines.awaitSwitchToSse();
      } catch (InterruptedException _) {
        STREAM_INTERRUPTED.set(true);
        Thread.currentThread().interrupt();
      }
      sink.notify(
          new JsonRpcNotification("notifications/progress", TestEngines.JSON.readTree("{}")));
      if (Thread.currentThread().isInterrupted()) {
        STREAM_INTERRUPTED.set(true);
      }
      return TestEngines.JSON.readTree("{\"done\":true}");
    }

    @Bean
    PlainController plainController() {
      return new PlainController();
    }

    @Bean
    JsonRpcCodec codec() {
      return new JsonRpcCodec(TestEngines.JSON);
    }

    @Bean
    ClewHttpController controller(ClewEngine engine, JsonRpcCodec codec) {
      return new ClewHttpController(
          engine, codec, TestEngines.SETTINGS, ClewIdentityResolver.fromUserPrincipal());
    }

    @Bean
    FilterRegistrationBean<Filter> recordingFilter() {
      Filter filter =
          (request, response, chain) ->
              chain.doFilter(request, new RecordingResponse((HttpServletResponse) response));
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC);
      return registration;
    }
  }

  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(5))
          .build();

  @BeforeEach
  void reset() {
    WRITES.clear();
    STREAM_INTERRUPTED.set(false);
    TestEngines.SWITCHED_TO_SSE.set(new CountDownLatch(1));
  }

  @AfterEach
  void close_client() {
    client.close();
  }

  private HttpResponse<String> post(String method) throws Exception {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"%s\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}"
            .formatted(method, ProtocolVersion.CURRENT);
    return send(request(method).POST(HttpRequest.BodyPublishers.ofString(body)).build());
  }

  /** Calls tool {@code name} with {@code metaExtra} (a JSON member list) added to its _meta. */
  private HttpResponse<String> post(String method, String name, String metaExtra) throws Exception {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"%s\",\"params\":{\"name\":\"%s\",\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",\"io.modelcontextprotocol/clientCapabilities\":{},%s}}}"
            .formatted(method, name, ProtocolVersion.CURRENT, metaExtra);
    return send(
        request(method)
            .header("Mcp-Name", name)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private HttpRequest.Builder request(String method) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
        .timeout(Duration.ofSeconds(5))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", method);
  }

  private HttpResponse<String> send(HttpRequest request) throws Exception {
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  /**
   * Asserts no write came from a handler thread, by name: with {@code
   * spring.threads.virtual.enabled} the container's own threads are virtual too.
   */
  private static void assertWrittenOnlyOnContainerThreads() {
    assertThat(WRITES).isNotEmpty().noneMatch(write -> write.thread().startsWith("clew-request-"));
  }

  @Nested
  class Status_and_headers {

    @Test
    void json_result_sets_headers_on_a_container_thread() throws Exception {
      HttpResponse<String> response = post("tools/list");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
      assertWrittenOnlyOnContainerThreads();
    }

    @Test
    void unknown_method_sets_404_on_a_container_thread() throws Exception {
      HttpResponse<String> response = post("no/such");

      assertThat(response.statusCode()).isEqualTo(404);
      assertWrittenOnlyOnContainerThreads();
    }

    @Test
    void sse_response_sets_event_stream_headers_on_a_container_thread() throws Exception {
      HttpResponse<String> response = post("test/notify");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
      assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-cache");
      assertThat(response.headers().firstValue("X-Accel-Buffering")).hasValue("no");
      assertWrittenOnlyOnContainerThreads();
    }

    @Test
    void the_internal_error_for_an_escaping_exception_sets_headers_on_a_container_thread()
        throws Exception {
      HttpResponse<String> response = post("test/error");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("\"id\":1").contains("\"code\":-32603");
      assertWrittenOnlyOnContainerThreads();
    }

    @Test
    void another_controllers_exception_gets_boots_own_error_handling() throws Exception {
      HttpResponse<String> response =
          send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/plain"))
                  .timeout(Duration.ofSeconds(5))
                  .header("Accept", "application/json")
                  .GET()
                  .build());

      assertThat(response.statusCode()).isEqualTo(500);
      assertThat(response.body()).doesNotContain("jsonrpc").doesNotContain("-32603");
    }
  }

  @Nested
  class Streaming {

    @Test
    void deferred_completion_does_not_interrupt_a_streaming_handler() throws Exception {
      HttpResponse<String> response = post("test/stream");

      List<String> events = List.of(response.body().split("\n\n"));
      assertThat(events).hasSize(3).allMatch(e -> e.startsWith("event: message\ndata: {"));
      assertThat(events.get(0)).contains("notifications/progress");
      assertThat(events.get(1)).contains("notifications/progress");
      assertThat(events.get(2)).contains("\"result\"").contains("\"done\":true");
      assertThat(STREAM_INTERRUPTED).isFalse();
    }

    @Test
    void deferred_completion_does_not_interrupt_a_tool_reporting_progress() throws Exception {
      HttpResponse<String> response = post("tools/call", "slow_progress", "\"progressToken\":7");

      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
      List<String> events = List.of(response.body().split("\n\n"));
      assertThat(events).hasSize(3).allMatch(e -> e.startsWith("event: message\ndata: {"));
      assertThat(events.get(0))
          .contains("notifications/progress")
          .contains("\"progressToken\":7,\"progress\":1.0");
      assertThat(events.get(1))
          .contains("notifications/progress")
          .contains("\"progressToken\":7,\"progress\":2.0");
      assertThat(events.get(2)).contains("\"result\"").contains("\"uninterrupted\"");
      assertWrittenOnlyOnContainerThreads();
    }
  }
}
