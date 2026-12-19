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

package org.jwcarman.clew.engine.internal;

import java.lang.reflect.Type;
import java.util.Objects;

/**
 * Whether clew runs in a GraalVM native image, and the error that says what to register when a type
 * a handler names only in its body was left out of the image.
 *
 * <p>The AOT processor registers binding hints for every handler parameter and return type, but it
 * cannot see an elicited type, a step's result type or error data, which a handler names only in
 * its body. In a native image a missing hint makes Jackson fail to describe such a type, so the
 * engine rethrows that failure as {@link #missingBinding}, which names the type and the fix.
 */
public final class NativeImage {

  /** The system property GraalVM sets inside a native image (and while building one). */
  public static final String IMAGE_CODE = "org.graalvm.nativeimage.imagecode";

  private NativeImage() {}

  /**
   * Returns whether clew runs in a native image. Read on each call, unlike Spring's {@code
   * NativeDetector}, so a test can set the property.
   */
  public static boolean inImage() {
    return System.getProperty(IMAGE_CODE) != null;
  }

  /**
   * Returns the error for a {@code type} the binding mapper cannot describe in a native image: it
   * names the type and says to register it with Spring's {@code @RegisterReflectionForBinding}.
   *
   * @param type the type that could not be bound or written
   * @param cause the mapper's failure, or null when there is none (an elicited record that shows no
   *     components)
   */
  public static IllegalStateException missingBinding(Type type, Exception cause) {
    String fix =
        type instanceof Class<?> c
            ? "@RegisterReflectionForBinding("
                + Objects.requireNonNullElse(c.getCanonicalName(), c.getName())
                + ".class)"
            : "@RegisterReflectionForBinding naming each class in it";
    return new IllegalStateException(
        ("%s cannot be bound by the application's JsonMapper in this native image: it has no"
                + " reflection hints, because a handler names it only in its body. Add %s to a"
                + " @Configuration class and rebuild the image.")
            .formatted(type.getTypeName(), fix),
        cause);
  }
}
