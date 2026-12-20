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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;

/** A closed gate that records what it is asked, and can be told to throw instead of proceeding. */
public final class RecordingGate implements HandlerGate {

  /** One call the gate ran around: who called, and whether it was a step of a task. */
  public record Call(ClewIdentity caller, boolean taskRun) {}

  private final List<Call> calls = new ArrayList<>();
  private final List<ClewIdentity> asked = new ArrayList<>();
  private final RuntimeException refusal;

  /** A gate that lets every call through. */
  public RecordingGate() {
    this(null);
  }

  /** A gate that throws {@code refusal} from {@link #invoke} instead of proceeding. */
  public RecordingGate(RuntimeException refusal) {
    this.refusal = refusal;
  }

  public List<Call> calls() {
    return calls;
  }

  public List<ClewIdentity> asked() {
    return asked;
  }

  @Override
  public boolean permits(ClewIdentity caller) {
    asked.add(caller);
    return true;
  }

  @Override
  public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
    calls.add(new Call(caller, taskRun));
    if (refusal != null) {
      throw refusal;
    }
    return proceed.get();
  }
}
