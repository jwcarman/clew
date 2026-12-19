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
import org.jwcarman.clew.engine.handler.StringConverter;

/**
 * A resource template ready to serve: its signature and invoker.
 *
 * @param signature the template's derived signature
 * @param invoker binds the variables and invokes the template method
 */
public record RegisteredResourceTemplate(
    ResourceTemplateSignature signature, HandlerInvoker invoker) {

  /** Requires both. */
  public RegisteredResourceTemplate {
    Objects.requireNonNull(signature, "signature");
    Objects.requireNonNull(invoker, "invoker");
  }

  /**
   * Builds a template whose invoker derives from {@code signature}, converting its variables with
   * {@code converter}, the converter the signature was checked against.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   */
  public static RegisteredResourceTemplate of(
      ResourceTemplateSignature signature, Object bean, StringConverter converter) {
    return new RegisteredResourceTemplate(
        signature, new HandlerInvoker(signature.handler(), bean, converter));
  }

  /**
   * Returns a copy whose invoker is held to {@code gate}; everything else is kept.
   *
   * @param gate who may use this handler
   */
  public RegisteredResourceTemplate withGate(HandlerGate gate) {
    return new RegisteredResourceTemplate(signature, invoker.withGate(gate));
  }
}
