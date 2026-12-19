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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.ClassUtils;

/**
 * Keeps standard output for protocol messages only, when the stdio transport is on the classpath
 * and wanted.
 *
 * <p>Environment post-processors run before Spring Boot initializes logging and prints its banner.
 * This one captures the real standard output once, for the transport, and then points {@link
 * System#setOut System.out} at standard error. Logback's console appender, the Spring banner and
 * any {@code println} by the application or a library from then on reach standard error. Output
 * that never goes through {@code System.out} (the JVM's own logging, or a stream a library took
 * before the guard ran) is out of its reach.
 *
 * <p>Unless {@code clew-http} is also on the classpath, it defaults {@code
 * spring.main.web-application-type} to {@code none}, as a default property that the application's
 * own configuration overrides. If the application is a web application anyway (both clew starters,
 * or a web type set by the user), the stdio transport stays off: the guard redirects nothing and
 * logs one INFO line saying so.
 *
 * <p>It runs after the application's configuration is loaded, so {@code clew.stdio.enabled=false}
 * in {@code application.properties} turns it off. Inside a {@code @SpringBootTest} context it does
 * nothing unless {@code clew.stdio.enabled} is {@code true} (see {@link StdioActivation}).
 */
public final class StdioOutputGuard implements EnvironmentPostProcessor, Ordered {

  /** Probed by name, as is {@link #HTTP}; {@link StdioRuntimeHints} registers both. */
  static final String TRANSPORT = "org.jwcarman.clew.stdio.StdioTransport";

  static final String HTTP = "org.jwcarman.clew.http.ClewHttpController";
  private static final String WEB_TYPE = "spring.main.web-application-type";

  private static final Lock LOCK = new ReentrantLock();

  /** The captured standard output; guarded by {@link #LOCK}. */
  private static OutputStream captured;

  private final Supplier<OutputStream> stdout;
  private final Supplier<PrintStream> stderr;
  private final Log log;

  /**
   * Creates the guard Spring Boot runs, over the process's own standard output and error.
   *
   * @param logs the factory of logs that are written once logging is initialized
   */
  public StdioOutputGuard(DeferredLogFactory logs) {
    this(StdioOutputGuard::standardOutput, StdioOutputGuard::standardError, logs);
  }

  /** Creates a guard over the given streams; a seam for tests. */
  StdioOutputGuard(
      Supplier<OutputStream> stdout, Supplier<PrintStream> stderr, DeferredLogFactory logs) {
    this.stdout = stdout;
    this.stderr = stderr;
    this.log = logs.getLog(StdioOutputGuard.class);
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    ClassLoader loader = application.getClassLoader();
    if (!ClassUtils.isPresent(TRANSPORT, loader) || !StdioActivation.wanted(environment)) {
      return;
    }
    WebApplicationType chosen =
        Binder.get(environment).bind(WEB_TYPE, WebApplicationType.class).orElse(null);
    WebApplicationType type = effectiveType(chosen, application);
    if (type != WebApplicationType.NONE) {
      log.info(
          ("clew-stdio is on the classpath, but this is a %s web application, so the stdio"
                  + " transport is off; set spring.main.web-application-type=none to serve over"
                  + " stdio, or clew.stdio.enabled=false to drop this message")
              .formatted(type.name().toLowerCase(Locale.ROOT)));
      return;
    }
    capture(stdout, stderr);
    if (chosen == null) {
      DefaultPropertiesPropertySource.addOrMerge(
          Map.of(WEB_TYPE, "none"), environment.getPropertySources());
    }
  }

  /**
   * Returns the type the application will run as: the one the user chose, else the one Spring Boot
   * deduced when {@code clew-http} is present, else {@code NONE}, which the guard then defaults.
   */
  private static WebApplicationType effectiveType(
      WebApplicationType chosen, SpringApplication application) {
    if (chosen != null) {
      return chosen;
    }
    if (ClassUtils.isPresent(HTTP, application.getClassLoader())) {
      return application.getWebApplicationType();
    }
    return WebApplicationType.NONE;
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
