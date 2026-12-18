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

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHandlerScannerLinkageTest {

  /** A class the filtering loader refuses to load, standing in for an absent optional library. */
  public static class Missing {}

  /** An interface whose method signature names {@link Missing}. */
  public interface Leaky {
    default Missing leak() {
      return null;
    }
  }

  /** A bean whose own methods are fine but whose interface cannot be introspected. */
  public static class LeakyBean implements Leaky {
    public String hello() {
      return "hello";
    }
  }

  /**
   * Supplies the leaky bean from before instantiation, as an AOP target-source creator does.
   * Spring's own annotation processors introspect the interfaces of every bean it creates, and
   * would fail first; a bean handed over this way is the one case only the scanner ever sees.
   */
  private static final class Shortcut implements InstantiationAwareBeanPostProcessor {
    private final Object instance;

    Shortcut(Object instance) {
      this.instance = instance;
    }

    @Override
    public Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
      return "leaky".equals(beanName) ? instance : null;
    }
  }

  /** Loads the test's own types itself, but cannot find {@link Missing}. */
  private static final class FilteringLoader extends ClassLoader {
    FilteringLoader() {
      super(ClewHandlerScannerLinkageTest.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.equals(Missing.class.getName())) {
        throw new ClassNotFoundException(name);
      }
      if (name.equals(Leaky.class.getName()) || name.equals(LeakyBean.class.getName())) {
        synchronized (getClassLoadingLock(name)) {
          Class<?> loaded = findLoadedClass(name);
          return loaded != null ? loaded : define(name);
        }
      }
      return super.loadClass(name, resolve);
    }

    private Class<?> define(String name) throws ClassNotFoundException {
      try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
        byte[] bytes = in.readAllBytes();
        return defineClass(name, bytes, 0, bytes.length);
      } catch (IOException e) {
        throw new ClassNotFoundException(name, e);
      }
    }
  }

  @Nested
  class Introspection {

    @Test
    void a_bean_whose_interface_cannot_be_introspected_never_fails_startup() throws Exception {
      Class<?> leaky = new FilteringLoader().loadClass(LeakyBean.class.getName());

      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
          .withBean(
              "shortcut", Shortcut.class, () -> new Shortcut(BeanUtils.instantiateClass(leaky)))
          .withBean(
              "leaky",
              Object.class,
              () -> {
                throw new IllegalStateException("the post processor supplies this bean");
              })
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(MethodRegistry.class).find("server/discover")).isPresent();
          });
    }
  }
}
