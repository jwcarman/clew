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

package org.jwcarman.clew.examples.everything.http;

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
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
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
 * The repackaged boot jar, run as a user runs it: the labyrinth guide lives in everything-core, a
 * library jar nested in the boot jar, and the app serves it because its {@code
 * clew.skills.locations} names the core's folder. A dependency's skills under the default {@code
 * skills/} folder are still ignored, shown with a decoy jar added through {@code loader.path}.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EverythingBootJarIT {

  private static final Pattern STARTED = Pattern.compile("Tomcat started on port (\\d+)");
  private static final Pattern BOOT_JAR = Pattern.compile("example-everything-http-.*\\.jar");
  private static final Duration STARTUP = Duration.ofSeconds(60);
  private static final Duration SHUTDOWN = Duration.ofSeconds(10);
  private static final String GUIDE = "skill://labyrinth-guide/SKILL.md";
  private static final String PROPERTIES_LAUNCHER =
      "org.springframework.boot.loader.launch.PropertiesLauncher";

  @TempDir private Path temp;

  private final List<Process> processes = new ArrayList<>();

  @AfterEach
  void stopApps() {
    processes.forEach(Process::destroy);
    processes.forEach(process -> {
      try {
        await().atMost(SHUTDOWN).until(() -> !process.isAlive());
      } finally {
        process.destroyForcibly();
      }
    });
  }

  @Test
  void serves_the_guide_from_the_core_jar_nested_in_the_boot_jar() {
    Path log = temp.resolve("app.log");

    int port = start(log, List.of("-jar", bootJar().toString()));

    assertThat(skillUris(port)).contains(GUIDE);
    assertThat(lineWith(log, "Skill 'labyrinth-guide' from")).contains("example-everything-core-");
  }

  @Test
  void ignores_a_dependency_jars_skills_under_the_default_location() throws IOException {
    Path decoy = decoyJar();
    Path log = temp.resolve("app.log");

    int port =
        start(
            log,
            List.of(
                "-Dloader.path=" + decoy,
                "-cp",
                bootJar().toString(),
                PROPERTIES_LAUNCHER,
                "--clew.skills.locations=classpath*:labyrinth-skills/,classpath*:skills/"));

    assertThat(skillUris(port)).contains(GUIDE).noneMatch(uri -> uri.contains("decoy"));
    assertThat(lineWith(log, "Ignoring the skills in")).contains(decoy.getFileName().toString());
  }

  /**
   * Starts {@code java} with {@code arguments}, a random port and an encryption key, its output in
   * {@code log}, and returns the port once Tomcat has started.
   */
  private int start(Path log, List<String> arguments) {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(arguments);
    command.add("--server.port=0");
    command.add("--" + TestKeys.ENCRYPTION_KEY_PROPERTY + "=" + TestKeys.ENCRYPTION_KEY);
    Process process;
    try {
      process =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    processes.add(process);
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

  /** A jar holding one skill, decoy, under the default skills/ folder, with directory entries. */
  private Path decoyJar() throws IOException {
    Path jar = temp.resolve("decoy-skills.jar");
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
      out.putNextEntry(new JarEntry("skills/"));
      out.closeEntry();
      out.putNextEntry(new JarEntry("skills/decoy/"));
      out.closeEntry();
      out.putNextEntry(new JarEntry("skills/decoy/SKILL.md"));
      out.write(
          "---\nname: decoy\ndescription: Must not be served.\n---\n\n# Decoy\n"
              .getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return jar;
  }
}
