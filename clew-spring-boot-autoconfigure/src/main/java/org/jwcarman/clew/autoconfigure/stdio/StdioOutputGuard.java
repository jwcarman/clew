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

import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.ClassUtils;

/**
 * Keeps standard output for protocol messages only, when the stdio transport is enabled and on the
 * classpath.
 *
 * <p>Environment post-processors run before Spring Boot initializes logging and prints its banner.
 * This one captures the real standard output once, for the transport, and then points {@link
 * System#setOut System.out} at standard error. Logback's console appender, the Spring banner and
 * any {@code println} by the application or a library then all reach standard error, so nothing but
 * the transport can write to the protocol stream, and no logging configuration is needed. It also
 * defaults {@code spring.main.web-application-type} to {@code none}, as a default property that the
 * application's own configuration overrides.
 *
 * <p>It runs after the application's configuration is loaded, so {@code clew.stdio.enabled=false}
 * in {@code application.properties} turns it off.
 */
public final class StdioOutputGuard implements EnvironmentPostProcessor, Ordered {

  private static final String ENABLED = "clew.stdio.enabled";
  private static final String TRANSPORT = "org.jwcarman.clew.stdio.StdioTransport";
  private static final String DEFAULTS_KEY = "spring.main.web-application-type";

  private static final Lock LOCK = new ReentrantLock();

  /** The captured standard output; guarded by {@link #LOCK}. */
  private static OutputStream captured;

  private final Supplier<OutputStream> stdout;
  private final Supplier<PrintStream> stderr;

  /** Creates the guard Spring Boot runs, over the process's own standard output and error. */
  public StdioOutputGuard() {
    this(StdioOutputGuard::standardOutput, StdioOutputGuard::standardError);
  }

  /** Creates a guard over the given streams; a seam for tests. */
  StdioOutputGuard(Supplier<OutputStream> stdout, Supplier<PrintStream> stderr) {
    this.stdout = stdout;
    this.stderr = stderr;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    if (!environment.getProperty(ENABLED, Boolean.class, true)
        || !ClassUtils.isPresent(TRANSPORT, application.getClassLoader())) {
      return;
    }
    capture(stdout, stderr);
    DefaultPropertiesPropertySource.addOrMerge(
        Map.of(DEFAULTS_KEY, "none"), environment.getPropertySources());
  }

  /** Runs after the application's configuration has been loaded. */
  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE;
  }

  /**
   * Returns the real standard output, captured for the transport. If the guard has not run yet, as
   * when the application was not started by {@code SpringApplication}, it captures it now and
   * redirects {@code System.out} to standard error.
   */
  public static OutputStream protocolOut() {
    return capture(StdioOutputGuard::standardOutput, StdioOutputGuard::standardError);
  }

  /** Forgets the captured stream, so a test can capture again; never called in production. */
  static void release() {
    LOCK.lock();
    try {
      captured = null;
    } finally {
      LOCK.unlock();
    }
  }

  /** Captures standard output and redirects {@code System.out}, the first time only. */
  private static OutputStream capture(Supplier<OutputStream> stdout, Supplier<PrintStream> stderr) {
    LOCK.lock();
    try {
      if (captured == null) {
        captured = stdout.get();
        System.setOut(stderr.get());
      }
      return captured;
    } finally {
      LOCK.unlock();
    }
  }

  private static OutputStream standardOutput() {
    return new BufferedOutputStream(new FileOutputStream(FileDescriptor.out));
  }

  private static PrintStream standardError() {
    String encoding = System.getProperty("stderr.encoding");
    Charset charset = encoding == null ? Charset.defaultCharset() : Charset.forName(encoding);
    return new PrintStream(new FileOutputStream(FileDescriptor.err), true, charset);
  }
}
