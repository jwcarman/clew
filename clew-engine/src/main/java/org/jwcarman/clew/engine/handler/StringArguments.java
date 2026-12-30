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

import java.lang.reflect.Type;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.methodical.ParameterInfo;
import org.jwcarman.methodical.ParameterResolutionException;
import org.jwcarman.methodical.ParameterResolutionException.Reason;
import org.jwcarman.methodical.ParameterResolver;
import tools.jackson.databind.JsonNode;

/**
 * Binds each parameter from the string its name has in the arguments object, converted with a
 * {@link StringConverter}. A converter's message may quote the client's value, so it is kept only
 * as the cause; the client is told which argument, never why.
 */
record StringArguments(StringConverter converter) implements ParameterResolver<JsonNode> {

  StringArguments {
    Objects.requireNonNull(converter, "converter");
  }

  @Override
  public Optional<Binding<JsonNode>> bind(ParameterInfo info) {
    String name = info.name();
    Type type = info.genericType();
    boolean optional = Nullability.isNullable(info.parameter());
    return Optional.of(arguments -> {
      JsonNode node = arguments == null ? null : arguments.get(name);
      if (node == null) {
        return null;
      }
      if (node.isNull()) {
        return Binding.NULL;
      }
      Object value = convert(node.asString(), type);
      if (value == null && !optional) {
        throw new ParameterResolutionException(Reason.INVALID);
      }
      return value;
    });
  }

  private Object convert(String value, Type type) {
    try {
      return converter.convert(value, type);
    } catch (IllegalArgumentException e) {
      throw new ParameterResolutionException(Reason.INVALID, e);
    }
  }
}
