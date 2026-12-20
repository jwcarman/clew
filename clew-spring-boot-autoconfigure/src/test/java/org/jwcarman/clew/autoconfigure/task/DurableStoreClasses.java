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
package org.jwcarman.clew.autoconfigure.task;

import java.util.List;

/**
 * A class loader that hides the durable store modules' classes, except those a test names, so a
 * test can have a module "absent" although the test classpath has both. Store selection only asks
 * whether the class is there.
 */
public final class DurableStoreClasses extends ClassLoader {

  public static final String REDIS = "org.jwcarman.clew.task.redis.RedisTaskStore";
  public static final String JDBC = "org.jwcarman.clew.task.jdbc.JdbcTaskStore";

  private final List<String> present;

  /** Returns a loader on which, of the two store classes, only these are present. */
  public DurableStoreClasses(String... present) {
    super(DurableStoreClasses.class.getClassLoader());
    this.present = List.of(present);
  }

  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    boolean durableStore = REDIS.equals(name) || JDBC.equals(name);
    if (durableStore && !present.contains(name)) {
      throw new ClassNotFoundException(name);
    }
    return super.loadClass(name, resolve);
  }
}
