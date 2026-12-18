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

import java.lang.reflect.Type;
import java.util.Objects;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.springframework.core.ResolvableType;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.TypeDescriptor;

/**
 * Clew's {@link StringConverter} under Spring Boot: Spring's conversion, as an MVC
 * {@code @PathVariable} gets it, so the application's converters and formatters apply to prompt
 * arguments and resource template variables too.
 */
final class ConversionServiceStringConverter implements StringConverter {

  private static final TypeDescriptor STRING = TypeDescriptor.valueOf(String.class);

  private final ConversionService conversions;

  ConversionServiceStringConverter(ConversionService conversions) {
    this.conversions = Objects.requireNonNull(conversions, "conversions");
  }

  @Override
  public boolean canConvert(Type target) {
    return conversions.canConvert(STRING, descriptor(target));
  }

  /**
   * {@inheritDoc}
   *
   * <p>Spring's {@link ConversionException}, which wraps whatever a converter threw, becomes the
   * {@link IllegalArgumentException} the contract names.
   */
  @Override
  public Object convert(String value, Type target) {
    try {
      return conversions.convert(value, STRING, descriptor(target));
    } catch (ConversionException e) {
      throw new IllegalArgumentException("Cannot convert to " + target.getTypeName(), e);
    }
  }

  private static TypeDescriptor descriptor(Type target) {
    return new TypeDescriptor(ResolvableType.forType(target), null, null);
  }
}
