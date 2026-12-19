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

package org.jwcarman.clew.engine.access;

import java.util.Set;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * A closed gate that permits the callers whose subject it was given, and calls straight through.
 */
public final class SubjectGate implements HandlerGate {

  private final Set<String> subjects;
  private final boolean argumentDependent;

  private SubjectGate(Set<String> subjects, boolean argumentDependent) {
    this.subjects = subjects;
    this.argumentDependent = argumentDependent;
  }

  /** Permits exactly the callers with one of these subjects. */
  public static SubjectGate allowing(String... subjects) {
    return new SubjectGate(Set.of(subjects), false);
  }

  /** Permits nobody, and says its decision depends on the call's arguments. */
  public static SubjectGate dependingOnArguments() {
    return new SubjectGate(Set.of(), true);
  }

  @Override
  public boolean isOpen() {
    return false;
  }

  @Override
  public boolean argumentDependent() {
    return argumentDependent;
  }

  @Override
  public boolean permits(ClewIdentity caller) {
    return subjects.contains(caller.subject());
  }

  @Override
  public Object invoke(GatedCall call, Supplier<Object> proceed) {
    return proceed.get();
  }
}
