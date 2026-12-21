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

package org.jwcarman.clew.examples.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import tools.jackson.databind.JsonNode;

/**
 * The repackaged boot jar, run as a user runs it: {@code trip-planning} sits in the jar's own
 * {@code BOOT-INF/classes/skills/}, and the default location finds it there.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillsBootJarIT {

  private static final Pattern STARTED = Pattern.compile("Tomcat started on port (\\d+)");
  private static final Pattern BOOT_JAR = Pattern.compile("example-skills-.*\\.jar");
  private static final Duration STARTUP = Duration.ofSeconds(60);
  private static final Duration SHUTDOWN = Duration.ofSeconds(10);
  private static final String SKILL = "skill://trip-planning/SKILL.md";

  @TempDir private Path temp;

  private Process process;

  @AfterEach
  void stopApp() {
    if (process == null) {
      return;
    }
    process.destroy();
    try {
      await().atMost(SHUTDOWN).until(() -> !process.isAlive());
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void serves_trip_planning_from_boot_inf_classes() {
    Path log = temp.resolve("app.log");

    int port = start(log);

    assertThat(skillUris(port)).containsExactly(SKILL);
    assertThat(lineWith(log, "Skill 'trip-planning' from")).contains("BOOT-INF/classes");
  }

  /** Starts the boot jar on a random port with a replay key, and returns the port once up. */
  private int start(Path log) {
    List<String> command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-jar",
            bootJar().toString(),
            "--server.port=0",
            "--" + TestKeys.REPLAY_KEY_PROPERTY + "=" + TestKeys.REPLAY_KEY);
    try {
      process =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return await()
        .atMost(STARTUP)
        .failFast("The app exited before Tomcat started; see " + log, () -> !process.isAlive())
        .until(() -> port(log), OptionalInt::isPresent)
        .getAsInt();
  }

  private static OptionalInt port(Path log) {
    Matcher matcher = STARTED.matcher(read(log));
    return matcher.find()
        ? OptionalInt.of(Integer.parseInt(matcher.group(1)))
        : OptionalInt.empty();
  }

  private static List<String> skillUris(int port) {
    JsonNode result =
        new McpTestClient(URI.create("http://localhost:" + port + "/mcp")).listSkills().result();
    List<String> uris = new ArrayList<>();
    result.path("skills").forEach(skill -> uris.add(skill.path("uri").asString()));
    return uris;
  }

  /** The first line of {@code log} that contains {@code text}. */
  private static String lineWith(Path log, String text) {
    return read(log)
        .lines()
        .filter(line -> line.contains(text))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No line with '" + text + "' in " + log));
  }

  private static String read(Path log) {
    try {
      return Files.readString(log, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The one repackaged boot jar the build left in {@code target}. */
  private static Path bootJar() {
    try (Stream<Path> files = Files.list(Path.of("target"))) {
      List<Path> jars =
          files.filter(file -> BOOT_JAR.matcher(file.getFileName().toString()).matches()).toList();
      assertThat(jars).as("the boot jar in target").hasSize(1);
      return jars.getFirst().toAbsolutePath();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
