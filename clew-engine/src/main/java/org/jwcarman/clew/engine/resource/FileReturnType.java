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
package org.jwcarman.clew.engine.resource;

import java.util.Objects;
import java.util.function.Function;

/**
 * The type of the host framework that stands for a file, which a resource method may return. The
 * engine knows no framework, so whoever builds the resource handlers names the type.
 *
 * @param type the type; a method may return any subtype
 * @param reader reads a value into a file, or returns null if the file does not exist
 */
public record FileReturnType<T>(Class<T> type, Function<? super T, ResourceFile> reader) {

  /** Without a framework: only {@link ResourceFile} itself. */
  public static final FileReturnType<ResourceFile> NONE =
      new FileReturnType<>(ResourceFile.class, Function.identity());

  /** Requires both. */
  public FileReturnType {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(reader, "reader");
  }

  /**
   * Reads {@code value} if it is of this type; returns any other value, null included, as it is.
   */
  Object read(Object value) {
    return type.isInstance(value) ? reader.apply(type.cast(value)) : value;
  }
}
