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
package org.jwcarman.clew.engine.prompt;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The prompts a server offers, in registration order.
 *
 * <p>Registration happens at startup, before requests are served. Lookups never lock: they read a
 * concurrent map and a copy-on-write list.
 */
public final class PromptRegistry {

  private final Map<String, RegisteredPrompt> byName = new ConcurrentHashMap<>();
  private final List<RegisteredPrompt> ordered = new CopyOnWriteArrayList<>();
  private volatile boolean frozen;

  /**
   * Registers a prompt.
   *
   * @throws IllegalStateException if a prompt of the same name is already registered, naming both
   *     methods, or if the registry was frozen because the prompt handlers were already registered
   *     from it
   */
  public void register(RegisteredPrompt prompt) {
    String name = prompt.signature().name();
    if (frozen) {
      throw new IllegalStateException(
          "Cannot register prompt '%s': the prompt list was already published".formatted(name));
    }
    RegisteredPrompt existing = byName.putIfAbsent(name, prompt);
    if (existing != null) {
      throw new IllegalStateException(
          "Duplicate prompt name '%s': %s and %s both declare it; keep one"
              .formatted(name, existing.signature().subject(), prompt.signature().subject()));
    }
    ordered.add(prompt);
  }

  /** Returns every prompt, in registration order. */
  public List<RegisteredPrompt> all() {
    return List.copyOf(ordered);
  }

  /** Returns the prompt of that name, or empty if there is none. */
  public Optional<RegisteredPrompt> find(String name) {
    return Optional.ofNullable(byName.get(name));
  }

  /** Rejects every later registration; called once the prompt handlers are registered. */
  void freeze() {
    frozen = true;
  }
}
