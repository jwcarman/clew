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
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.events.EventBeanResolver;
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
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.javapoet.ClassName;
import org.springframework.mock.env.MockEnvironment;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEventsAotProcessorTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  @TempDir Path dir;

  public record Offset(long position) {}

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

  /** A source that leaves its cursor type to whoever declares the bean. */
  public static class AnySource<C> implements ClewEventSource<IncidentOpened, ByTeam, C> {
    @Override
    public C head(ByTeam subscription, ClewEventContext ctx) {
      return null;
    }

    @Override
    public ClewEventPage<IncidentOpened, C> read(
        C after, ByTeam subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** Public, as its generated bean definitions are loaded by another class loader. */
  @Configuration(proxyBeanMethods = false)
  public static class Declared {
    @Bean
    public ClewEventAccess<IncidentOpened, ByTeam> lambda() {
      return (subscription, ctx) -> true;
    }

    @Bean
    public AnySource<List<Offset>> generic() {
      return new AnySource<>();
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
    AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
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
    ClassName initializer = process(new RuntimeHints(), true);

    try (URLClassLoader compiled = compile()) {
      assertThat(EventRecordScanner.scan(started(compiled, initializer)))
          .extracting(Class::getName)
          .containsExactlyElementsOf(EVENTS);
    }
  }

  @Test
  void lambda_and_generic_bean_methods_keep_their_types() throws Exception {
    RuntimeHints hints = new RuntimeHints();
    ClassName initializer = process(hints, true, Declared.class);

    assertThat(hints)
        .matches(REFLECTION.onType(Offset.class))
        .matches(REFLECTION.onType(AnySource.class));
    try (URLClassLoader compiled = compile()) {
      ConfigurableListableBeanFactory beans = started(compiled, initializer);

      assertThat(
              EventBeanResolver.declaredType(beans, "lambda", ClewEventAccess.class)
                  .resolveGenerics())
          .containsExactly(IncidentOpened.class, ByTeam.class);
      assertThat(
              EventBeanResolver.cursorType(
                      EventBeanResolver.declaredType(beans, "generic", ClewEventSource.class))
                  .getTypeName())
          .isEqualTo("java.util.List<" + Offset.class.getName() + ">");
      assertThat(beans.getBean("generic")).isInstanceOf(AnySource.class);
    }
  }

  /** The bean factory that the compiled code sets up. */
  private static ConfigurableListableBeanFactory started(
      ClassLoader compiled, ClassName initializer) throws ReflectiveOperationException {
    GenericApplicationContext started = new GenericApplicationContext();
    Class<?> generated = compiled.loadClass(initializer.reflectionName());
    generated
        .getMethod("initialize", GenericApplicationContext.class)
        .invoke(generated.getConstructor().newInstance(), started);
    return started.getBeanFactory();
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

  static class AnyPredicate implements ClewEventPredicate<IncidentOpened, ByTeam> {
    @Override
    public boolean accepts(IncidentOpened event, ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  @Test
  void predicate_and_source_methods_are_found_for_the_security_check() throws Exception {
    RuntimeHints hints = new RuntimeHints();
    process(hints, true, AnyPredicate.class, IncidentSource.class);

    assertThat(hints)
        .matches(
            REFLECTION.onMethodInvocation(
                AnyPredicate.class.getDeclaredMethod(
                    "accepts", IncidentOpened.class, ByTeam.class, ClewEventContext.class)))
        .matches(
            REFLECTION.onMethodInvocation(
                IncidentSource.class.getDeclaredMethod(
                    "head", ByTeam.class, ClewEventContext.class)))
        .matches(
            REFLECTION.onMethodInvocation(
                IncidentSource.class.getDeclaredMethod(
                    "read", List.class, ByTeam.class, ClewEventReadContext.class)));
  }

  @Test
  void with_events_off_nothing_is_recorded() throws IOException {
    RuntimeHints hints = new RuntimeHints();
    process(hints, false, TeamAccess.class, IncidentSource.class);

    assertThat(hints)
        .doesNotMatch(REFLECTION.onType(ByTeam.class))
        .doesNotMatch(REFLECTION.onType(IncidentOpened.class));
    assertThat(sources())
        .isNotEmpty()
        .noneSatisfy(source -> assertThat(source).content().contains("RecordedEvents"));
  }

  @Test
  void an_application_without_events_gets_nothing() {
    MockEnvironment environment = new MockEnvironment().withProperty("clew.events.enabled", "true");
    GenericApplicationContext context = new GenericApplicationContext();
    context
        .getBeanFactory()
        .registerSingleton(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME, environment);

    assertThat(new ClewEventsAotProcessor().processAheadOfTime(context.getBeanFactory())).isNull();
  }

  private List<Path> sources() throws IOException {
    try (Stream<Path> walk = Files.walk(dir.resolve(Kind.SOURCE.name()))) {
      return walk.filter(file -> file.toString().endsWith(".java")).toList();
    }
  }

  private URLClassLoader compile() throws IOException {
    Path classes = dir.resolve("compiled");
    List<String> arguments =
        Stream.concat(
                Stream.of(
                    "-proc:none",
                    "-d",
                    classes.toString(),
                    "-cp",
                    System.getProperty("java.class.path")),
                sources().stream().map(Path::toString))
            .toList();
    int failed =
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, arguments.toArray(String[]::new));
    assertThat(failed).isZero();
    return new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
  }
}
