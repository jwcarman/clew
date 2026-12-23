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
package org.jwcarman.clew.engine.handler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Compiles a small handler class at test time <em>without</em> {@code -parameters}, so its
 * parameter names are absent from the class file, and loads it.
 */
final class WithoutParametersFlag {

  private static final String SOURCE =
      """
      package compiled;

      import org.jwcarman.clew.api.tool.ClewToolContext;
      import org.jwcarman.clew.api.ClewParam;

      public class NoParameterNames {
        public String lookup(String city, int days) {
          return city + days;
        }

        public String named(@ClewParam(name = "city") String city) {
          return city;
        }

        public String withContext(@ClewParam(name = "city") String city, ClewToolContext ctx) {
          return city;
        }
      }
      """;

  private static Class<?> compiled;

  private WithoutParametersFlag() {}

  /** Compiles and loads {@code compiled.NoParameterNames}, once per test run. */
  static synchronized Class<?> compile() {
    if (compiled == null) {
      compiled = compileNow();
    }
    return compiled;
  }

  private static Class<?> compileNow() {
    try {
      Path dir = Files.createTempDirectory("clew-no-parameters");
      Path source = dir.resolve("compiled/NoParameterNames.java");
      Files.createDirectories(source.getParent());
      Files.writeString(source, SOURCE);
      JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
      int status =
          compiler.run(
              null,
              null,
              null,
              "-classpath",
              System.getProperty("java.class.path"),
              "-d",
              dir.toString(),
              source.toString());
      if (status != 0) {
        throw new IllegalStateException("javac failed with status " + status);
      }
      URLClassLoader loader =
          new URLClassLoader(
              new URL[] {dir.toUri().toURL()}, WithoutParametersFlag.class.getClassLoader());
      return Class.forName("compiled.NoParameterNames", true, loader);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException(e);
    }
  }
}
