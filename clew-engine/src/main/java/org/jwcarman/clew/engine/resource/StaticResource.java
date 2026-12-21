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
import java.util.function.Supplier;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;

/**
 * A resource whose content clew holds rather than a method produces: a fixed descriptor and a
 * supplier of the result. It has no handler, so it is open to every caller, and the engine serves
 * the descriptor and the result exactly as given.
 *
 * @param descriptor what {@code resources/list} shows; {@code descriptor.uri()} is the URI the
 *     resource is read at
 * @param read produces the {@code resources/read} result
 * @param reloads whether {@code read} runs on every request; when false it runs once, when the
 *     resource handlers are registered, and every read shares that result
 * @param listed whether {@code resources/list} shows the resource; an unlisted one is still read at
 *     its URI like any other
 */
public record StaticResource(
    Resource descriptor, Supplier<ReadResourceResult> read, boolean reloads, boolean listed) {

  /** Requires the descriptor, its URI and the supplier. */
  public StaticResource {
    Objects.requireNonNull(descriptor, "descriptor");
    Objects.requireNonNull(descriptor.uri(), "descriptor.uri");
    Objects.requireNonNull(read, "read");
  }

  /** Creates a listed static resource. */
  public StaticResource(Resource descriptor, Supplier<ReadResourceResult> read, boolean reloads) {
    this(descriptor, read, reloads, true);
  }

  /** Returns the URI the resource is read at. */
  public String uri() {
    return descriptor.uri();
  }
}
