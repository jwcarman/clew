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
package org.jwcarman.clew.stdio.it;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs {@link StdioTestApp} as a subprocess, with the test JVM's {@code java} and classpath or,
 * when the system property {@code clew.stdio.binary} names one, as a native image, and talks to it
 * over its real standard input and output, reading standard error on the side.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioProcessIT {

  /** Strict about trailing tokens, so a line with junk after its object fails to parse. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

  private static final Duration DEADLINE = Duration.ofSeconds(60);
  private static final String TASKS = "io.modelcontextprotocol/tasks";

  /**
   * Names a native image of {@link StdioTestApp} to launch instead of {@code java}. The {@code
   * native} profile sets it. It takes the image CI builds: an image built with GraalVM's Warn
   * reporting prints its reports on standard output before the guard runs.
   */
  private static final String BINARY = "clew.stdio.binary";

  private final List<Server> servers = new ArrayList<>();

  /** Ends every server's input and checks its whole standard output, whatever the test did. */
  @AfterEach
  void stopServers() {
    try {
      for (Server server : servers) {
        server.closeInput();
        assertThat(server.awaitExit()).isZero();
      }
    } finally {
      servers.forEach(Server::kill);
    }
  }

  private Server start(String... args) {
    Server server = new Server(args);
    servers.add(server);
    return server;
  }

  /** A {@code tools/call} or other request, with the protocol version and capabilities. */
  private static String request(int id, String method, ObjectNode params, ObjectNode capabilities) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.set("io.modelcontextprotocol/clientCapabilities", capabilities);
    meta.put("progressToken", "progress-" + id);
    ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
    message.put("method", method);
    message.set("params", params);
    return message.toString();
  }

  private static String request(int id, String method, ObjectNode params) {
    return request(id, method, params, JSON.createObjectNode());
  }

  private static String call(int id, String tool, ObjectNode capabilities) {
    return request(id, "tools/call", JSON.createObjectNode().put("name", tool), capabilities);
  }

  private static String call(int id, String tool) {
    return call(id, tool, JSON.createObjectNode());
  }

  private static ObjectNode capabilities(Consumer<ObjectNode> declare) {
    ObjectNode capabilities = JSON.createObjectNode();
    declare.accept(capabilities);
    return capabilities;
  }

  private static String text(JsonNode result) {
    return result.at("/content/0/text").asString();
  }

  @Nested
  class Protocol {

    @Test
    void server_discover_answers() {
      Server server = start();

      server.send(request(1, "server/discover", JSON.createObjectNode()));

      JsonNode result = server.result(1);
      assertThat(result.path("capabilities").has("tools")).isTrue();
      assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
          .isEqualTo("clew-server");
    }

    @Test
    void tools_call_with_progress() {
      Server server = start();

      server.send(call(1, "countdown"));

      List<JsonNode> progress = new ArrayList<>();
      JsonNode response = server.response(1, progress::add);
      assertThat(progress)
          .hasSize(3)
          .allSatisfy(
              n -> assertThat(n.at("/params/progressToken").asString()).isEqualTo("progress-1"));
      assertThat(progress)
          .extracting(n -> n.at("/params/progress").asInt())
          .containsExactly(1, 2, 3);
      assertThat(text(response.path("result"))).isEqualTo("Lift-off");
    }

    @Test
    void an_elicitation_round_trip_with_request_state() {
      Server server = start();
      ObjectNode elicits = capabilities(c -> c.putObject("elicitation"));

      server.send(call(1, "ask", elicits));
      JsonNode asked = server.result(1);
      assertThat(asked.path("resultType").asString()).isEqualTo("input_required");
      assertThat(asked.at("/inputRequests/who/method").asString()).isEqualTo("elicitation/create");

      ObjectNode retry = JSON.createObjectNode().put("name", "ask");
      retry.put("requestState", asked.path("requestState").asString());
      retry
          .putObject("inputResponses")
          .putObject("who")
          .put("action", "accept")
          .putObject("content")
          .put("name", "Ada");
      server.send(request(2, "tools/call", retry, elicits));

      assertThat(text(server.result(2))).isEqualTo("Hello, Ada");
    }

    @Test
    void a_task_is_created_polled_and_completed() {
      Server server = start();
      ObjectNode tasks = capabilities(c -> c.putObject("extensions").putObject(TASKS));

      server.send(call(1, "compute", tasks));
      JsonNode created = server.result(1);
      assertThat(created.path("resultType").asString()).isEqualTo("task");
      String taskId = created.path("taskId").asString();

      Instant deadline = Instant.now().plus(DEADLINE);
      JsonNode task = created;
      int id = 2;
      while (!task.path("status").asString().equals("completed")
          && Instant.now().isBefore(deadline)) {
        server.send(request(id, "tasks/get", JSON.createObjectNode().put("taskId", taskId), tasks));
        task = server.result(id);
        id++;
      }

      assertThat(task.path("status").asString()).isEqualTo("completed");
      assertThat(text(task.path("result"))).isEqualTo("Computed 42");
    }
  }

  /** Methods that return a Spring {@code Resource}, whose files must be in a native image. */
  @Nested
  class Files {

    private static String read(int id, String uri) {
      return request(id, "resources/read", JSON.createObjectNode().put("uri", uri));
    }

    @Test
    void a_text_file_is_read_as_text() {
      Server server = start();

      server.send(read(1, "file:///guide.md"));

      JsonNode contents = server.result(1).at("/contents/0");
      assertThat(contents.path("text").asString()).isEqualTo("# Guide é\n");
      assertThat(contents.path("mimeType").asString()).isEqualTo("text/markdown");
    }

    @Test
    void a_binary_file_is_read_as_a_blob() {
      Server server = start();

      server.send(read(1, "file:///dot.png"));

      JsonNode contents = server.result(1).at("/contents/0");
      assertThat(contents.path("blob").asString()).isEqualTo("iVBORw0KGgr/AA==");
      assertThat(contents.path("mimeType").asString()).isEqualTo("image/png");
    }

    @Test
    void bytes_in_memory_are_read_as_text() {
      Server server = start();

      server.send(read(1, "file:///note"));

      assertThat(server.result(1).at("/contents/0/text").asString()).isEqualTo("in memory");
    }

    @Test
    void a_template_reads_the_file_it_names_and_refuses_a_missing_one() {
      Server server = start();

      server.send(read(1, "file:///any/guide.md"));
      assertThat(server.result(1).at("/contents/0/text").asString()).isEqualTo("# Guide é\n");
      server.send(read(2, "file:///any/none.md"));

      assertThat(server.response(2, _ -> {}).at("/error/message").asString())
          .contains("Resource not found");
    }
  }

  @Nested
  class Streams {

    @Test
    void stdout_carries_only_protocol_messages() {
      Server server = start();

      server.send(call(1, "chatty"));
      assertThat(text(server.result(1))).isEqualTo("printed");
      server.send(call(2, "countdown"));
      server.result(2);
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout()).isNotEmpty();
      assertThat(server.stderr())
          .contains("hello from a careless library")
          .contains("Started StdioTestApp")
          .contains("· stdio");
    }
  }

  /** Event streams, which share standard output with everything else. */
  @Nested
  class Events {

    private static final String SUBSCRIPTION =
        "/params/_meta/io.modelcontextprotocol~1subscriptionId";

    private final List<JsonNode> notifications = new ArrayList<>();

    private static String subscribe(int id, String method, String cursor) {
      return request(
          id, method, JSON.createObjectNode().put("name", "bell_rang").put("cursor", cursor));
    }

    private static String cancel(int id) {
      ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0");
      message.put("method", "notifications/cancelled").putObject("params").put("requestId", id);
      return message.toString();
    }

    private void open(Server server, int id) {
      server.send(subscribe(id, "events/stream", null));
      JsonNode active = server.next();
      assertThat(active.path("method").asString()).isEqualTo("notifications/events/active");
      assertThat(active.at(SUBSCRIPTION).asInt()).isEqualTo(id);
    }

    /** Rings the bell, and waits until its answer and this many events have come. */
    private void ring(Server server, int id, int events) {
      int expected = notifications.size() + events;
      server.send(call(id, "ring"));
      assertThat(text(server.response(id, notifications::add).path("result"))).isEqualTo("ding");
      while (notifications.size() < expected) {
        notifications.add(server.next());
      }
    }

    private List<Integer> subscriptions() {
      return notifications.stream().map(message -> message.at(SUBSCRIPTION).asInt()).toList();
    }

    @Test
    void a_cancel_ends_only_the_stream_it_names() {
      Server server = start("--clew.events.push.read-interval=20ms");
      open(server, 1);
      open(server, 2);

      ring(server, 3, 2);
      server.send(cancel(1));
      ring(server, 4, 1);
      ring(server, 5, 1);

      assertThat(subscriptions()).hasSize(4).containsOnlyOnce(1).endsWith(2, 2);
    }

    @Test
    void a_cancel_right_behind_its_stream_ends_it() {
      Server server = start("--clew.events.push.read-interval=20ms");
      open(server, 1);

      server.send(subscribe(2, "events/stream", null));
      server.send(cancel(2));
      ring(server, 3, 1);
      ring(server, 4, 1);

      assertThat(notifications)
          .filteredOn(message -> message.path("method").asString().endsWith("/event"))
          .noneMatch(message -> message.at(SUBSCRIPTION).asInt() == 2);
    }

    @Test
    void a_cancel_of_a_tool_call_is_ignored() {
      Server server = start();

      server.send(call(1, "listen"));
      server.send(cancel(1));
      server.send(call(2, "ring"));

      List<JsonNode> answers = List.of(server.next(), server.next());
      assertThat(answers)
          .extracting(answer -> answer.at("/result/content/0/text").asString())
          .containsExactlyInAnyOrder("heard", "ding");
    }

    @Test
    void a_client_goes_from_poll_to_stream_and_back() {
      Server server = start("--clew.events.push.read-interval=20ms");
      server.send(subscribe(1, "events/poll", null));
      String start = server.result(1).path("cursor").asString();
      ring(server, 2, 0);

      server.send(subscribe(3, "events/stream", start));
      assertThat(server.next().path("method").asString()).isEqualTo("notifications/events/active");
      JsonNode pushed = server.next();
      assertThat(pushed.path("method").asString()).isEqualTo("notifications/events/event");
      server.send(cancel(3));
      ring(server, 4, 0);

      server.send(subscribe(5, "events/poll", pushed.at("/params/cursor").asString()));
      assertThat(server.result(5).path("events")).hasSize(1);
    }

    @Test
    void the_end_of_input_does_not_wait_for_streams() {
      Server server = start("--clew.stdio.shutdown-grace=50s");
      open(server, 1);
      Instant ended = Instant.now();

      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(Duration.between(ended, Instant.now())).isLessThan(Duration.ofSeconds(20));
    }
  }

  @Nested
  class Shutdown {

    @Test
    void a_piped_request_is_answered_then_the_process_exits() {
      Server server = start();

      server.send(request(1, "server/discover", JSON.createObjectNode()));
      server.closeInput();

      assertThat(server.result(1).has("capabilities")).isTrue();
      assertThat(server.awaitExit()).isZero();
      assertThat(server.stderr())
          .contains("· stdio")
          .doesNotContain("Tomcat")
          .doesNotContain("ServletWebServerApplicationContext");
    }

    @Test
    void a_blocked_call_is_cut_off_at_the_grace() {
      Server server = start("--clew.stdio.shutdown-grace=1s");

      server.send(call(1, "block"));
      JsonNode progress = server.next();
      assertThat(progress.path("method").asString()).isEqualTo("notifications/progress");
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout()).noneSatisfy(line -> assertThat(line).contains("\"id\":1"));
      assertThat(server.stderr()).contains("Cancelled request");
    }
  }

  /**
   * One server subprocess, its pipes and the threads that read them. Standard output is read as
   * bytes and split on line feeds only; each line must be strict UTF-8 holding exactly one JSON-RPC
   * 2.0 object, with no carriage return, byte order mark or other control character.
   */
  private static final class Server {

    private final String executable;
    private final Process process;
    private final OutputStream stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private final List<String> stdout = new ArrayList<>();
    private final List<String> violations = new ArrayList<>();
    private final StringBuilder stderr = new StringBuilder();
    private final Thread stdoutReader;
    private final Thread stderrReader;

    Server(String... args) {
      List<String> command = new ArrayList<>();
      String binary = System.getProperty(BINARY);
      if (binary != null) {
        command.add(binary);
      } else {
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-XX:TieredStopAtLevel=1");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(StdioTestApp.class.getName());
      }
      executable = command.getFirst();
      command.addAll(List.of(args));
      try {
        process = new ProcessBuilder(command).start();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      checkLaunched();
      stdin = process.getOutputStream();
      InputStream out = process.getInputStream();
      stdoutReader = Thread.ofPlatform().daemon().start(() -> readStdout(out));
      stderrReader = read(process.getErrorStream(), this::stderrLine);
    }

    /** Reads standard output as bytes, one line per line feed. */
    private void readStdout(InputStream stream) {
      ByteArrayOutputStream line = new ByteArrayOutputStream();
      try (stream) {
        int b;
        while ((b = stream.read()) != -1) {
          if (b == '\n') {
            stdoutLine(line.toByteArray());
            line.reset();
          } else {
            line.write(b);
          }
        }
      } catch (IOException _) {
        // The process was killed; its pipes are gone.
      }
      if (line.size() > 0) {
        violation("bytes after the last line feed: " + new String(line.toByteArray(), UTF_8));
      }
    }

    private void stdoutLine(byte[] bytes) {
      String line = decode(bytes);
      synchronized (this) {
        stdout.add(line);
        lines.add(line);
      }
    }

    /** Decodes a line as strict UTF-8, recording what is wrong with it. */
    private String decode(byte[] bytes) {
      try {
        String line =
            UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        problem(line).ifPresent(p -> violation(p + ": " + line));
        return line;
      } catch (CharacterCodingException e) {
        String line = new String(bytes, UTF_8);
        violation("not UTF-8 (" + e.getMessage() + "): " + line);
        return line;
      }
    }

    /** Returns what is wrong with a line of standard output, if anything. */
    private static Optional<String> problem(String line) {
      if (line.isEmpty()) {
        return Optional.of("an empty line");
      }
      if (line.chars().anyMatch(c -> c == '\uFEFF' || Character.isISOControl(c))) {
        return Optional.of("a carriage return, byte order mark or control character");
      }
      if (!line.equals(line.strip())) {
        return Optional.of("whitespace around the message");
      }
      try {
        JsonNode message = JSON.readTree(line);
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asString())) {
          return Optional.of("not a JSON-RPC 2.0 object");
        }
        return Optional.empty();
      } catch (JacksonException e) {
        return Optional.of("not exactly one JSON value (" + e.getOriginalMessage() + ")");
      }
    }

    private synchronized void violation(String violation) {
      violations.add(violation);
    }

    /**
     * Checks that the process under test is the one launched: the image when {@code
     * clew.stdio.binary} is set, else {@code java}. {@code start()} returns after the exec, and the
     * server waits for its input, so it is still running here.
     */
    private void checkLaunched() {
      assertThat(process.info().command())
          .as("the process under test")
          .hasValueSatisfying(c -> assertThat(realPath(c)).isEqualTo(realPath(executable)));
    }

    private static Path realPath(String file) {
      try {
        return Path.of(file).toRealPath();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    private static Thread read(InputStream stream, Consumer<String> sink) {
      return Thread.ofPlatform()
          .daemon()
          .start(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, UTF_8))) {
              String line;
              while ((line = reader.readLine()) != null) {
                sink.accept(line);
              }
            } catch (IOException _) {
              // The process was killed; its pipes are gone.
            }
          });
    }

    private synchronized void stderrLine(String line) {
      stderr.append(line).append('\n');
    }

    synchronized List<String> stdout() {
      return List.copyOf(stdout);
    }

    synchronized List<String> violations() {
      return List.copyOf(violations);
    }

    synchronized String stderr() {
      return stderr.toString();
    }

    void send(String line) {
      try {
        stdin.write((line + "\n").getBytes(UTF_8));
        stdin.flush();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    void closeInput() {
      try {
        stdin.close();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    /** Returns the next stdout line, parsed; fails if none comes before the deadline. */
    JsonNode next() {
      try {
        String line = lines.poll(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(line).as("a line on stdout; stderr:%n%s", stderr()).isNotNull();
        return JSON.readTree(line);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    /** Returns the response to request {@code id}, handing each notification before it on. */
    JsonNode response(int id, Consumer<JsonNode> notifications) {
      while (true) {
        JsonNode message = next();
        if (message.has("method")) {
          notifications.accept(message);
        } else {
          assertThat(message.path("id").asInt()).isEqualTo(id);
          return message;
        }
      }
    }

    /** Returns the result of request {@code id}, which must not be an error. */
    JsonNode result(int id) {
      JsonNode response = response(id, _ -> {});
      assertThat(response.has("error")).as(response.toString()).isFalse();
      return response.path("result");
    }

    /** Waits for the process to exit, and for its output to be read; returns its exit code. */
    int awaitExit() {
      try {
        assertThat(process.waitFor(DEADLINE.toMillis(), TimeUnit.MILLISECONDS))
            .as("the server exits; stderr:%n%s", stderr())
            .isTrue();
        stdoutReader.join(DEADLINE);
        stderrReader.join(DEADLINE);
        assertThat(violations()).as("standard output carries only JSON-RPC lines").isEmpty();
        return process.exitValue();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    void kill() {
      process.destroyForcibly();
    }
  }
}
