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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ArgumentConstraintsTest {

  private static final String TOO_LONG = "far too long";
  private static final LocalDate TOMORROW = LocalDate.now().plusDays(1);

  public static class Prompts {
    @NotBlank
    public String greet(
        @Schema(description = "Who") @ClewParam(name = "who") @Size(max = 3, message = "too long")
            String name,
        @Schema(description = "When") @Past(message = "not past") LocalDate born) {
      return name + born;
    }

    public String other(@Schema(description = "Who") @Size(max = 3) String name) {
      return name;
    }

    public String greet(@Schema(description = "Who") @Size(max = 3) String name) {
      return name;
    }
  }

  /** A bean the handler calls. */
  public static class Service {
    public String greet(@Size(max = 3) String name, @Past LocalDate born) {
      return name + born;
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final HandlerMethod handler =
      HandlerMethod.of(
          method(Prompts.class, "greet", 2), Prompts.class, "Prompt method", HandlerKind.PROMPT);

  private static Method method(Class<?> type, String name, int parameters) {
    return Arrays.stream(type.getDeclaredMethods())
        .filter(m -> m.getName().equals(name) && m.getParameterCount() == parameters)
        .findFirst()
        .orElseThrow();
  }

  private static ConstraintViolationException arguments(
      Object bean, Method method, Object... arguments) {
    try (ValidatorFactory factory = factory()) {
      return failure(
          factory.getValidator().forExecutables().validateParameters(bean, method, arguments));
    }
  }

  private static ConstraintViolationException result(Object bean, Method method, Object value) {
    try (ValidatorFactory factory = factory()) {
      return failure(
          factory.getValidator().forExecutables().validateReturnValue(bean, method, value));
    }
  }

  private static ConstraintViolationException failure(
      Set<? extends ConstraintViolation<?>> violations) {
    assertThat(violations).isNotEmpty();
    return new ConstraintViolationException(violations);
  }

  private static ValidatorFactory factory() {
    return Validation.byDefaultProvider()
        .configure()
        .messageInterpolator(new ParameterMessageInterpolator())
        .buildValidatorFactory();
  }

  private JsonRpcException answer(
      RuntimeException thrown, ClewExceptionTranslator<?>... translators) {
    return new HandlerFailures(new ExceptionTranslators(List.of(translators)), json, json)
        .toProtocolFailure("prompt 'greet'", handler, thrown);
  }

  @Nested
  class An_argument_that_breaks_a_constraint {

    @Test
    void is_invalid_params_naming_the_argument_as_the_client_does() {
      var thrown = arguments(new Prompts(), handler.method(), TOO_LONG, LocalDate.EPOCH);

      JsonRpcException answer = answer(thrown);

      assertThat(answer).isInstanceOf(JsonRpcException.InvalidParams.class);
      assertThat(answer).hasMessage("Invalid value for argument 'who': too long");
    }

    @Test
    void is_the_first_of_several_in_the_methods_order() {
      var thrown = arguments(new Prompts(), handler.method(), TOO_LONG, TOMORROW);

      assertThat(answer(thrown)).hasMessage("Invalid value for argument 'who': too long");
    }

    @Test
    void is_left_to_a_translator_that_matches() {
      var thrown = arguments(new Prompts(), handler.method(), TOO_LONG, LocalDate.EPOCH);
      var own =
          ClewExceptionTranslator.of(
              ConstraintViolationException.class, _ -> ProtocolError.of(-32000, "own"));

      assertThat(answer(thrown, own)).hasMessage("own");
    }
  }

  @Nested
  class Any_other_violation_is_an_internal_error {

    private void assertInternal(RuntimeException thrown) {
      assertThat(answer(thrown))
          .isInstanceOf(JsonRpcException.InternalError.class)
          .hasMessage(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }

    @Test
    void in_a_bean_the_handler_calls() {
      Method called = method(Service.class, "greet", 2);

      assertInternal(arguments(new Service(), called, TOO_LONG, LocalDate.EPOCH));
    }

    @Test
    void in_another_method_of_the_bean() {
      assertInternal(arguments(new Prompts(), method(Prompts.class, "other", 1), TOO_LONG));
    }

    @Test
    void in_an_overload_of_the_method() {
      assertInternal(arguments(new Prompts(), method(Prompts.class, "greet", 1), TOO_LONG));
    }

    @Test
    void in_the_handlers_result() {
      assertInternal(result(new Prompts(), handler.method(), " "));
    }

    @Test
    void with_nothing_to_say_where() {
      assertInternal(new ConstraintViolationException(Set.of()));
    }
  }
}
