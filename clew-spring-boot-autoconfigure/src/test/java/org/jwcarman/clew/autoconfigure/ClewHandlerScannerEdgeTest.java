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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.context.support.GenericApplicationContext;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHandlerScannerEdgeTest {

  private static final String GREET = "greet";

  private static final String PROTOTYPE = "prototype";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A tool bean. */
  public static class Greeter {
    @ClewTool(description = "Says hello")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  /** A tool whose schema resource holds a JSON array at its root. */
  public static class RootArraySchema {
    @ClewTool(inputSchema = "schemas/root-array.json", description = "Listed")
    public String listed(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A tool without a description. */
  public static class TrailTools {
    @ClewTool
    public String findTrails(@Schema(description = "The region") String region) {
      return region;
    }
  }

  /** A tool whose description is a placeholder that resolves to nothing. */
  public static class BlankTools {
    @ClewTool(description = "${clew.test.blank:}")
    public String blank() {
      return "";
    }
  }

  /** A tool with an undescribed parameter. */
  public static class ParameterTools {
    @ClewTool(description = "Finds trails")
    public String findTrails(@Schema(description = "The region") String region, int maxMiles) {
      return region + maxMiles;
    }
  }

  /** A query whose components are not all described. */
  public record TrailQuery(@Schema(description = "The region") String region, int maxMiles) {}

  /** A tool that takes an undescribed record component. */
  public static class RecordTools {
    @ClewTool(description = "Finds trails")
    public String findTrails(@Schema(description = "The filters") TrailQuery query) {
      return query.region();
    }
  }

  /** An interface that declares a tool. */
  public interface Echoing {
    @ClewTool(description = "Echo")
    String echo(@Schema(description = "The text") String text);
  }

  /** Repeats the tool annotation of {@link Echoing} on its own method. */
  public static class RepeatingEcho implements Echoing {
    @Override
    @ClewTool(description = "Echo")
    public String echo(@Schema(description = "The text") String text) {
      return text;
    }
  }

  /** Declares a prototype-scoped bean behind a scoped proxy. */
  @Configuration(proxyBeanMethods = false)
  static class ScopedProxyConfig {
    @Bean
    @Scope(value = PROTOTYPE, proxyMode = ScopedProxyMode.TARGET_CLASS)
    Greeter scopedGreeter() {
      return new Greeter();
    }
  }

  private static String messages(Throwable failure) {
    StringBuilder messages = new StringBuilder();
    for (Throwable current = failure; current != null; current = current.getCause()) {
      messages.append(current.getMessage()).append('\n');
    }
    return messages.toString();
  }

  private static List<ILoggingEvent> warnings(Runnable task) {
    return LogCapture.capture(ClewHandlerScanner.class, Level.WARN, task).stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .toList();
  }

  private static void register(
      ConfigurableApplicationContext context, String name, GenericBeanDefinition definition) {
    ((GenericApplicationContext) context).registerBeanDefinition(name, definition);
  }

  /** Registers a bean whose type Spring cannot tell without calling the supplier. */
  private static void registerTypeless(
      ConfigurableApplicationContext context, String scope, AtomicInteger created) {
    GenericBeanDefinition definition = new GenericBeanDefinition();
    definition.setScope(scope);
    definition.setLazyInit(true);
    definition.setInstanceSupplier(() -> {
      created.incrementAndGet();
      return new Greeter();
    });
    register(context, "mystery", definition);
  }

  @Nested
  class Input_schema_resources {

    @Test
    void a_schema_whose_root_is_not_an_object_fails_startup() {
      runner
          .withBean(RootArraySchema.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("'listed'")
                .contains("schemas/root-array.json")
                .contains("must hold a JSON object whose root is \"type\": \"object\"");
          });
    }
  }

  @Nested
  class Descriptions_are_required {

    @Test
    void a_tool_without_a_description_fails_startup_naming_the_fix() {
      runner
          .withBean(TrailTools.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("add description = \"…\" to @ClewTool on TrailTools.findTrails");
          });
    }

    @Test
    void a_description_that_resolves_to_blank_fails_startup_naming_the_fix() {
      runner
          .withBean(BlankTools.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("add description = \"…\" to @ClewTool on BlankTools.blank");
          });
    }

    @Test
    void a_tool_parameter_without_a_description_fails_startup_naming_the_fix() {
      runner
          .withBean(ParameterTools.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains(
                    "add @Schema(description = \"…\") to parameter maxMiles of"
                        + " ParameterTools.findTrails");
          });
    }

    @Test
    void
        a_record_argument_component_without_a_description_fails_startup_naming_record_and_component() {
      runner
          .withBean(RecordTools.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("RecordTools.findTrails")
                .contains(
                    "add @Schema(description = \"…\") to component maxMiles of record TrailQuery");
          });
    }
  }

  @Nested
  class Beans_the_scanner_leaves_alone {

    @Test
    void an_abstract_bean_definition_registers_nothing_and_fails_nothing() {
      runner
          .withInitializer(context -> {
            GenericBeanDefinition definition = new GenericBeanDefinition();
            definition.setBeanClass(Greeter.class);
            definition.setAbstract(true);
            register(context, "abstractGreeter", definition);
          })
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ToolRegistry.class).find(GREET)).isEmpty();
          });
    }

    @Test
    void a_singleton_whose_type_is_unknown_is_not_created_to_find_out() {
      AtomicInteger created = new AtomicInteger();

      runner
          .withInitializer(context -> registerTypeless(context, "singleton", created))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ToolRegistry.class).find(GREET)).isEmpty();
            assertThat(created).hasValue(0);
          });
    }

    @Test
    void a_prototype_whose_type_is_unknown_is_skipped_without_a_warning() {
      AtomicInteger created = new AtomicInteger();

      List<ILoggingEvent> warned =
          warnings(() ->
              runner
                  .withInitializer(context -> registerTypeless(context, PROTOTYPE, created))
                  .run(context -> assertThat(context).hasNotFailed()));

      assertThat(warned).isEmpty();
      assertThat(created).hasValue(0);
    }

    @Test
    void a_scoped_proxy_is_warned_about_once_through_its_target() {
      List<ILoggingEvent> warned =
          warnings(() ->
              runner
                  .withUserConfiguration(ScopedProxyConfig.class)
                  .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ToolRegistry.class).find(GREET)).isEmpty();
                  }));

      assertThat(warned)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("scopedTarget.scopedGreeter")
                  .contains(PROTOTYPE)
                  .contains("singleton"));
    }
  }

  @Nested
  class Interface_annotations {

    @Test
    void an_implementation_that_repeats_the_annotation_registers_without_a_warning() {
      List<ILoggingEvent> warned =
          warnings(() ->
              runner
                  .withBean(RepeatingEcho.class)
                  .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ToolRegistry.class).find("echo")).isPresent();
                  }));

      assertThat(warned).isEmpty();
    }
  }

  @Nested
  class Under_aot {

    @Test
    void only_beans_marked_at_build_time_are_scanned() {
      GenericBeanDefinition marked = new GenericBeanDefinition();
      marked.setBeanClass(RepeatingEcho.class);
      marked.setAttribute(ClewHandlerScanner.HAS_HANDLERS, Boolean.TRUE);
      runner
          .withSystemProperties(AotDetector.AOT_ENABLED + "=true")
          .withBean(Greeter.class)
          .withInitializer(context -> register(context, "echo", marked))
          .run(context -> {
            ToolRegistry tools = context.getBean(ToolRegistry.class);

            assertThat(tools.find("echo")).isPresent();
            assertThat(tools.find(GREET)).isEmpty();
          });
    }
  }
}
