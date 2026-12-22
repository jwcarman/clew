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
package org.jwcarman.clew.autoconfigure.aot;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;

/** The types a native image must keep for what a bean's class inherits to be found. */
public final class Supertypes {

  private Supertypes() {}

  /**
   * Every superclass of {@code userClass} but {@code Object}, and every interface it implements,
   * directly or through another interface: the types method security's annotation search reads.
   * Spring's {@code ClassUtils.getAllInterfacesForClassAsSet} stops at the interfaces a class
   * names, so an interface's own super-interfaces are followed here.
   */
  public static Set<Class<?>> of(Class<?> userClass) {
    Set<Class<?>> supertypes = new LinkedHashSet<>();
    Deque<Class<?>> pending = new ArrayDeque<>();
    pending.add(userClass);
    while (!pending.isEmpty()) {
      Class<?> type = pending.poll();
      Class<?> superclass = type.getSuperclass();
      if (superclass != null && superclass != Object.class) {
        supertypes.add(superclass);
        pending.add(superclass);
      }
      // An interface reached twice is walked twice; the set keeps it once.
      Collections.addAll(supertypes, type.getInterfaces());
      Collections.addAll(pending, type.getInterfaces());
    }
    return supertypes;
  }
}
