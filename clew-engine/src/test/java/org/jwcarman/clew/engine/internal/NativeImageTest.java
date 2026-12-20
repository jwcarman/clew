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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NativeImageTest {

  @Test
  void the_image_property_is_read_on_each_call() {
    assertThat(NativeImage.inImage()).isFalse();
    System.setProperty(NativeImage.IMAGE_CODE, "runtime");
    try {
      assertThat(NativeImage.inImage()).isTrue();
    } finally {
      System.clearProperty(NativeImage.IMAGE_CODE);
    }
    assertThat(NativeImage.inImage()).isFalse();
  }
}
