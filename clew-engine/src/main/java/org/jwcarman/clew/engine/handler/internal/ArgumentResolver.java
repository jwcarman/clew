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
package org.jwcarman.clew.engine.handler.internal;

import java.lang.reflect.Array;
import java.lang.reflect.Type;
import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Function;
import org.jwcarman.clew.engine.handler.ArgumentException;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.methodical.ParameterInfo;
import org.jwcarman.methodical.ParameterResolver;
import org.jwcarman.specular.TypeRef;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Binds each handler parameter from the arguments object by its {@link HandlerParameter} name. A
 * JSON resolver reads the argument into the parameter's full generic type with a reader built once
 * per parameter; a string resolver converts the argument's string with a {@link StringConverter}. A
 * context parameter receives the invocation's {@link Invocation#context()} instead.
 */
public final class ArgumentResolver implements ParameterResolver<Invocation> {

  /** Reads one present argument into its parameter's type. */
  @FunctionalInterface
  private interface ValueReader {
    /**
     * Returns the value, or null if there is none.
     *
     * @throws ArgumentException if the argument cannot be read
     */
    Object read(JsonNode node);
  }

  private final List<HandlerParameter> parameters;
  private final Function<HandlerParameter, ValueReader> readers;

  private ArgumentResolver(
      List<HandlerParameter> parameters, Function<HandlerParameter, ValueReader> readers) {
    this.parameters = List.copyOf(parameters);
    this.readers = readers;
  }

  /**
   * Returns a resolver for {@code parameters}, in method parameter order, that reads each argument
   * as JSON with {@code mapper}.
   */
  public static ArgumentResolver json(List<HandlerParameter> parameters, ObjectMapper mapper) {
    return new ArgumentResolver(parameters, parameter -> jsonReader(parameter, mapper));
  }

  /**
   * Returns a resolver for {@code parameters}, in method parameter order, that converts each
   * argument's string with {@code converter}.
   */
  public static ArgumentResolver strings(
      List<HandlerParameter> parameters, StringConverter converter) {
    return new ArgumentResolver(parameters, parameter -> stringReader(parameter, converter));
  }

  /**
   * Returns a resolver for {@code parameters}, in method parameter order, that only injects the
   * context: a handler that takes no arguments, such as a static resource.
   *
   * @throws IllegalArgumentException when binding a parameter that is not a context
   */
  public static ArgumentResolver contextOnly(List<HandlerParameter> parameters) {
    return new ArgumentResolver(
        parameters,
        parameter -> {
          throw new IllegalArgumentException(
              "Parameter '%s' is not a ClewContext, but the handler takes no arguments"
                  .formatted(parameter.name()));
        });
  }

  @Override
  public Optional<Binding<Invocation>> bind(ParameterInfo info) {
    HandlerParameter parameter = parameters.get(info.index());
    if (parameter.isContext()) {
      return Optional.of(Invocation::context);
    }
    ValueReader reader = readers.apply(parameter);
    Object absent = absentValue(parameter.type());
    String missing = "Missing required argument '%s'".formatted(parameter.name());
    return Optional.of(invocation -> {
      JsonNode arguments = invocation.arguments();
      JsonNode node = arguments == null ? null : arguments.get(parameter.name());
      if (node == null || node.isNull()) {
        if (parameter.required()) {
          throw new ArgumentException(parameter.name(), missing);
        }
        return absent;
      }
      Object value = reader.read(node);
      return value == null ? absent : value;
    });
  }

  private static ValueReader jsonReader(HandlerParameter parameter, ObjectMapper mapper) {
    ObjectReader reader = mapper.readerFor(mapper.constructType(parameter.type().type()));
    String invalid = invalidMessage(parameter);
    return node -> {
      try {
        return reader.readValue(node);
      } catch (JacksonException e) {
        throw new ArgumentException(parameter.name(), invalid, e);
      }
    };
  }

  /**
   * A converter's message may quote the client's value, so it is kept only as the cause; the client
   * is told which argument, never why.
   */
  private static ValueReader stringReader(HandlerParameter parameter, StringConverter converter) {
    Type type = parameter.type().type();
    String invalid = "Invalid value for argument '%s'".formatted(parameter.name());
    return node -> {
      Object value;
      try {
        value = converter.convert(node.asString(), type);
      } catch (IllegalArgumentException e) {
        throw new ArgumentException(parameter.name(), invalid, e);
      }
      if (value == null && parameter.required()) {
        throw new ArgumentException(parameter.name(), invalid);
      }
      return value;
    };
  }

  private static Object absentValue(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    if (erasure == Optional.class) {
      return Optional.empty();
    }
    if (erasure == OptionalInt.class) {
      return OptionalInt.empty();
    }
    if (erasure == OptionalLong.class) {
      return OptionalLong.empty();
    }
    if (erasure == OptionalDouble.class) {
      return OptionalDouble.empty();
    }
    if (erasure.isPrimitive()) {
      return Array.get(Array.newInstance(erasure, 1), 0);
    }
    return null;
  }

  private static String invalidMessage(HandlerParameter parameter) {
    String message = "Invalid value for argument '%s'".formatted(parameter.name());
    return expectedKind(parameter.type())
        .map(kind -> message + ": expected " + kind)
        .orElse(message);
  }

  /** The JSON kind a value of {@code type} is written as, if it is one of the obvious ones. */
  private static Optional<String> expectedKind(TypeRef<?> type) {
    Class<?> c = type.wrap().erasure();
    if (c == Optional.class) {
      return type.typeArgument(Optional.class, 0).flatMap(ArgumentResolver::expectedKind);
    }
    if (c == Boolean.class) {
      return Optional.of("boolean");
    }
    if (c == Byte.class
        || c == Short.class
        || c == Integer.class
        || c == Long.class
        || c == BigInteger.class) {
      return Optional.of("integer");
    }
    if (Number.class.isAssignableFrom(c)) {
      return Optional.of("number");
    }
    if (CharSequence.class.isAssignableFrom(c) || c == Character.class || c.isEnum()) {
      return Optional.of("string");
    }
    if (c.isArray() || Collection.class.isAssignableFrom(c)) {
      return Optional.of("array");
    }
    if (Map.class.isAssignableFrom(c) || c.isRecord() || !c.getName().startsWith("java.")) {
      return Optional.of("object");
    }
    return Optional.empty();
  }
}
