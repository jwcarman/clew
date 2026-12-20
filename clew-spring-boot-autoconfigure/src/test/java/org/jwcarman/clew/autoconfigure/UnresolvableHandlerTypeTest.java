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
package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/** A bean class whose method signatures name a class that is absent at run time. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class UnresolvableHandlerTypeTest {

  /** Named by {@link Dangling}'s method, and refused by {@link GapLoader}. */
  public static class Missing {}

  /** Loads fine, but cannot introspect its methods once {@link Missing} is refused. */
  public static class Dangling {
    public void method(Missing missing) {
      // never called: the class cannot be introspected
    }
  }

  /** Defines {@link Dangling} itself and refuses {@link Missing}. */
  private static final class GapLoader extends ClassLoader {

    GapLoader() {
      super(UnresolvableHandlerTypeTest.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.equals(Missing.class.getName())) {
        throw new ClassNotFoundException(name);
      }
      if (name.equals(Dangling.class.getName())) {
        synchronized (getClassLoadingLock(name)) {
          Class<?> loaded = findLoadedClass(name);
          return loaded != null ? loaded : define(name);
        }
      }
      return super.loadClass(name, resolve);
    }

    private Class<?> define(String name) throws ClassNotFoundException {
      String resource = name.replace('.', '/') + ".class";
      try (InputStream in = getParent().getResourceAsStream(resource)) {
        byte[] bytes = in.readAllBytes();
        return defineClass(name, bytes, 0, bytes.length);
      } catch (IOException e) {
        throw new ClassNotFoundException(name, e);
      }
    }
  }

  @Test
  void a_class_that_cannot_be_introspected_has_no_handlers_and_does_not_fail_startup()
      throws ClassNotFoundException {
    Class<?> dangling = new GapLoader().loadClass(Dangling.class.getName());

    assertThatThrownBy(dangling::getDeclaredMethods).isInstanceOf(NoClassDefFoundError.class);

    assertThat(ClewHandlerScanner.handlerMethods(dangling)).isEmpty();
  }
}
