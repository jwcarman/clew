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
package org.jwcarman.clew.conformance;

import java.util.List;
import org.jwcarman.clew.api.completion.ClewCompletion;

/** The completer the conformance suite's {@code completion-complete} scenario asks for. */
public class ConformanceCompletions {

  /** The values of the scenario text's example response. */
  private static final List<String> ARG1_VALUES = List.of("paris", "park", "party");

  /** Completes {@code arg1} of {@code test_prompt_with_arguments} with the values it starts. */
  @ClewCompletion(prompt = "test_prompt_with_arguments", argument = "arg1")
  public List<String> arg1(String arg1) {
    return ARG1_VALUES.stream().filter(value -> value.startsWith(arg1)).toList();
  }
}
