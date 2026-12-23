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

import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.event.ClewEvent;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * The server {@code StdioProcessIT} launches as a subprocess, on the JVM or as a native image: the
 * stdio starter, a few tools, one of which logs to the console on purpose, a few resources, and an
 * event. It is a main class so Spring AOT can process it; the module is not published.
 */
@SpringBootApplication
@RegisterReflectionForBinding(StdioTestApp.Name.class) // elicited only in a handler body
@ImportRuntimeHints(StdioTestApp.FileHints.class)
public class StdioTestApp {

  /** What {@code ask} asks for. */
  public record Name(String name) {}

  /** Starts the server on standard input and output. */
  public static void main(String[] args) {
    SpringApplication.run(StdioTestApp.class, args);
  }

  @Bean
  Tools tools(ApplicationEventPublisher publisher) {
    return new Tools(publisher);
  }

  @Bean
  Files files() {
    return new Files();
  }

  /** Puts the files that {@link Files} returns into a native image, as an application must. */
  static class FileHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      hints.resources().registerPattern("files/*");
    }
  }

  /** The resources the tests read, each returned as a Spring {@link Resource}. */
  public static class Files {

    @ClewResource(uri = "file:///guide.md", name = "guide", description = "A text file")
    public Resource guide() {
      return new ClassPathResource("files/guide.md");
    }

    @ClewResource(uri = "file:///dot.png", name = "dot", description = "A binary file")
    public ClassPathResource dot() {
      return new ClassPathResource("files/dot.png");
    }

    @ClewResource(uri = "file:///note", name = "note", description = "Text held in memory")
    public ByteArrayResource note() {
      return new ByteArrayResource("in memory".getBytes(StandardCharsets.UTF_8));
    }

    @ClewResourceTemplate(uriTemplate = "file:///any/{name}", name = "any", description = "Any")
    public Resource any(@Schema(description = "The file's name") String name) {
      return new ClassPathResource("files/" + name);
    }
  }

  /** The event that {@code ring} publishes. */
  @ClewEvent(name = "bell_rang", description = "Somebody rang the bell")
  public record BellRang(String by) {}

  /** The tools the tests call. */
  public static class Tools {

    private static final Logger LOG = LoggerFactory.getLogger(Tools.class);

    private final ApplicationEventPublisher publisher;
    private final CountDownLatch rung = new CountDownLatch(1);

    Tools(ApplicationEventPublisher publisher) {
      this.publisher = publisher;
    }

    @ClewTool(description = "Rings the bell")
    public String ring() {
      publisher.publishEvent(new BellRang("a client"));
      rung.countDown();
      return "ding";
    }

    @ClewTool(description = "Waits until the bell has rung")
    public String listen() throws InterruptedException {
      rung.await();
      return "heard";
    }

    @ClewTool(description = "Reports three steps of progress")
    public String countdown(ClewToolContext ctx) {
      for (int step = 1; step <= 3; step++) {
        ctx.progress(Progress.of(step).withTotal(3));
      }
      return "Lift-off";
    }

    @ClewTool(description = "Asks for a name and greets it")
    public String ask(ClewToolContext ctx) {
      return "Hello, " + ctx.elicit("who", "Who are you?", Name.class).orElseThrow().name();
    }

    @ClewTool(description = "Computes a number as a task")
    @ClewTask
    public String compute(ClewToolContext ctx) {
      return "Computed " + ctx.step("compute", Integer.class, () -> 42);
    }

    @ClewTool(description = "Logs to the console, as a careless library might")
    public String chatty() {
      LOG.info("hello from a careless library");
      return "printed";
    }

    @ClewTool(description = "Reports progress once, then blocks until it is interrupted")
    public String block(ClewToolContext ctx) throws InterruptedException {
      ctx.progress(Progress.of(1));
      new CountDownLatch(1).await();
      return "unreachable";
    }
  }
}
