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
package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SpringResourceReturnTest {

  private static final byte[] BINARY = {(byte) 0x89, 'P', 'N', 'G', (byte) 0xff};

  private final JsonMapper json = JsonMapper.builder().build();

  @TempDir Path dir;

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** Files of a directory, by name. */
  public static class Shelf {

    private final Path dir;

    Shelf(Path dir) {
      this.dir = dir;
    }

    @ClewResourceTemplate(uriTemplate = "shelf://{name}", description = "A file")
    public Resource file(@Schema(description = "The file name") String name) {
      return new FileSystemResource(dir.resolve(name));
    }

    @ClewResourceTemplate(
        uriTemplate = "plain://{name}",
        description = "A file, as plain text",
        mimeType = "text/plain")
    public FileSystemResource plain(@Schema(description = "The file name") String name) {
      return new FileSystemResource(dir.resolve(name));
    }
  }

  /** The guide's example: files of a directory and its folders, and nothing outside it. */
  public static class Reports {

    private final Path root;

    Reports(Path root) {
      this.root = root.toAbsolutePath().normalize();
    }

    @ClewResourceTemplate(uriTemplate = "reports://{+path}", description = "A report")
    public Resource report(@Schema(description = "The path of the report") String path) {
      Path file = root.resolve(path).normalize();
      return file.startsWith(root) ? new FileSystemResource(file) : null;
    }
  }

  /** Fixed resources that are not files. */
  public static class Fixed {

    private final AtomicBoolean closed = new AtomicBoolean();

    @ClewResource(uri = "fixed://bytes", description = "Bytes with no name")
    public ByteArrayResource bytes() {
      return new ByteArrayResource("hello".getBytes(StandardCharsets.UTF_8));
    }

    @ClewResource(uri = "fixed://missing", description = "Not on the class path")
    public Resource missing() {
      return new ClassPathResource("no/such/file.txt");
    }

    @ClewResource(uri = "fixed://null", description = "Nothing")
    public Resource nothing() {
      return null;
    }

    @ClewResource(uri = "fixed://broken", description = "Fails while it is read")
    public Resource broken() {
      return new InputStreamResource(
          new FilterInputStream(InputStream.nullInputStream()) {
            @Override
            public int read(byte[] into, int from, int length) throws IOException {
              throw new IOException("the disk is on fire");
            }

            @Override
            public byte[] readAllBytes() throws IOException {
              throw new IOException("the disk is on fire");
            }

            @Override
            public void close() {
              closed.set(true);
            }
          });
    }
  }

  /** A list of files has no URI for each, so it is not a result. */
  public static class Several {
    @ClewResource(uri = "several://files", description = "Files")
    public List<Resource> files() {
      return List.of();
    }
  }

  private JsonRpcResponse read(AssertableApplicationContext context, String uri) {
    AtomicBoolean answered = new AtomicBoolean();
    JsonRpcResponse[] response = new JsonRpcResponse[1];
    context
        .getBean(ClewEngine.class)
        .handle(
            new JsonRpcRequest(
                json.getNodeFactory().numberNode(1),
                "resources/read",
                json.createObjectNode().put("uri", uri)),
            RequestContext.of(
                new RequestMeta(ProtocolVersion.CURRENT, json.createObjectNode(), null)),
            new ResponseSink() {
              @Override
              public void notify(JsonRpcNotification n) {
                // A read sends none.
              }

              @Override
              public void respond(JsonRpcResponse r) {
                answered.set(true);
                response[0] = r;
              }
            });
    assertThat(answered).isTrue();
    return response[0];
  }

  private JsonNode contents(AssertableApplicationContext context, String uri) {
    assertThat(read(context, uri)).isInstanceOf(JsonRpcResult.class);
    JsonNode contents = ((JsonRpcResult) read(context, uri)).result().get("contents");
    assertThat(contents).hasSize(1);
    return contents.get(0);
  }

  private void assertNotFound(AssertableApplicationContext context, String uri) {
    assertThat(read(context, uri))
        .isInstanceOfSatisfying(
            JsonRpcError.class,
            error -> {
              assertThat(error.message()).isEqualTo("Resource not found");
              assertThat(error.data().get("uri").asString()).isEqualTo(uri);
            });
  }

  @Nested
  class A_file {

    @Test
    void of_text_is_text_with_the_type_of_its_name() throws IOException {
      Files.writeString(dir.resolve("notes.md"), "# café");

      runner
          .withBean(Shelf.class, () -> new Shelf(dir))
          .run(context -> {
            JsonNode contents = contents(context, "shelf://notes.md");
            assertThat(contents.get("uri").asString()).isEqualTo("shelf://notes.md");
            assertThat(contents.get("text").asString()).isEqualTo("# café");
            assertThat(contents.get("mimeType").asString()).isEqualTo("text/markdown");
          });
    }

    @Test
    void of_binary_is_a_blob_with_the_type_of_its_name() throws IOException {
      Files.write(dir.resolve("logo.png"), BINARY);

      runner
          .withBean(Shelf.class, () -> new Shelf(dir))
          .run(context -> {
            JsonNode contents = contents(context, "shelf://logo.png");
            assertThat(contents.get("blob").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(BINARY));
            assertThat(contents.get("mimeType").asString()).isEqualTo("image/png");
          });
    }

    @Test
    void has_the_declared_mime_type_if_there_is_one() throws IOException {
      Files.writeString(dir.resolve("notes.md"), "# hi");

      runner
          .withBean(Shelf.class, () -> new Shelf(dir))
          .run(context ->
              assertThat(contents(context, "plain://notes.md").get("mimeType").asString())
                  .isEqualTo("text/plain"));
    }

    @Test
    void that_does_not_exist_is_resource_not_found() {
      runner
          .withBean(Shelf.class, () -> new Shelf(dir))
          .run(context -> assertNotFound(context, "shelf://gone.md"));
    }
  }

  @Test
  void the_guides_example_serves_no_file_outside_its_directory() throws IOException {
    Path reports = Files.createDirectories(dir.resolve("reports/2026"));
    Files.writeString(reports.resolve("q1.txt"), "up");
    Files.writeString(dir.resolve("secret.txt"), "secret");

    runner
        .withBean(Reports.class, () -> new Reports(dir.resolve("reports")))
        .run(context -> {
          assertThat(contents(context, "reports://2026/q1.txt").get("text").asString())
              .isEqualTo("up");
          assertNotFound(context, "reports://../secret.txt");
          assertNotFound(context, "reports://2026/..%2F..%2Fsecret.txt");
          assertNotFound(context, "reports://" + dir.toAbsolutePath() + "/secret.txt");
        });
  }

  @Nested
  class Any_other_spring_resource {

    @Test
    void without_a_name_is_read_too() {
      runner
          .withBean(Fixed.class)
          .run(context -> {
            JsonNode contents = contents(context, "fixed://bytes");
            assertThat(contents.get("text").asString()).isEqualTo("hello");
            assertThat(contents.get("mimeType").asString()).isEqualTo("text/plain");
          });
    }

    @Test
    void missing_or_null_is_resource_not_found() {
      runner
          .withBean(Fixed.class)
          .run(context -> {
            assertNotFound(context, "fixed://missing");
            assertNotFound(context, "fixed://null");
          });
    }

    @Test
    void that_cannot_be_read_is_an_internal_error_that_says_no_more() {
      runner
          .withBean(Fixed.class)
          .run(context -> {
            assertThat(read(context, "fixed://broken"))
                .isInstanceOfSatisfying(
                    JsonRpcError.class,
                    error -> {
                      assertThat(error.message()).isEqualTo("Internal error");
                      assertThat(String.valueOf(error.data())).doesNotContain("fire");
                    });
            assertThat(context.getBean(Fixed.class).closed).isTrue();
          });
    }
  }

  @Test
  void a_list_of_spring_resources_fails_startup_naming_what_a_resource_may_return() {
    runner
        .withBean(Several.class)
        .run(context ->
            assertThat(context)
                .hasFailed()
                .getFailure()
                .hasStackTraceContaining("which a resource cannot return; return String, byte[],")
                .hasStackTraceContaining("a org.springframework.core.io.Resource"));
  }
}
