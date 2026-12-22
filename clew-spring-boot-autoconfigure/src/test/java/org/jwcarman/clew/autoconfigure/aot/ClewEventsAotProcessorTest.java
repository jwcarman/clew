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
package org.jwcarman.clew.autoconfigure.aot;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.events.EventRecordScanner;
import org.jwcarman.clew.autoconfigure.events.RecordedEvents;
import org.jwcarman.clew.autoconfigure.events.app.ByTeam;
import org.jwcarman.clew.autoconfigure.events.app.IncidentOpened;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.FileSystemGeneratedFiles;
import org.springframework.aot.generate.GeneratedFiles.Kind;
import org.springframework.aot.generate.NameGenerator;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.javapoet.ClassName;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEventsAotProcessorTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  @TempDir Path dir;

  record Offset(long position) {}

  interface Contract extends ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    boolean allows(ByTeam subscription, ClewEventContext ctx);
  }

  static class TeamAccess implements Contract {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class IncidentSource implements ClewEventSource<IncidentOpened, ByTeam, List<Offset>> {
    @Override
    public List<Offset> head(ByTeam subscription, ClewEventContext ctx) {
      return List.of();
    }

    @Override
    public ClewEventPage<IncidentOpened, List<Offset>> read(
        List<Offset> after, ByTeam subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** Runs Spring's AOT processing, which finds the processor in {@code aot.factories}. */
  private ClassName process(RuntimeHints hints, boolean enabled, Class<?>... beans) {
    GenericApplicationContext context = new GenericApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(new MapPropertySource("test", Map.of("clew.events.enabled", enabled)));
    context
        .getBeanFactory()
        .registerSingleton(RecordedEvents.BEAN_NAME, new RecordedEvents(EVENTS));
    for (Class<?> bean : beans) {
      context.registerBean(bean);
    }
    DefaultGenerationContext generation =
        new DefaultGenerationContext(
            new NameGenerator(ClassName.get(ClewEventsAotProcessorTest.class)),
            new FileSystemGeneratedFiles(kind -> dir.resolve(kind.name())),
            hints);
    ClassName initializer =
        new ApplicationContextAotGenerator().processAheadOfTime(context, generation);
    generation.writeGeneratedContent();
    return initializer;
  }

  private static final List<String> EVENTS =
      List.of(
          IncidentOpened.class.getName(),
          IncidentOpened.class.getPackageName() + ".Orders$OrderShipped");

  @Test
  void aot_processor_records_event_types() throws Exception {
    ClassName initializer = process(new RuntimeHints(), false);

    GenericApplicationContext started = new GenericApplicationContext();
    try (URLClassLoader compiled = compile()) {
      Class<?> generated = compiled.loadClass(initializer.reflectionName());
      generated
          .getMethod("initialize", GenericApplicationContext.class)
          .invoke(generated.getConstructor().newInstance(), started);

      assertThat(EventRecordScanner.scan(started.getBeanFactory()))
          .extracting(Class::getName)
          .containsExactlyElementsOf(EVENTS);
    }
  }

  @Test
  void event_types_are_bound() {
    RuntimeHints hints = new RuntimeHints();
    process(hints, true, TeamAccess.class, IncidentSource.class);

    assertThat(
            Stream.of(IncidentOpened.class, ByTeam.class, Offset.class)
                .filter(type ->
                    !REFLECTION
                        .onType(type)
                        .withMemberCategories(MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
                        .test(hints)))
        .isEmpty();
    assertThat(hints).matches(REFLECTION.onType(TypeReference.of(EVENTS.getLast())));
  }

  @Test
  void access_methods_are_found_as_handler_methods_are() throws Exception {
    RuntimeHints hints = new RuntimeHints();
    process(hints, true, TeamAccess.class, IncidentSource.class);

    for (Class<?> type : List.of(TeamAccess.class, Contract.class)) {
      assertThat(hints)
          .matches(
              REFLECTION.onMethodInvocation(
                  type.getDeclaredMethod("allows", ByTeam.class, ClewEventContext.class)));
    }
    assertThat(hints).matches(REFLECTION.onType(ClewEventAccess.class));
  }

  @Test
  void disabled_events_get_no_binding_hints() {
    RuntimeHints hints = new RuntimeHints();
    process(hints, false, TeamAccess.class, IncidentSource.class);

    assertThat(hints).doesNotMatch(REFLECTION.onType(ByTeam.class));
  }

  @Test
  void an_application_without_events_gets_nothing() {
    GenericApplicationContext context = new GenericApplicationContext();

    assertThat(new ClewEventsAotProcessor().processAheadOfTime(context.getBeanFactory())).isNull();
  }

  private URLClassLoader compile() throws IOException {
    Path sources = dir.resolve(Kind.SOURCE.name());
    Path classes = dir.resolve("compiled");
    List<String> files;
    try (Stream<Path> walk = Files.walk(sources)) {
      files = walk.map(Path::toString).filter(name -> name.endsWith(".java")).toList();
    }
    List<String> arguments =
        Stream.concat(
                Stream.of(
                    "-proc:none",
                    "-d",
                    classes.toString(),
                    "-cp",
                    System.getProperty("java.class.path")),
                files.stream())
            .toList();
    int failed =
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, arguments.toArray(String[]::new));
    assertThat(failed).isZero();
    return new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
  }
}
