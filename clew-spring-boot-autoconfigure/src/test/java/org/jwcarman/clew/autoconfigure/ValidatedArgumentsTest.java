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
import jakarta.annotation.Nullable;
import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.validation.annotation.Validated;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ValidatedArgumentsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  @Pattern(regexp = "[A-Z]+")
  @Constraint(validatedBy = {})
  @Target(ElementType.PARAMETER)
  @Retention(RetentionPolicy.RUNTIME)
  @interface Sku {
    String message() default "";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
  }

  public static class Unchecked {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") @Size(max = 3) String name) {
      return name;
    }
  }

  @Validated
  public static class Checked {
    @ClewPrompt(description = "Greets")
    public String greet(
        @Schema(description = "Who") @Size(max = 3) String name,
        @Schema(description = "Born") @Past LocalDate born) {
      return "Hello " + name;
    }

    @ClewResourceTemplate(uriTemplate = "notes://{id}", description = "A note")
    public String note(@Schema(description = "The id") @Size(max = 3) String id) {
      return "note " + id;
    }

    @ClewCompletion(prompt = "greet", argument = "name")
    public List<String> names(@Size(max = 3) String name) {
      return List.of(name);
    }
  }

  public static class UncheckedTemplate {
    @ClewResourceTemplate(uriTemplate = "notes://{id}", description = "A note")
    public String note(@Schema(description = "The id") @Size(max = 3) String id) {
      return id;
    }
  }

  public static class UncheckedCompleter {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") String name) {
      return name;
    }

    @ClewCompletion(prompt = "greet", argument = "name")
    public List<String> names(@Size(max = 3) String name) {
      return List.of(name);
    }
  }

  public static class InsideType {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") Optional<@Size(max = 3) String> name) {
      return name.orElse("");
    }
  }

  public static class InsideList {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") List<? extends @Size(max = 3) String> names) {
      return String.join(",", names);
    }
  }

  public static class Repeated {
    @ClewPrompt(description = "Greets")
    public String greet(
        @Schema(description = "Who") @Pattern(regexp = "[a-z]+") @Pattern(regexp = ".{2}")
            String name) {
      return name;
    }
  }

  public static class Composed {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") @Sku String name) {
      return name;
    }
  }

  public static class NotNullOnNullable {
    @ClewPrompt(description = "Greets")
    public String greet(@Schema(description = "Who") @NotNull @Nullable String name) {
      return "" + name;
    }
  }

  public static class NotNullKept {
    @ClewPrompt(description = "Greets")
    public String greet(
        @Schema(description = "Who") @NotNull String name,
        @Schema(description = "How") @NotNull Optional<String> tone) {
      return name + tone;
    }
  }

  private final ApplicationContextRunner unvalidated =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  private final ApplicationContextRunner validated =
      unvalidated.withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class));

  private static void assertRefused(ApplicationContextRunner runner, Class<?> bean, String... in) {
    runner
        .withBean(bean)
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(context.getStartupFailure())
              .hasMessageContaining(bean.getName())
              .hasMessageContaining("which nothing enforces")
              .hasMessageContaining("@Validated")
              .hasMessageContaining("spring-boot-starter-validation")
              .hasMessageContainingAll(in);
        });
  }

  private static JsonNode call(AssertableApplicationContext context, String method, String params) {
    return context
        .getBean(MethodRegistry.class)
        .find(method)
        .orElseThrow()
        .handle(JSON.readTree(params), CTX, new NoSink());
  }

  @Nested
  class Startup_refuses_a_constraint_nothing_enforces {

    @Test
    void on_a_prompt_argument() {
      assertRefused(validated, Unchecked.class, "Prompt method", "'name'", "@Size");
    }

    @Test
    void on_a_validated_bean_without_a_validator() {
      assertRefused(unvalidated, Checked.class, "'name'", "@Size");
    }

    @Test
    void on_a_template_variable() {
      assertRefused(validated, UncheckedTemplate.class, "Resource template method", "'id'");
    }

    @Test
    void on_a_completers_argument() {
      assertRefused(validated, UncheckedCompleter.class, "Completion method", "'name'");
    }

    @ParameterizedTest
    @ValueSource(classes = {InsideType.class, InsideList.class})
    void inside_the_arguments_type(Class<?> bean) {
      assertRefused(validated, bean, "@Size");
    }

    @Test
    void written_twice() {
      assertRefused(validated, Repeated.class, "@Pattern");
    }

    @Test
    void composed_of_others() {
      assertRefused(validated, Composed.class, "Sku");
    }

    @Test
    void that_says_not_null_of_an_optional_argument() {
      assertRefused(validated, NotNullOnNullable.class, "@NotNull");
    }
  }

  @Test
  void not_null_needs_no_validation_where_clew_keeps_it() {
    unvalidated.withBean(NotNullKept.class).run(context -> assertThat(context).hasNotFailed());
  }

  @Nested
  class A_validated_bean {

    @Test
    void gets_the_arguments_that_keep_its_constraints() {
      validated
          .withBean(Checked.class)
          .run(context -> {
            JsonNode prompt =
                call(
                    context,
                    "prompts/get",
                    """
                    {"name":"greet","arguments":{"name":"Al","born":"1970-01-01"}}\
                    """);
            assertThat(prompt.at("/messages/0/content/text").asString()).isEqualTo("Hello Al");
          });
    }

    @Test
    void refuses_the_others_as_invalid_params_naming_the_argument() {
      validated
          .withBean(Checked.class)
          .run(context -> {
            assertInvalid(
                context,
                "prompts/get",
                """
                {"name":"greet","arguments":{"name":"Al","born":"2999-01-01"}}\
                """,
                "born");
            assertInvalid(context, "resources/read", "{\"uri\":\"notes://long\"}", "id");
            assertInvalid(
                context,
                "completion/complete",
                """
                {"ref":{"type":"ref/prompt","name":"greet"},
                 "argument":{"name":"name","value":"long"}}\
                """,
                "name");
          });
    }

    private void assertInvalid(
        AssertableApplicationContext context, String method, String params, String argument) {
      assertThatThrownBy(() -> call(context, method, params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessageStartingWith("Invalid value for argument '%s': ".formatted(argument));
    }
  }
}
