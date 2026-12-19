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

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.util.List;

/**
 * A class loader that has the classes a durable store module would have, as empty classes, so a
 * test can have a module "on the classpath" without clew-spring-boot-autoconfigure depending on it.
 * Store selection only asks whether the class is there.
 */
public final class DurableStoreClasses extends ClassLoader {

  public static final String REDIS = "org.jwcarman.clew.task.redis.RedisTaskStore";
  public static final String JDBC = "org.jwcarman.clew.task.jdbc.JdbcTaskStore";

  private final String[] present;

  /** Returns a loader that has exactly these classes, on top of the test classpath. */
  public DurableStoreClasses(String... present) {
    super(DurableStoreClasses.class.getClassLoader());
    this.present = present.clone();
  }

  /**
   * Hides a durable store class that the test classpath really has, unless the test asked for it,
   * so "absent" means absent whatever modules the build puts on the test classpath.
   */
  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    boolean durableStore = REDIS.equals(name) || JDBC.equals(name);
    if (durableStore && !List.of(present).contains(name)) {
      throw new ClassNotFoundException(name);
    }
    return super.loadClass(name, resolve);
  }

  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    for (String stored : present) {
      if (stored.equals(name)) {
        byte[] bytes =
            ClassFile.of()
                .build(ClassDesc.of(name), builder -> builder.withFlags(AccessFlag.PUBLIC));
        return defineClass(name, bytes, 0, bytes.length);
      }
    }
    throw new ClassNotFoundException(name);
  }
}
