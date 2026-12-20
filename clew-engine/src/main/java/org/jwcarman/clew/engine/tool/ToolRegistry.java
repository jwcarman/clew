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

package org.jwcarman.clew.engine.tool;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The tools a server offers, in registration order.
 *
 * <p>Registration happens at startup, before requests are served. Lookups never lock: they read a
 * concurrent map and a copy-on-write list.
 *
 * <p><strong>A supported override point in an internal package.</strong> A user bean of this type
 * replaces clew's. Users may rely on two things only: the public no-argument constructor, and clew
 * registering every scanned {@code @ClewTool} method into the registry bean they declare. The
 * methods of this class and {@link RegisteredTool} remain internal and may change in any minor
 * version.
 */
public final class ToolRegistry {

  private final Map<String, RegisteredTool> byName = new ConcurrentHashMap<>();
  private final List<RegisteredTool> ordered = new CopyOnWriteArrayList<>();
  private volatile boolean frozen;

  /**
   * Registers a tool.
   *
   * @throws IllegalStateException if a tool of the same name is already registered, naming both
   *     methods, or if the registry was frozen because {@code tools/list} has already been built
   *     from it
   */
  public void register(RegisteredTool tool) {
    String name = tool.signature().name();
    if (frozen) {
      throw new IllegalStateException(
          "Cannot register tool '%s': the tool list was already published".formatted(name));
    }
    RegisteredTool existing = byName.putIfAbsent(name, tool);
    if (existing != null) {
      throw new IllegalStateException(
          "Duplicate tool name '%s': %s and %s both declare it; keep one"
              .formatted(name, existing.signature().subject(), tool.signature().subject()));
    }
    ordered.add(tool);
  }

  /** Returns every tool, in registration order. */
  public List<RegisteredTool> all() {
    return List.copyOf(ordered);
  }

  /** Returns the tool of that name, or empty if there is none. */
  public Optional<RegisteredTool> find(String name) {
    return Optional.ofNullable(byName.get(name));
  }

  /** Rejects every later registration; called once {@code tools/list} is built from the tools. */
  void freeze() {
    frozen = true;
  }
}
