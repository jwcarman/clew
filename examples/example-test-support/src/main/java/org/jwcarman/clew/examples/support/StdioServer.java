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

package org.jwcarman.clew.examples.support;

import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.awaitility.core.ConditionTimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * An MCP server over stdio as a subprocess, the way a client launches it: its pipes, and a thread
 * for each of standard output and standard error. Responses are kept by {@code id}, because the
 * server runs requests concurrently and may answer them in any order.
 */
public final class StdioServer {

  /** The mapper for the requests a test writes and the lines it reads. */
  public static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Duration DEADLINE = Duration.ofSeconds(60);
  private static final Duration KILL_WAIT = Duration.ofSeconds(5);

  private final Process process;
  private final OutputStream stdin;
  private final Map<Integer, JsonNode> responses = new ConcurrentHashMap<>();
  private final List<String> stdout = new ArrayList<>();
  private final StringBuilder stderr = new StringBuilder();
  private final AtomicReference<IOException> readFailure = new AtomicReference<>();
  private final Thread stdoutReader;
  private final Thread stderrReader;
  private volatile boolean killed;

  /**
   * Runs {@code mainClass} from the test JVM's own classpath, so no jar has to be built first. The
   * JVM flags are the ones the stdio docs give to every client.
   *
   * @param mainClass the application's main class
   * @param env environment variables for the process, which may be empty
   */
  public static StdioServer onClasspath(Class<?> mainClass, Map<String, String> env) {
    return command(
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xlog:disable",
            "-Xlog:all=warning:stderr",
            "-cp",
            System.getProperty("java.class.path"),
            mainClass.getName()),
        env);
  }

  /**
   * Runs any command line that serves MCP over its standard input and output, such as a native
   * binary or {@code docker run -i --rm <image>}.
   *
   * @param command the program and its arguments
   * @param env environment variables for the process, which may be empty
   */
  public static StdioServer command(List<String> command, Map<String, String> env) {
    return new StdioServer(command, env);
  }

  private StdioServer(List<String> command, Map<String, String> env) {
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.environment().putAll(env);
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

  /** Parses a line of standard output; a line that is not JSON is the missing node. */
  public static JsonNode parse(String line) {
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

  public synchronized List<String> stdout() {
    return List.copyOf(stdout);
  }

  public synchronized String stderr() {
    return stderr.toString();
  }

  public boolean alive() {
    return process.isAlive();
  }

  public void send(String line) {
    try {
      stdin.write((line + "\n").getBytes(StandardCharsets.UTF_8));
      stdin.flush();
    } catch (IOException e) {
      throw new UncheckedIOException("the server is gone; stderr:\n" + stderr(), e);
    }
  }

  public void closeInput() {
    try {
      stdin.close();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Waits for the response with this {@code id}, whatever order the responses arrive in. */
  public JsonNode response(int id) {
    try {
      await()
          .atMost(DEADLINE)
          .failFast("a pipe failed", () -> readFailure.get() != null)
          .until(() -> responses.containsKey(id));
    } catch (ConditionTimeoutException e) {
      throw new AssertionError("no response to %d; stderr:%n%s".formatted(id, stderr()), e);
    }
    return responses.get(id);
  }

  /** Returns the result of request {@code id}, which must not be an error. */
  public JsonNode result(int id) {
    JsonNode response = response(id);
    if (response.has("error")) {
      throw new AssertionError("request %d failed: %s".formatted(id, response));
    }
    return response.path("result");
  }

  /** Waits for the process to exit and its output to be read; returns its exit code. */
  public int awaitExit() {
    try {
      if (!process.waitFor(DEADLINE.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new AssertionError("the server did not exit; stderr:%n%s".formatted(stderr()));
      }
      stdoutReader.join(DEADLINE);
      stderrReader.join(DEADLINE);
      if (readFailure.get() != null) {
        throw new AssertionError("a pipe read failed", readFailure.get());
      }
      return process.exitValue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** Asks the process to stop, as a client or a terminal does: SIGTERM on Unix. */
  public void terminate() {
    process.destroy();
  }

  /** Stops the process and its descendants at once; for a test's cleanup. */
  public void kill() {
    killed = true;
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    process.destroyForcibly();
    try {
      process.waitFor(KILL_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }
}
