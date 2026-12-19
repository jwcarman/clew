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
package org.jwcarman.clew.autoconfigure.stdio;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Gives tests in other packages a stdio transport over in-memory streams, so that nothing touches
 * the test JVM's own standard input and output.
 */
public final class StdioTestStreams {

  private StdioTestStreams() {}

  /** Returns {@code runner} with stdio streams that read nothing and write to {@code out}. */
  public static ApplicationContextRunner inMemory(
      ApplicationContextRunner runner, ByteArrayOutputStream out) {
    return runner.withBean(
        StdioStreams.class, () -> new StdioStreams(new ByteArrayInputStream(new byte[0]), out));
  }
}
