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
package org.jwcarman.clew.api;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

/**
 * Captures a generic type argument at run time, as in {@code new TypeRef<List<String>>() {}}
 * (design §8.3).
 *
 * @param <T> the captured type
 */
public abstract class TypeRef<T> {

  private final Type type;

  /**
   * Captures the type argument of the subclass.
   *
   * @throws IllegalStateException if the subclass does not directly name a type argument
   */
  protected TypeRef() {
    if (getClass().getGenericSuperclass() instanceof ParameterizedType parameterized
        && parameterized.getRawType() == TypeRef.class) {
      this.type = parameterized.getActualTypeArguments()[0];
    } else {
      throw new IllegalStateException(
          "TypeRef must be created with a type argument, as in new TypeRef<List<String>>() {}");
    }
  }

  /** Returns the captured type. */
  public final Type type() {
    return type;
  }
}
