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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The resources a server offers, in registration order.
 *
 * <p>Registration happens at startup, before requests are served. Lookups never lock: they read a
 * concurrent map and a copy-on-write list.
 */
public final class ResourceRegistry {

  private final Map<String, RegisteredResource> byUri = new ConcurrentHashMap<>();
  private final List<RegisteredResource> ordered = new CopyOnWriteArrayList<>();
  private volatile boolean frozen;

  /**
   * Registers a resource.
   *
   * @throws IllegalStateException if a resource at the same URI is already registered, or if the
   *     registry was frozen because the resource handlers were already registered from it
   */
  public void register(RegisteredResource resource) {
    String uri = resource.signature().uri();
    if (frozen) {
      throw new IllegalStateException(
          "Cannot register resource '%s': the resource list was already published".formatted(uri));
    }
    if (byUri.putIfAbsent(uri, resource) != null) {
      throw new IllegalStateException("Resource already registered: " + uri);
    }
    ordered.add(resource);
  }

  /** Returns every resource, in registration order. */
  public List<RegisteredResource> resources() {
    return List.copyOf(ordered);
  }

  /** Returns the resource at exactly that URI, or empty if there is none. */
  public Optional<RegisteredResource> find(String uri) {
    return Optional.ofNullable(byUri.get(uri));
  }

  /**
   * Returns whether the registry holds nothing a client could list or read. This is the one test of
   * whether the resource methods and capability exist, so it must cover every kind of entry the
   * registry holds.
   */
  public boolean isEmpty() {
    return ordered.isEmpty();
  }

  /** Rejects every later registration; called once the resource handlers are registered. */
  void freeze() {
    frozen = true;
  }
}
