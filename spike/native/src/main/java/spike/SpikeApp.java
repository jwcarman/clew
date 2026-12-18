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
package spike;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.List;

import com.github.victools.jsonschema.generator.OptionPreset;
import com.github.victools.jsonschema.generator.SchemaGenerator;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.generator.SchemaVersion;
import org.jwcarman.methodical.MethodInvoker;
import org.jwcarman.methodical.jackson3.Jackson3ParameterResolver;
import org.jwcarman.specular.TypeRef;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.ReflectionHints;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Native-image spike for clew. Exercises methodical (reflective invocation with Jackson 3 argument
 * binding), Specular (type-variable resolution) and victools (schema generation), then prints
 * {@code OK}. Each check runs even if an earlier one fails, printing its stack trace, so one native
 * build surfaces every missing hint; any failure makes the run exit non-zero.
 */
@SpringBootApplication
@ImportRuntimeHints(SpikeApp.SpikeHints.class)
public class SpikeApp {

  public record Person(String name, int age) {}

  public record Box<T>(T value) {}

  public static class Greeter {
    public String greet(List<Person> people, Box<Person> box) {
      for (Object element : people) {
        if (!(element instanceof Person)) {
          throw new IllegalStateException("Element is not a Person: " + element.getClass());
        }
      }
      if (!(box.value() instanceof Person)) {
        throw new IllegalStateException("Box value is not a Person: " + box.value().getClass());
      }
      return "Hello " + people.size() + " people and " + box.value().name();
    }
  }

  public abstract static class Base<T> {
    public abstract String handle(T item);
  }

  public static class PersonTool extends Base<Person> {
    @Override
    public String handle(Person item) {
      return "Handled " + item.name();
    }
  }

  /** Hints for the spike's own types only. Never for library internals. */
  static class SpikeHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
      ReflectionHints reflection = hints.reflection();
      reflection.registerType(
          Greeter.class,
          builder ->
              builder.withMethod(
                  "greet", TypeReference.listOf(List.class, Box.class), ExecutableMode.INVOKE));
      reflection.registerType(
          Base.class,
          builder ->
              builder.withMethod(
                  "handle", TypeReference.listOf(Object.class), ExecutableMode.INVOKE));
      new BindingReflectionHintsRegistrar()
          .registerReflectionHints(reflection, Person.class, Box.class);
    }
  }

  public static void main(String[] args) {
    SpringApplication.run(SpikeApp.class, args);
  }

  @Bean
  Greeter greeter() {
    return new Greeter();
  }

  @Bean
  CommandLineRunner spike(Greeter greeter) {
    return args -> {
      JsonMapper mapper = JsonMapper.builder().build();
      boolean ok = check("methodical", () -> checkMethodical(greeter, mapper));
      ok &= check("specular", () -> checkSpecular(mapper));
      ok &= check("victools", SpikeApp::checkVictools);
      if (!ok) {
        throw new IllegalStateException("Spike failed; see errors above");
      }
      System.out.println("OK");
    };
  }

  @FunctionalInterface
  interface Check {
    void run() throws Exception;
  }

  /** Runs every check even if an earlier one fails, so one build surfaces every missing hint. */
  private static boolean check(String name, Check check) {
    try {
      check.run();
      return true;
    } catch (Exception | Error e) {
      System.out.println(name + ": FAILED");
      e.printStackTrace(System.out);
      return false;
    }
  }

  private static void checkMethodical(Greeter greeter, JsonMapper mapper) {
    Method greet = findMethod(greeter.getClass(), "greet");
    MethodInvoker<JsonNode> invoker =
        MethodInvoker.builder(greet, greeter, JsonNode.class)
            .resolver(new Jackson3ParameterResolver(mapper))
            .build();
    JsonNode args =
        mapper.readTree(
            """
            {"people": [{"name": "Ada", "age": 36}, {"name": "Alan", "age": 41}],
             "box": {"value": {"name": "Grace", "age": 85}}}
            """);
    Object result = invoker.invoke(args);
    require("Hello 2 people and Grace".equals(result), "methodical result: " + result);
    System.out.println("methodical: " + result);
  }

  private static void checkSpecular(JsonMapper mapper) {
    Method handle = findMethod(Base.class, "handle");
    Parameter item = handle.getParameters()[0];
    TypeRef<?> resolved = TypeRef.parameterType(item, PersonTool.class);
    require(resolved.type() == Person.class, "Specular parameterType: " + resolved);

    TypeRef<?> base = TypeRef.of(PersonTool.class).supertype(Base.class);
    TypeRef<?> argument = base.typeArgument(Base.class, 0).orElseThrow();
    require(argument.type() == Person.class, "Specular supertype: " + base);

    MethodInvoker<JsonNode> invoker =
        MethodInvoker.builder(handle, new PersonTool(), JsonNode.class)
            .resolver(new Jackson3ParameterResolver(mapper))
            .build();
    Object result = invoker.invoke(mapper.readTree("[{\"name\": \"Linus\", \"age\": 56}]"));
    require("Handled Linus".equals(result), "methodical via Base<T>: " + result);
    System.out.println("specular: " + resolved + ", " + base + "; " + result);
  }

  private static void checkVictools() {
    SchemaGenerator generator =
        new SchemaGenerator(
            new SchemaGeneratorConfigBuilder(SchemaVersion.DRAFT_2020_12, OptionPreset.PLAIN_JSON)
                .build());
    ObjectNode schema = generator.generateSchema(Person.class);
    JsonNode properties = schema.get("properties");
    require(
        properties != null && properties.has("name") && properties.has("age"),
        "victools schema: " + schema);
    System.out.println("victools: " + schema);
  }

  /**
   * Finds a method by scanning, the way clew discovers handler methods, rather than by a
   * constant-foldable {@code getMethod} call that native-image would register on its own.
   */
  private static Method findMethod(Class<?> type, String name) {
    for (Method method : type.getMethods()) {
      if (method.getName().equals(name) && !method.isBridge()) {
        return method;
      }
    }
    throw new IllegalStateException("No method " + name + " on " + type.getName());
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }
}
