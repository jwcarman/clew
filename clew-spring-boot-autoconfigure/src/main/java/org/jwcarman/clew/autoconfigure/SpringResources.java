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

import java.io.IOException;
import java.io.UncheckedIOException;
import org.jwcarman.clew.engine.resource.FileReturnType;
import org.jwcarman.clew.engine.resource.ResourceFile;
import org.springframework.core.io.Resource;

/** Lets a resource method return a Spring {@link Resource}. */
final class SpringResources {

  static final FileReturnType<Resource> RETURN_TYPE =
      new FileReturnType<>(Resource.class, SpringResources::read);

  private SpringResources() {}

  private static ResourceFile read(Resource resource) {
    if (!resource.exists()) {
      return null;
    }
    try {
      return new ResourceFile(resource.getFilename(), resource.getContentAsByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException("Could not read " + resource.getDescription(), e);
    }
  }
}
