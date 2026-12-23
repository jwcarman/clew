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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.completion.ClewCompletionContext;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.ToolResult;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.GeneratedFiles.Kind;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.aot.generate.NameGenerator;
import org.springframework.aot.hint.ResourcePatternHint;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.ReflectionHintsPredicates;
import org.springframework.aot.hint.predicate.ResourceHintsPredicates;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.InputStreamSource;
import org.springframework.core.io.Resource;
import org.springframework.javapoet.ClassName;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHandlerAotProcessorTest {

  private static final ReflectionHintsPredicates REFLECTION = RuntimeHintsPredicates.reflection();

  record Address(@Schema(description = "The street") String street) {}

  record Customer(
      @Schema(description = "The name") String name,
      @Schema(description = "The address") Address address) {}

  record Item(@Schema(description = "The sku") String sku) {}

  record Note(@Schema(description = "The text") String text) {}

  record Receipt(String id) {}

  record Total(long cents) {}

  public static class Handlers {

    @ClewTool(description = "Order")
    public Total order(
        @Schema(description = "The customer") Customer customer,
        @Schema(description = "The items") List<Item> items,
        @Schema(description = "The note") Optional<Note> note,
        @Schema(description = "The region") @ClewParam(header = "Region") String region,
        ClewToolContext context) {
      return new Total(items.size());
    }

    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return "Hello " + name;
    }

    @ClewResource(uri = "clew://readme", description = "Readme")
    public String readme() {
      return "readme";
    }

    @ClewResourceTemplate(uriTemplate = "clew://items/{sku}", description = "Item")
    public String item(@Schema(description = "The sku") String sku) {
      return sku;
    }

    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String value) {
      return List.of(value);
    }
  }

  public static class CallerHandlers {

    @ClewTool(description = "Caller")
    public ClewIdentity caller(ClewToolContext context) {
      return context.identity();
    }
  }

  /** Resources read from files, which nothing binds to JSON. */
  public static class FileHandlers {

    @ClewResource(uri = "clew://file", description = "A file")
    public Resource file() {
      return new ClassPathResource("file.txt");
    }

    @ClewResourceTemplate(uriTemplate = "clew://files/{name}", description = "A file")
    public ClassPathResource named(@Schema(description = "The name") String name) {
      return new ClassPathResource(name);
    }
  }

  /** One handler of each kind, each taking its own context type. */
  public static class ContextHandlers {

    @ClewTool(description = "Tool")
    public String tool(ClewToolContext context) {
      return "tool";
    }

    @ClewPrompt(description = "Prompt")
    public String prompt(ClewPromptContext context) {
      return "prompt";
    }

    @ClewResource(uri = "clew://context", description = "Resource")
    public String resource(ClewResourceContext context) {
      return "resource";
    }

    @ClewCompletion(prompt = "prompt", argument = "name")
    public List<String> completion(String value, ClewCompletionContext context) {
      return List.of(value);
    }
  }

  public static class Base<T> {

    @ClewTool(description = "Echo")
    public T echo(@Schema(description = "The value") T value) {
      return value;
    }
  }

  public static class Child extends Base<Receipt> {}

  /** Declares a guard its implementations inherit. */
  public interface Guarded {
    String guarded();
  }

  /** Declares a guard its subclasses inherit. */
  public abstract static class GuardedBase {
    public abstract String overridden(String value);

    public String unrelated() {
      return "unrelated";
    }
  }

  public static class GuardedHandlers extends GuardedBase implements Guarded {

    @Override
    @ClewTool(description = "Guarded")
    public String guarded() {
      return "guarded";
    }

    @Override
    @ClewTool(description = "Overridden")
    public String overridden(@Schema(description = "The value") String value) {
      return value;
    }
  }

  /** Declares a guard that reaches its implementations through {@link Inheriting}. */
  public interface Grandparent {
    String inherited();
  }

  public interface Inheriting extends Grandparent {}

  public static class GrandchildHandlers implements Inheriting {

    @Override
    @ClewTool(description = "Inherited")
    public String inherited() {
      return "inherited";
    }
  }

  /** Neither declares a handler method: nothing for method security to read there. */
  public interface Unrelated {}

  public abstract static class UnrelatedBase {
    public abstract String other();
  }

  public static class UnrelatedHandlers extends UnrelatedBase implements Unrelated {

    @Override
    public String other() {
      return "other";
    }

    @ClewTool(description = "Own")
    public String own() {
      return "own";
    }
  }

  /** Declares a method of the handler's name but another arity: not one it overrides. */
  public interface Overloaded {
    String greet(String first, String last);
  }

  public static class OverloadedHandlers implements Overloaded {

    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return name;
    }

    @Override
    public String greet(String first, String last) {
      return first + " " + last;
    }
  }

  /** A handler of the name and arity of {@code Object.wait(long)}, which it does not override. */
  public static class WaitHandlers {

    @ClewTool(description = "Wait")
    public String wait(@Schema(description = "The reason") String reason) {
      return reason;
    }
  }

  public static class WithSchemas {

    @ClewTool(inputSchema = "schemas/register.json", description = "Register")
    public String register(@Schema(description = "The name") String name) {
      return name;
    }

    @ClewTool(inputSchema = "/schemas/array.json", description = "Array")
    public String array(@Schema(description = "The names") List<String> names) {
      return names.toString();
    }

    @ClewTool(outputSchema = "schemas/output-total.json", description = "Total")
    public Map<String, Integer> total() {
      return Map.of("total", 1);
    }
  }

  public static class Plain {

    public String notAHandler(Customer customer) {
      return customer.name();
    }
  }

  record MapView(String room) {}

  record Exit(String direction) {}

  record Mark(String label) {}

  record Step(String id) {}

  record Cell(String id) {}

  public static class MethodLinked {

    @ClewTool(description = "Map")
    @ClewApp("ui://labyrinth/map")
    public ToolResult<MapView> showMap() {
      return ToolResult.of(new MapView("hall"));
    }

    @ClewTool(description = "Bare")
    @ClewApp
    public String weatherNow() {
      return "sunny";
    }

    @ClewTool(name = "named_tool", description = "Named")
    @ClewApp
    public String ignoredMethodName() {
      return "named";
    }

    @ClewTool(description = "Unlinked")
    public String unlinked() {
      return "unlinked";
    }
  }

  @ClewApp("ui://shared/panel")
  public static class ClassLinked {

    @ClewTool(description = "One")
    public String one() {
      return "one";
    }

    @ClewTool(description = "Two")
    @ClewApp("ui://shared/other")
    public String two() {
      return "two";
    }
  }

  public static class WrappedResults {

    @ClewTool(description = "Wrapped")
    public ToolResult<MapView> wrapped() {
      return ToolResult.of(new MapView("hall"));
    }

    @ClewTool(description = "Listed")
    public ToolResult<List<Exit>> listed() {
      return ToolResult.of(List.of(new Exit("north")));
    }

    @ClewTool(description = "Streamed")
    public ToolResult<Stream<Mark>> streamed() {
      return ToolResult.of(Stream.of(new Mark("x")));
    }

    @ClewTool(description = "Stream")
    public Stream<Step> steps() {
      return Stream.of(new Step("1"));
    }

    @ClewTool(description = "Iterator")
    public Iterator<Cell> cells() {
      return List.of(new Cell("1")).iterator();
    }
  }

  @ClewApp("ui://orphan/view")
  public static class OrphanApp {

    public String notATool() {
      return "none";
    }
  }

  @ClewApp("ui://orphan/view")
  public static class OrphanAppWithPrompt {

    @ClewPrompt(description = "Greeting")
    public String greeting() {
      return "hi";
    }
  }

  private static BeanRegistrationAotContribution contribution(Class<?> beanClass) {
    DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
    beanFactory.registerBeanDefinition("bean", new RootBeanDefinition(beanClass));
    return new ClewHandlerAotProcessor().processAheadOfTime(RegisteredBean.of(beanFactory, "bean"));
  }

  private static RuntimeHints hintsFor(Class<?> beanClass) {
    DefaultGenerationContext generationContext =
        new DefaultGenerationContext(
            new NameGenerator(ClassName.get(ClewHandlerAotProcessorTest.class)),
            new InMemoryGeneratedFiles());
    contribution(beanClass).applyTo(generationContext, null);
    return generationContext.getRuntimeHints();
  }

  @Nested
  class Handler_methods {

    @Test
    void handler_methods_get_invoke_hints() {
      RuntimeHints hints = hintsFor(Handlers.class);

      assertThat(hints)
          .matches(REFLECTION.onMethodInvocation(Handlers.class, "order"))
          .matches(REFLECTION.onMethodInvocation(Handlers.class, "greeting"))
          .matches(REFLECTION.onMethodInvocation(Handlers.class, "readme"))
          .matches(REFLECTION.onMethodInvocation(Handlers.class, "item"))
          .matches(REFLECTION.onMethodInvocation(Handlers.class, "names"));
    }

    @Test
    void the_supertypes_that_declare_a_handler_method_are_registered() {
      RuntimeHints hints = hintsFor(GuardedHandlers.class);

      assertThat(hints)
          .matches(REFLECTION.onType(Guarded.class))
          .matches(REFLECTION.onType(GuardedBase.class));
    }

    @Test
    void a_super_interface_of_an_implemented_interface_is_registered() {
      RuntimeHints hints = hintsFor(GrandchildHandlers.class);

      assertThat(hints)
          .matches(REFLECTION.onType(Grandparent.class))
          .doesNotMatch(REFLECTION.onType(Inheriting.class));
    }

    @Test
    void a_supertype_that_declares_no_handler_method_is_not_registered() {
      RuntimeHints hints = hintsFor(UnrelatedHandlers.class);

      assertThat(hints)
          .doesNotMatch(REFLECTION.onType(Unrelated.class))
          .doesNotMatch(REFLECTION.onType(UnrelatedBase.class));
    }

    @Test
    void a_supertype_that_declares_only_another_arity_is_not_registered() {
      assertThat(hintsFor(OverloadedHandlers.class))
          .doesNotMatch(REFLECTION.onType(Overloaded.class));
    }

    @Test
    void object_is_never_registered() {
      assertThat(hintsFor(WaitHandlers.class)).doesNotMatch(REFLECTION.onType(Object.class));
    }

    @Test
    void a_bean_with_no_handlers_contributes_nothing() {
      assertThat(contribution(Plain.class)).isNull();
    }
  }

  @Nested
  class Binding_hints {

    @Test
    void parameter_and_return_types_get_binding_hints() {
      RuntimeHints hints = hintsFor(Handlers.class);

      assertThat(hints)
          .matches(REFLECTION.onType(Customer.class))
          .matches(REFLECTION.onMethodInvocation(Customer.class, "address"))
          .matches(REFLECTION.onType(Address.class))
          .matches(REFLECTION.onMethodInvocation(Address.class, "street"))
          .matches(REFLECTION.onType(Item.class))
          .matches(REFLECTION.onMethodInvocation(Item.class, "sku"))
          .matches(REFLECTION.onType(Note.class))
          .matches(REFLECTION.onMethodInvocation(Note.class, "text"))
          .matches(REFLECTION.onType(Total.class))
          .matches(REFLECTION.onMethodInvocation(Total.class, "cents"));
    }

    @Test
    void a_returned_identity_s_claims_can_be_written_and_read() {
      assertThat(hintsFor(CallerHandlers.class))
          .matches(REFLECTION.onMethodInvocation(ClewIdentity.class, "claims"))
          .matches(REFLECTION.onMethodInvocation(ClewClaims.class, "asMap"))
          .matches(REFLECTION.onMethodInvocation(ClewClaims.class, "of"));
    }

    @Test
    void the_tool_context_gets_no_binding_hints() {
      assertThat(hintsFor(ContextHandlers.class))
          .matches(REFLECTION.onType(ClewToolContext.class).negate());
    }

    @Test
    void the_prompt_context_gets_no_binding_hints() {
      assertThat(hintsFor(ContextHandlers.class))
          .matches(REFLECTION.onType(ClewPromptContext.class).negate());
    }

    @Test
    void the_resource_context_gets_no_binding_hints() {
      assertThat(hintsFor(ContextHandlers.class))
          .matches(REFLECTION.onType(ClewResourceContext.class).negate());
    }

    @Test
    void the_completion_context_gets_no_binding_hints() {
      assertThat(hintsFor(ContextHandlers.class))
          .matches(REFLECTION.onType(ClewCompletionContext.class).negate());
    }

    @Test
    void a_returned_spring_resource_gets_no_binding_hints() {
      assertThat(hintsFor(FileHandlers.class))
          .matches(REFLECTION.onMethodInvocation(FileHandlers.class, "file"))
          .matches(REFLECTION.onMethodInvocation(FileHandlers.class, "named"))
          .matches(REFLECTION.onType(Resource.class).negate())
          .matches(REFLECTION.onType(ClassPathResource.class).negate())
          .matches(REFLECTION.onType(File.class).negate());
    }

    @Test
    void inherited_generic_handler_gets_resolved_binding_hints() {
      RuntimeHints hints = hintsFor(Child.class);

      assertThat(hints)
          .matches(REFLECTION.onMethodInvocation(Base.class, "echo"))
          .matches(REFLECTION.onType(Receipt.class))
          .matches(REFLECTION.onMethodInvocation(Receipt.class, "id"));
    }
  }

  @Nested
  class Input_schemas {

    @Test
    void input_schema_files_get_resource_hints() {
      RuntimeHints hints = hintsFor(WithSchemas.class);

      assertThat(hints)
          .matches(RuntimeHintsPredicates.resource().forResource("schemas/register.json"))
          .matches(RuntimeHintsPredicates.resource().forResource("schemas/array.json"))
          .matches(RuntimeHintsPredicates.resource().forResource("schemas/output-total.json"))
          .matches(RuntimeHintsPredicates.resource().forResource("schemas/partial.json").negate());
    }

    @Test
    void handlers_without_schema_files_get_no_resource_hints() {
      assertThat(hintsFor(Handlers.class).resources().resourcePatternHints()).isEmpty();
    }
  }

  @Nested
  class Views {

    private final ResourceHintsPredicates resources = RuntimeHintsPredicates.resource();

    @Test
    void registers_the_exact_view_path_of_a_linked_tool() {
      RuntimeHints hints = hintsFor(MethodLinked.class);

      assertThat(hints)
          .matches(resources.forResource("ui/labyrinth/map.html"))
          .matches(resources.forResource("ui/other.html").negate());
    }

    @Test
    void bare_app_uses_the_tool_name() {
      RuntimeHints hints = hintsFor(MethodLinked.class);

      assertThat(hints)
          .matches(resources.forResource("ui/weather_now.html"))
          .matches(resources.forResource("ui/named_tool.html"))
          .matches(resources.forResource("ui/ignored_method_name.html").negate());
    }

    @Test
    void an_unlinked_tool_registers_nothing_under_ui() {
      assertThat(hintsFor(MethodLinked.class))
          .matches(resources.forResource("ui/unlinked.html").negate());
    }

    @Test
    void no_pattern_over_the_ui_directory_is_registered() {
      assertThat(hintsFor(MethodLinked.class).resources().resourcePatternHints())
          .flatExtracting(hint -> hint.getIncludes())
          .extracting(ResourcePatternHint::getPattern)
          .allMatch(pattern -> !pattern.contains("*"));
    }

    @Test
    void class_level_app_registers_for_each_tool() {
      RuntimeHints hints = hintsFor(ClassLinked.class);

      assertThat(hints)
          .matches(resources.forResource("ui/shared/panel.html"))
          .matches(resources.forResource("ui/shared/other.html"));
    }
  }

  @Nested
  class Tool_result_and_streams {

    @Test
    void tool_result_type_argument_gets_binding_hints() {
      RuntimeHints hints = hintsFor(WrappedResults.class);

      assertThat(hints)
          .matches(REFLECTION.onType(MapView.class))
          .matches(REFLECTION.onMethodInvocation(MapView.class, "room"));
    }

    @Test
    void a_collection_inside_tool_result_gets_its_element_hints() {
      assertThat(hintsFor(WrappedResults.class))
          .matches(REFLECTION.onMethodInvocation(Exit.class, "direction"));
    }

    @Test
    void a_stream_inside_tool_result_gets_its_element_hints() {
      assertThat(hintsFor(WrappedResults.class))
          .matches(REFLECTION.onMethodInvocation(Mark.class, "label"));
    }

    @Test
    void a_stream_return_gets_its_element_hints() {
      assertThat(hintsFor(WrappedResults.class))
          .matches(REFLECTION.onMethodInvocation(Step.class, "id"));
    }

    @Test
    void an_iterator_return_gets_its_element_hints() {
      assertThat(hintsFor(WrappedResults.class))
          .matches(REFLECTION.onMethodInvocation(Cell.class, "id"));
    }

    @Test
    void tool_result_itself_gets_binding_hints() {
      assertThat(hintsFor(WrappedResults.class))
          .matches(REFLECTION.onMethodInvocation(ToolResult.class, "value"));
    }
  }

  @Nested
  class Class_level_app {

    @Test
    void a_class_level_app_without_a_tool_fails_the_build_with_the_scanners_message() {
      assertThatThrownBy(() -> contribution(OrphanApp.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(ClewHandlerScanner.classAppWithoutToolMessage("bean", OrphanApp.class))
          .hasMessageContaining("@ClewApp but has no @ClewTool method");
    }

    @Test
    void a_class_level_app_with_only_a_prompt_fails_the_build() {
      assertThatThrownBy(() -> contribution(OrphanAppWithPrompt.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              ClewHandlerScanner.classAppWithoutToolMessage("bean", OrphanAppWithPrompt.class));
    }

    @Test
    void a_class_level_app_with_a_tool_does_not_fail() {
      assertThat(contribution(ClassLinked.class)).isNotNull();
    }
  }

  @Nested
  class Generated_definitions {

    /** The body of the generated method {@code method}, which builds one bean definition. */
    private static String definitionOf(List<String> sources, String method) {
      String source =
          sources.stream().filter(text -> text.contains(method)).findFirst().orElseThrow();
      int start = source.indexOf(method);
      return source.substring(start, source.indexOf("return beanDefinition;", start));
    }

    private static List<String> generatedSources(GenericApplicationContext context)
        throws IOException {
      InMemoryGeneratedFiles files = new InMemoryGeneratedFiles();
      DefaultGenerationContext generationContext =
          new DefaultGenerationContext(
              new NameGenerator(ClassName.get(ClewHandlerAotProcessorTest.class)), files);
      new ApplicationContextAotGenerator().processAheadOfTime(context, generationContext);
      generationContext.writeGeneratedContent();
      List<String> sources = new ArrayList<>();
      for (InputStreamSource source : files.getGeneratedFiles(Kind.SOURCE).values()) {
        try (InputStream in = source.getInputStream()) {
          sources.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
      }
      return sources;
    }

    @Test
    void only_a_bean_with_handlers_is_marked_for_the_scanner() throws IOException {
      GenericApplicationContext context = new GenericApplicationContext();
      context.registerBean("handlers", Handlers.class);
      context.registerBean("plain", Plain.class);

      List<String> sources = generatedSources(context);

      assertThat(definitionOf(sources, "getHandlersBeanDefinition"))
          .contains("setAttribute(\"" + ClewHandlerScanner.HAS_HANDLERS + "\", true)");
      assertThat(definitionOf(sources, "getPlainBeanDefinition"))
          .doesNotContain(ClewHandlerScanner.HAS_HANDLERS);
    }
  }
}
