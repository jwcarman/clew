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
package org.reactivestreams;

/**
 * Test stand-in for the Reactive Streams {@code Publisher}, so clew can be tested against the
 * interface name without depending on Reactive Streams.
 *
 * @param <T> the element type
 */
public interface Publisher<T> {

  /** Subscribes; never called by the tests. */
  void subscribe(Object subscriber);
}
