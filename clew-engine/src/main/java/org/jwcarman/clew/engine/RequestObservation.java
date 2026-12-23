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
package org.jwcarman.clew.engine;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;

/**
 * A request's observation, which may be stopped before {@link #observe} returns. It stops only
 * once, its scope with it, and an error after that is not recorded.
 */
final class RequestObservation implements Observation {

  private final Observation delegate;
  private Scope scope = Scope.NOOP;
  private boolean stopped;

  RequestObservation(Observation delegate) {
    this.delegate = delegate;
  }

  @Override
  public Observation start() {
    delegate.start();
    return this;
  }

  /** Opens the scope and keeps it: {@link #stop} closes it, and not who asked for it. */
  @Override
  public Scope openScope() {
    scope = delegate.openScope();
    return Scope.NOOP;
  }

  @Override
  public Observation error(Throwable error) {
    if (!stopped) {
      delegate.error(error);
    }
    return this;
  }

  @Override
  public void stop() {
    if (stopped) {
      return;
    }
    stopped = true;
    try {
      scope.close();
    } finally {
      delegate.stop();
    }
  }

  @Override
  public Context getContext() {
    return delegate.getContext();
  }

  @Override
  public Observation contextualName(String contextualName) {
    delegate.contextualName(contextualName);
    return this;
  }

  @Override
  public Observation parentObservation(Observation parentObservation) {
    delegate.parentObservation(parentObservation);
    return this;
  }

  @Override
  public Observation lowCardinalityKeyValue(KeyValue keyValue) {
    delegate.lowCardinalityKeyValue(keyValue);
    return this;
  }

  @Override
  public Observation highCardinalityKeyValue(KeyValue keyValue) {
    delegate.highCardinalityKeyValue(keyValue);
    return this;
  }

  @Override
  public Observation observationConvention(ObservationConvention<?> observationConvention) {
    delegate.observationConvention(observationConvention);
    return this;
  }

  @Override
  public Observation event(Event event) {
    delegate.event(event);
    return this;
  }
}
