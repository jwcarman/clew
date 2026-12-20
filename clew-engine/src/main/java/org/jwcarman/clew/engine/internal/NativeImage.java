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

/** Whether clew runs in a GraalVM native image, for messages that give native-only advice. */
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
}
