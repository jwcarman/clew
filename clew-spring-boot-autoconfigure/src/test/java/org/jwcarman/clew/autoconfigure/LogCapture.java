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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.slf4j.LoggerFactory;

/**
 * Captures what one class's logger logs while a task runs, so a test asserts on log events without
 * writing them to the console. It depends only on SLF4J and Logback, so it works on the
 * without-http classpath too.
 */
public final class LogCapture {

  private LogCapture() {}

  /**
   * Runs {@code task} with the logger of {@code source} at {@code level} and detached from its
   * parents' appenders, and returns the events it logged. The logger is restored afterwards.
   */
  public static List<ILoggingEvent> capture(Class<?> source, Level level, Runnable task) {
    return capture(source.getName(), level, task);
  }

  /**
   * As {@link #capture(Class, Level, Runnable)}, for the logger named {@code name}, which also
   * receives what the loggers under it log.
   */
  public static List<ILoggingEvent> capture(String name, Level level, Runnable task) {
    Logger logger = (Logger) LoggerFactory.getLogger(name);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    Level before = logger.getLevel();
    boolean additive = logger.isAdditive();
    logger.setLevel(level);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
    try {
      task.run();
    } finally {
      logger.detachAppender(logs);
      logger.setAdditive(additive);
      logger.setLevel(before);
    }
    return List.copyOf(logs.list);
  }
}
