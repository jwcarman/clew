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

package org.jwcarman.clew.examples.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * The Trailhead server as a subprocess, the way an MCP client launches it: its pipes, and a thread
 * for each of standard output and standard error. Responses are kept by {@code id}, because the
 * server runs requests concurrently and may answer them in any order.
 */
final class StdioServer {

  static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Duration DEADLINE = Duration.ofSeconds(60);

  private static final String REPLAY_KEY = randomKey();

  private final Process process;
  private final OutputStream stdin;
  private final Map<Integer, JsonNode> responses = new ConcurrentHashMap<>();
  private final List<String> stdout = new ArrayList<>();
  private final StringBuilder stderr = new StringBuilder();
  private final AtomicReference<IOException> readFailure = new AtomicReference<>();
  private final Thread stdoutReader;
  private final Thread stderrReader;
  private volatile boolean killed;

  /** Runs the app from the test JVM's own classpath, so no jar has to be built first. */
  static StdioServer onClasspath() {
    return new StdioServer(
        "-cp", System.getProperty("java.class.path"), TrailheadStdioApp.class.getName());
  }

  /** Runs a packaged jar, as the README's command does. */
  static StdioServer ofJar(Path jar) {
    return new StdioServer("-jar", jar.toString());
  }

  private StdioServer(String... launch) {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    // The JVM flags the README gives to every client.
    command.add("-Xlog:disable");
    command.add("-Xlog:all=warning:stderr");
    command.addAll(List.of(launch));
    ProcessBuilder builder = new ProcessBuilder(command);
    // CLEW_REPLAY_ACTIVEKEY is clew.replay.active-key: an environment variable stays out of the
    // process list, and the key is random for each test JVM, so none is committed.
    builder.environment().put("CLEW_REPLAY_ACTIVEKEY", REPLAY_KEY);
    try {
      process = builder.start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    stdin = process.getOutputStream();
    stdoutReader = read(process.getInputStream(), this::stdoutLine);
    stderrReader = read(process.getErrorStream(), this::stderrLine);
  }

  private Thread read(InputStream stream, Consumer<String> sink) {
    return Thread.ofPlatform()
        .daemon()
        .start(() -> {
          try (BufferedReader reader =
              new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
              sink.accept(line);
            }
          } catch (IOException e) {
            if (!killed) {
              readFailure.set(e);
            }
          }
        });
  }

  private static String randomKey() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }

  /** Parses a line of standard output; a line that is not JSON is the missing node. */
  static JsonNode parse(String line) {
    try {
      return JSON.readTree(line);
    } catch (JacksonException _) {
      return MissingNode.getInstance();
    }
  }

  /** Keeps every line, so a stray non-JSON one is reported by the test rather than lost. */
  private synchronized void stdoutLine(String line) {
    stdout.add(line);
    JsonNode message = parse(line);
    if (message.has("id")) {
      responses.put(message.path("id").asInt(), message);
    }
  }

  private synchronized void stderrLine(String line) {
    stderr.append(line).append('\n');
  }

  synchronized List<String> stdout() {
    return List.copyOf(stdout);
  }

  synchronized String stderr() {
    return stderr.toString();
  }

  boolean alive() {
    return process.isAlive();
  }

  void send(String line) {
    try {
      stdin.write((line + "\n").getBytes(StandardCharsets.UTF_8));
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

  /** Waits for the response with this {@code id}, whatever order the responses arrive in. */
  JsonNode response(int id) {
    await()
        .atMost(DEADLINE)
        .failFast("a pipe failed", () -> readFailure.get() != null)
        .untilAsserted(() ->
            assertThat(responses)
                .as("a response to %d; stderr:%n%s", id, stderr())
                .containsKey(id));
    return responses.get(id);
  }

  /** Returns the result of request {@code id}, which must not be an error. */
  JsonNode result(int id) {
    JsonNode response = response(id);
    assertThat(response.has("error")).as(response.toString()).isFalse();
    return response.path("result");
  }

  /** Waits for the process to exit and its output to be read; returns its exit code. */
  int awaitExit() {
    try {
      assertThat(process.waitFor(DEADLINE.toMillis(), TimeUnit.MILLISECONDS))
          .as("the server exits; stderr:%n%s", stderr())
          .isTrue();
      stdoutReader.join(DEADLINE);
      stderrReader.join(DEADLINE);
      assertThat(readFailure.get()).as("a pipe read failed").isNull();
      return process.exitValue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  void kill() {
    killed = true;
    process.destroyForcibly();
  }
}
