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

/**
 * Converts a string the client sent, a prompt argument or a resource template variable, into the
 * type of the handler parameter that receives it.
 *
 * <p>Every string-sourced parameter is checked with {@link #canConvert} at startup, so a type the
 * converter cannot produce fails startup naming the parameter; {@link #convert} then runs on the
 * request path. {@link DefaultStringConverter} is the engine's own; the Spring Boot
 * auto-configuration supplies one backed by Spring's conversion service instead.
 *
 * <p><strong>A supported override point in an internal package.</strong> A user bean of this type
 * replaces clew's. Users may rely on the two methods and the contract below, so they keep working
 * across minor versions.
 */
public interface StringConverter {

  /**
   * Returns whether a string can be converted to {@code target}, a parameter's fully resolved
   * generic type.
   */
  boolean canConvert(Type target);

  /**
   * Converts {@code value} to {@code target}, a type {@link #canConvert} accepted. A {@code null}
   * result means no value: a required parameter then fails the request, an optional one receives
   * its absent value.
   *
   * @throws IllegalArgumentException if {@code value} is not a valid {@code target}; the client
   *     gets invalid params naming the argument, without the value or the exception's message
   */
  Object convert(String value, Type target);
}
