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
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerInvoker;

/**
 * A resource ready to serve: its signature and invoker.
 *
 * @param signature the resource's derived signature
 * @param invoker invokes the resource method
 */
public record RegisteredResource(ResourceSignature signature, HandlerInvoker invoker) {

  /** Requires both. */
  public RegisteredResource {
    Objects.requireNonNull(signature, "signature");
    Objects.requireNonNull(invoker, "invoker");
  }

  /**
   * Builds a resource whose invoker derives from {@code signature}. A resource takes no arguments,
   * so its invoker binds nothing but a {@code ClewResourceContext}.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   */
  public static RegisteredResource of(ResourceSignature signature, Object bean) {
    return new RegisteredResource(signature, new HandlerInvoker(signature.handler(), bean));
  }

  /**
   * Returns a copy whose invoker is held to {@code gate}; everything else is kept.
   *
   * @param gate who may use this handler
   */
  public RegisteredResource withGate(HandlerGate gate) {
    return new RegisteredResource(signature, invoker.withGate(gate));
  }
}
